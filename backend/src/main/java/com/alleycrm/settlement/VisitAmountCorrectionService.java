package com.alleycrm.settlement;

import static com.alleycrm.common.time.ServiceTime.instant;
import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.coupon.dto.VisitCouponDiscount;
import com.alleycrm.coupon.service.CouponVisitService;
import com.alleycrm.reservation.ReservationStatus;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import com.alleycrm.reservation.SettlementMonth;
import com.alleycrm.coupon.dto.AssociationDiscountCorrection;
import com.alleycrm.coupon.service.LockedAssociationCoupon;
import com.alleycrm.wallet.FundBudgetService;
import com.alleycrm.reservation.StoreRegion;
import java.util.Optional;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 방문 금액 정정(D22, FR-STL-09 #1 · #3 · #4, 11-25 (5) · 11-27 (2)).
 * <ul>
 *   <li>상인회 대리 처리(D25)가 조치 대기 금액 신고를 잠근 뒤 인정 금액으로 부른다. 신고 한 건에 정정 한 번</li>
 *   <li>원래 방문 금액 · 수수료 기록(reservation · referral_fee)은 고치지 않고 visit_amount_correction을 더한다</li>
 *   <li>소개 예약이면 수수료를 원래 수수료율로 다시 계산해(쿠폰 할인은 정정 금액 기준) 지금까지 낸 수수료와의 차액을 옮긴다.
 *       늘면 가게 → 공동 기금, 줄면 공동 기금 → 가게(11-27 (2)). 기금은 마이너스가 될 수 없어 모자라면 거절</li>
 *   <li>정산 달 = 예약의 귀속 월(SettlementMonth)</li>
 *   <li>상인회 쿠폰 예약(D27 2단계): 쿠폰 잠금(E25 ①) → 행사 잠금 → 할인 기록 수정(E25 ②) → 수수료 차액(가게 → 기금)
 *       → 반환 뒤 할인 차액(기금) → 정정 이력. 수수료는 정정 후 할인액으로 계산하고, 소개 수수료가 없는 예약도 할인 기록 ·
 *       할인 차액을 처리한다. 가게 쿠폰 기록은 바꾸지 않는다. 기금 부족 · 실패면 전부 되돌린다</li>
 * </ul>
 */
@Service
public class VisitAmountCorrectionService {

    static final int MAX_AMOUNT = 10_000_000;

    private final JdbcTemplate jdbc;
    private final WalletService wallets;
    private final CouponVisitService couponVisit;
    private final Clock clock;
    private final SettlementLock locks;
    private final FundBudgetService fundBudgets;

    VisitAmountCorrectionService(JdbcTemplate jdbc, WalletService wallets, CouponVisitService couponVisit, Clock clock,
            SettlementLock locks, FundBudgetService fundBudgets) {
        this.locks = locks;
        this.fundBudgets = fundBudgets;
        this.jdbc = jdbc;
        this.wallets = wallets;
        this.couponVisit = couponVisit;
        this.clock = clock;
    }

    @Transactional
    public Correction correct(long storeId, long reservationId, Integer correctedAmount, long reportId) {
        if (correctedAmount == null || correctedAmount < 0 || correctedAmount > MAX_AMOUNT) {
            throw new ApiException(ErrorCode.INVALID);
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT store_id, status, visit_amount, start_at, settlement_month FROM reservation WHERE id = ? FOR UPDATE", reservationId);
        if (rows.isEmpty() || ((Number) rows.get(0).get("store_id")).longValue() != storeId) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        Map<String, Object> r = rows.get(0);
        if (!ReservationStatus.VISITED.equals(r.get("status"))) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        // 지금 금액 = 마지막 정정 금액, 정정이 없으면 방문 처리 금액
        List<Integer> last = jdbc.queryForList(
                "SELECT corrected_amount FROM visit_amount_correction WHERE reservation_id = ? ORDER BY id DESC LIMIT 1",
                Integer.class, reservationId);
        int original = last.isEmpty() ? ((Number) r.get("visit_amount")).intValue() : last.get(0);

        // 상인회 쿠폰: 쿠폰 → 행사 순서로 잠그고(지갑보다 먼저) 할인 기록을 정정 금액으로 고친다(E25)
        Optional<LockedAssociationCoupon> lockedCoupon = couponVisit.lockAssociationCouponForCorrection(reservationId);
        FundBudgetService.LockedCouponEvent lockedEvent = null;
        AssociationDiscountCorrection discountCorrection = null;
        if (lockedCoupon.isPresent()) {
            lockedEvent = fundBudgets.lockCouponEvent(lockedCoupon.get().associationEventId());
            discountCorrection = couponVisit.correctAssociationDiscount(lockedCoupon.get(), lockedEvent, correctedAmount);
        }

        int difference = 0;
        String month;
        List<Map<String, Object>> fee = jdbc.queryForList(
                "SELECT fee_rate, fee_amount, settlement_month FROM referral_fee WHERE reservation_id = ?", reservationId);
        // 귀속 월(12-01): 수수료가 있으면 수수료 정산 월과 같다
        String reservationMonth = SettlementMonth.of((String) r.get("settlement_month"),
                instant((LocalDateTime) r.get("start_at")));
        if (fee.isEmpty()) {
            month = reservationMonth;
        } else {
            BigDecimal rate = (BigDecimal) fee.get(0).get("fee_rate");
            int discount = discountCorrection != null ? discountCorrection.discountAfter()
                    : couponVisit.discountFor(reservationId, correctedAmount).map(VisitCouponDiscount::discountAmount).orElse(0);
            int newFee = rate.multiply(BigDecimal.valueOf(Math.max(0, correctedAmount - discount)))
                    .setScale(0, RoundingMode.DOWN).intValueExact();
            Integer paidDiffs = jdbc.queryForObject(
                    "SELECT COALESCE(SUM(fee_difference), 0) FROM visit_amount_correction WHERE reservation_id = ?",
                    Integer.class, reservationId);
            difference = newFee - (((Number) fee.get(0).get("fee_amount")).intValue() + paidDiffs);
            month = (String) fee.get(0).get("settlement_month");
        }

        // 확정된 달은 바꾸지 않는다(11-29 결정 5): 차액이 들어갈 달과 신고가 속한 달(귀속 월) 모두
        long regionId = StoreRegion.of(jdbc, storeId);
        locks.requireOpen(regionId, month, reservationMonth);

        Long txId = difference == 0 ? null : moveDifference(regionId, storeId, reservationId, difference);
        // 예산을 이미 돌려준 행사면 할인 차액을 기금과 주고받는다(가게 → 기금 지갑 순서 뒤)
        Long budgetTxId = discountCorrection == null ? null
                : fundBudgets.settleCorrectedDiscount(lockedEvent, discountCorrection.couponId(), reservationId,
                        discountCorrection.discountAfter());
        Instant now = Instant.now(clock);
        jdbc.update("""
                INSERT INTO visit_amount_correction (reservation_id, report_id, original_amount, corrected_amount,
                                                     fee_difference, wallet_tx_id, settlement_month, created_at,
                                                     discount_before, discount_after, budget_wallet_tx_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, reservationId, reportId, original, correctedAmount, difference, txId, month, utc(now),
                discountCorrection == null ? null : discountCorrection.discountBefore(),
                discountCorrection == null ? null : discountCorrection.discountAfter(), budgetTxId);
        return new Correction(String.valueOf(reservationId), original, correctedAmount, difference, month, now);
    }

    /**
     * 차액을 옮기고 가게 쪽 거래 id를 돌려준다. 지갑은 늘 가게 → 기금 순서로 잠근다(수수료 확정과 같은 순서, 교착 방지).
     * 줄었는데 기금이 모자라면 기금 쪽에서 거절되고 트랜잭션 전체가 되돌아간다(기금은 마이너스 불가).
     */
    private long moveDifference(long regionId, long storeId, long reservationId, int difference) {
        WalletOwner store = WalletOwner.store(storeId);
        WalletOwner fund = WalletOwner.fund(regionId);
        if (difference > 0) {
            long txId = wallets.postTx(store, WalletTxType.FEE_DIFFERENCE_CHARGED, -difference, reservationId);
            wallets.post(fund, WalletTxType.FEE_DIFFERENCE_DEPOSITED, difference, reservationId);
            return txId;
        }
        long txId = wallets.postTx(store, WalletTxType.FEE_DIFFERENCE_REFUNDED, -difference, reservationId);
        wallets.postTx(fund, WalletTxType.FEE_DIFFERENCE_WITHDRAWN, difference, reservationId, null, WalletService.FUND_SHORT_CORRECTION);
        return txId;
    }

    /** 정정 결과. 원래 금액은 이 정정 직전 금액(앞선 정정이 있으면 그 정정 금액) */
    public record Correction(String reservationId, int originalAmount, int correctedAmount, int feeDifference,
            String settlementMonth, Instant createdAt) {
    }
}

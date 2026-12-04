package com.alleycrm.wallet;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.common.tx.TxToken;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 상인회 쿠폰 행사의 공동 기금 예산(D20, 기획 11-25 (5)). 기금은 마이너스가 될 수 없다.
 * <ul>
 *   <li>{@link #reserve}: 행사를 만들 때(E18) 예산 = 수량 × 한 장 최대 할인액(정액은 할인 금액, 정률은 최대 할인액)을 기금에서 미리 뺀다.
 *       기금이 모자라면 {@code insufficient_balance} → 행사 생성도 되돌아간다</li>
 *   <li>{@link #releaseDue}: 유효기간(valid_end_at)이 끝난 행사의 쓰지 않은 예산을 기금으로 돌려준다(중단한 행사도 같다).
 *       D7 스케줄이 주기적으로 부른다</li>
 * </ul>
 * 쓴 예산 = 그 행사 쿠폰 중 예약에 적용 · 사용된 것의 실제 할인액(방문 전이면 한 장 최대 할인액으로 잡아 둔다).
 *
 * <p>잠금 순서(D27): 예약 → 쿠폰 → 행사 → 지갑(가게 → 기금). 방문 · 늦은 방문 · 정정 · 예산 반환이 모두 이 순서를 따른다.
 * 반환할 때 쿠폰마다 센 금액을 {@code coupon.budget_counted_amount}에 남기고, 반환 뒤 할인액이 바뀌면 그 차이만 기금과 주고받는다
 * ({@link #syncCountedDiscount}).
 */
@Service
public class FundBudgetService {

    private static final Logger log = LoggerFactory.getLogger(FundBudgetService.class);

    private final JdbcTemplate jdbc;
    private final WalletService wallets;
    private final Clock clock;
    private final TransactionTemplate perEvent;

    public FundBudgetService(JdbcTemplate jdbc, WalletService wallets, Clock clock, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.wallets = wallets;
        this.clock = clock;
        this.perEvent = new TransactionTemplate(txManager);
        this.perEvent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 잠근 상인회 쿠폰 행사. {@code tx}로 지금 트랜잭션에서 얻은 잠금인지 확인한다.
     * 행사를 실제로 잠근 {@link #lockCouponEvent}만 만들 수 있다(생성자 private, record가 아닌 이유).
     */
    public static final class LockedCouponEvent {
        private final long eventId;
        private final long regionId;
        private final boolean budgetReleased;
        private final long perCouponMax;
        private final TxToken tx;

        private LockedCouponEvent(long eventId, long regionId, boolean budgetReleased, long perCouponMax, TxToken tx) {
            this.eventId = eventId;
            this.regionId = regionId;
            this.budgetReleased = budgetReleased;
            this.perCouponMax = perCouponMax;
            this.tx = tx;
        }

        public long eventId() {
            return eventId;
        }

        public long regionId() {
            return regionId;
        }

        public boolean budgetReleased() {
            return budgetReleased;
        }

        public long perCouponMax() {
            return perCouponMax;
        }

        public TxToken tx() {
            return tx;
        }

        @Override
        public String toString() {
            return "LockedCouponEvent[eventId=" + eventId + ", regionId=" + regionId + ", budgetReleased=" + budgetReleased
                    + ", perCouponMax=" + perCouponMax + "]";
        }
    }

    /** 예산을 잡고 행사의 reserved_budget에 남긴다. 같은 행사에 두 번 잡지 않는다 */
    @Transactional
    public long reserve(long eventId) {
        Map<String, Object> e = jdbc.queryForMap("""
                SELECT region_id, total_quantity, benefit_type, discount_amount, max_discount_amount
                FROM association_coupon_event WHERE id = ? FOR UPDATE
                """, eventId);
        Integer already = jdbc.queryForObject("""
                SELECT COUNT(*) FROM wallet_tx WHERE association_event_id = ? AND type = ?
                """, Integer.class, eventId, WalletTxType.FUND_BUDGET_RESERVED);
        if (already != null && already > 0) {
            throw new IllegalStateException("이미 예산을 잡은 행사: " + eventId);
        }
        long budget = num(e, "total_quantity") * perCoupon(e);
        jdbc.update("UPDATE association_coupon_event SET reserved_budget = ? WHERE id = ?", budget, eventId);
        if (budget > 0) {
            wallets.postTx(WalletOwner.fund(num(e, "region_id")), WalletTxType.FUND_BUDGET_RESERVED,
                    -budget, null, eventId, WalletService.FUND_SHORT_EVENT);
        }
        return budget;
    }

    /**
     * 행사를 잠근다(FOR UPDATE). 지금 트랜잭션 안에서만 부른다. 쿠폰을 잠가야 하면 쿠폰을 먼저 잠근 뒤 부른다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedCouponEvent lockCouponEvent(long eventId) {
        Map<String, Object> e = jdbc.queryForMap("""
                SELECT region_id, benefit_type, discount_amount, max_discount_amount, budget_released_at
                FROM association_coupon_event WHERE id = ? FOR UPDATE
                """, eventId);
        return new LockedCouponEvent(eventId, num(e, "region_id"),
                e.get("budget_released_at") != null, perCoupon(e), TxToken.current());
    }

    /**
     * 그 예약의 상인회 쿠폰 → 그 행사 순서로 잠근다. 방문 · 늦은 방문이 '방문 처리됨' 이벤트(수수료 · 지갑)보다 먼저 부른다.
     * 상인회 쿠폰이 없으면 아무것도 잠그지 않는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<LockedCouponEvent> lockForReservation(long reservationId) {
        List<Long> events = jdbc.queryForList("""
                SELECT association_event_id FROM coupon
                WHERE reservation_id = ? AND association_event_id IS NOT NULL ORDER BY id FOR UPDATE
                """, Long.class, reservationId);
        return events.isEmpty() ? Optional.empty() : Optional.of(lockCouponEvent(events.get(0)));
    }

    /**
     * 유효기간이 끝난 행사의 쓰지 않은 예산을 돌려준다. 행사마다 따로 커밋한다: 한 행사가 실패해도 다른 행사는 진행하고,
     * 실패한 행사는 다음 회차에 다시 본다(FR-CPN-14 #5).
     *
     * @return 예산을 돌려준 행사 수
     */
    public int releaseDue() {
        LocalDateTime now = ServiceTime.utc(Instant.now(clock));
        List<Long> ids = jdbc.queryForList("""
                SELECT id FROM association_coupon_event
                WHERE valid_end_at <= ? AND budget_released_at IS NULL ORDER BY id
                """, Long.class, now);
        int n = 0;
        for (Long id : ids) {
            try {
                if (Boolean.TRUE.equals(perEvent.execute(status -> releaseOne(id, now)))) {
                    n++;
                }
            } catch (RuntimeException ex) {
                log.warn("행사 {} 예산 반환 실패, 다음 회차에 다시 본다", id, ex);
            }
        }
        return n;
    }

    /**
     * 행사 하나 반환. 트랜잭션의 첫 조회가 잠금(쿠폰 → 행사)이라, 잠금을 얻은 뒤의 일반 조회는 그 사이 커밋된
     * 정정 · 늦은 방문 · 방문을 본다(FR-CPN-14 #6).
     */
    private boolean releaseOne(long id, LocalDateTime now) {
        jdbc.queryForList("SELECT id FROM coupon WHERE association_event_id = ? ORDER BY id FOR UPDATE", Long.class, id);
        LockedCouponEvent e = lockCouponEvent(id);
        if (e.budgetReleased()) {
            return false;
        }
        Long reserved = jdbc.queryForObject("SELECT reserved_budget FROM association_coupon_event WHERE id = ?", Long.class, id);
        // 적용 · 사용된 쿠폰마다 센 금액을 남긴다(할인액, 기록 전이면 한 장 최대 할인액)
        jdbc.update("""
                UPDATE coupon SET budget_counted_amount = COALESCE(discount_applied, ?)
                WHERE association_event_id = ? AND status IN ('applied', 'used')
                """, e.perCouponMax(), id);
        Long used = jdbc.queryForObject("""
                SELECT COALESCE(SUM(budget_counted_amount), 0) FROM coupon
                WHERE association_event_id = ? AND status IN ('applied', 'used')
                """, Long.class, id);
        long unused = (reserved == null ? 0 : reserved) - (used == null ? 0 : used);
        if (unused > 0) {
            wallets.post(WalletOwner.fund(e.regionId()), WalletTxType.FUND_BUDGET_RELEASED, unused, null, id);
        }
        jdbc.update("UPDATE association_coupon_event SET budget_released_at = ? WHERE id = ?", now, id);
        return true;
    }

    /**
     * 예산 반환 뒤 할인액이 바뀐 만큼 기금과 주고받는다(D27, D 결정 2026-11-29 포함). 방문 · 늦은 방문의 '방문 처리됨' 이벤트 뒤
     * 같은 트랜잭션에서 부른다({@link #lockForReservation}으로 쿠폰 → 행사를 먼저 잠근 상태).
     * <ul>
     *   <li>반환 전이면 아무것도 하지 않는다(반환할 때 그때 할인액으로 센다)</li>
     *   <li>반환 때 세지 않은 쿠폰(늦은 방문으로 복원) → 실제 할인액만큼 기금에서 다시 잡는다</li>
     *   <li>반환 때 센 금액과 실제 할인액이 다르면(기록 전이라 최대 할인액으로 셌던 쿠폰의 방문) 차이만큼 돌려주거나 다시 잡는다</li>
     * </ul>
     * 기금이 모자라면 {@code insufficient_balance}(문구는 {@code shortMessage}, D31) → 처리 전체가 되돌아간다. 센 금액을 실제 할인액으로 바꿔 두므로
     * 두 번 불러도 한 번만 반영된다.
     *
     * @return 기금 증감(돌려줬으면 +, 다시 잡았으면 −, 없으면 0)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long syncCountedDiscount(long reservationId, String shortMessage) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.id, c.discount_applied, c.budget_counted_amount, e.id AS event_id, e.region_id, e.budget_released_at
                FROM coupon c JOIN association_coupon_event e ON e.id = c.association_event_id
                WHERE c.reservation_id = ? AND c.status IN ('applied', 'used')
                FOR UPDATE
                """, reservationId);
        if (rows.isEmpty() || rows.get(0).get("budget_released_at") == null) {
            return 0;
        }
        Map<String, Object> c = rows.get(0);
        long actual = longOrZero(c, "discount_applied");
        long counted = longOrZero(c, "budget_counted_amount");
        long delta = counted - actual;
        if (delta != 0) {
            postBudgetDelta(num(c, "region_id"), delta, reservationId, num(c, "event_id"), shortMessage);
        }
        jdbc.update("UPDATE coupon SET budget_counted_amount = ? WHERE id = ?", actual, num(c, "id"));
        return delta;
    }

    /**
     * 예산을 돌려준 뒤 상인회 쿠폰 예약이 취소되면(손님 취소 · 가게 거절 · 자동 거절 · 자동 취소), 반환 때 그 쿠폰 몫으로 센 금액을
     * 기금으로 돌려주고 센 금액을 비운다. 쓰지 않은 쿠폰 몫이 기금에서 빠진 채 남지 않게 한다.
     * 늦은 방문으로 복원되면 센 금액이 비어 있으므로 {@link #syncCountedDiscount}가 실제 할인액만큼 다시 잡는다.
     * {@link #lockForReservation}으로 쿠폰 → 행사를 먼저 잠근 같은 트랜잭션에서 부른다.
     *
     * @return 기금에 돌려준 금액(없으면 0)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long returnCountedOnCancel(long reservationId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.id, c.budget_counted_amount, e.id AS event_id, e.region_id
                FROM coupon c JOIN association_coupon_event e ON e.id = c.association_event_id
                WHERE c.reservation_id = ? AND e.budget_released_at IS NOT NULL AND c.budget_counted_amount IS NOT NULL
                FOR UPDATE
                """, reservationId);
        long returned = 0;
        for (Map<String, Object> c : rows) {
            long counted = num(c, "budget_counted_amount");
            if (counted > 0) {
                wallets.post(WalletOwner.fund(num(c, "region_id")), WalletTxType.FUND_BUDGET_RELEASED,
                        counted, reservationId, num(c, "event_id"));
                returned += counted;
            }
            jdbc.update("UPDATE coupon SET budget_counted_amount = NULL WHERE id = ?", num(c, "id"));
        }
        return returned;
    }

    /**
     * 금액 정정으로 상인회 쿠폰 할인액이 바뀐 뒤(E25 ②) 예산 차이를 맞춘다(D27 2단계, FR-STL-09).
     * 행사 잠금(lockCouponEvent)을 쥔 같은 트랜잭션에서 부른다.
     * <ul>
     *   <li>반환 전: 아무것도 하지 않는다. 반환할 때 고친 할인액으로 센다</li>
     *   <li>반환 뒤: '센 금액 − 새 할인액'만큼 기금에 넣거나(+) 기금에서 다시 잡는다(−, 모자라면 {@code insufficient_balance}).
     *       센 금액을 새 할인액으로 바꾼다</li>
     * </ul>
     *
     * @return 기금 거래 id(차이가 없거나 반환 전이면 null)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long settleCorrectedDiscount(LockedCouponEvent event, long couponId, long reservationId, int discountAfter) {
        if (event == null || !event.tx().isCurrent()) {
            throw new IllegalStateException("지금 트랜잭션에서 잠근 행사가 아니다");
        }
        if (!event.budgetReleased()) {
            return null;
        }
        // 잠근 쿠폰의 최신 값을 읽는다(잠금 읽기). 일반 SELECT는 트랜잭션 앞쪽 조회 시점의 값을 보여 줘서,
        // 그 사이 먼저 커밋된 예산 반환이 남긴 센 금액을 놓치고 차액을 한 번 더 반영할 수 있다
        Integer counted = jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ? FOR UPDATE", Integer.class, couponId);
        long delta = (counted == null ? 0 : counted) - (long) discountAfter;
        Long txId = null;
        if (delta != 0) {
            txId = postBudgetDelta(event.regionId(), delta, reservationId, event.eventId(), WalletService.FUND_SHORT_CORRECTION);
        }
        jdbc.update("UPDATE coupon SET budget_counted_amount = ? WHERE id = ?", discountAfter, couponId);
        return txId;
    }

    /** 기금 예산 증감 기록: +면 돌려줌(released), −면 다시 잡음(reserved). 거래 id를 돌려준다 */
    private long postBudgetDelta(long regionId, long delta, long reservationId, long eventId, String shortMessage) {
        return wallets.postTx(WalletOwner.fund(regionId),
                delta > 0 ? WalletTxType.FUND_BUDGET_RELEASED : WalletTxType.FUND_BUDGET_RESERVED,
                delta, reservationId, eventId, shortMessage);
    }

    /** 한 장 최대 할인액: 정액은 할인 금액, 정률은 최대 할인액(상인회 쿠폰은 필수) */
    private static long perCoupon(Map<String, Object> e) {
        Object v = "fixed_discount".equals(e.get("benefit_type")) ? e.get("discount_amount") : e.get("max_discount_amount");
        if (v == null) {
            throw new ApiException(ErrorCode.INVALID);
        }
        return ((Number) v).longValue();
    }

    private static long num(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }

    private static long longOrZero(Map<String, Object> row, String column) {
        Object v = row.get(column);
        return v == null ? 0 : ((Number) v).longValue();
    }
}

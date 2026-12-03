package com.alleycrm.reservation;

import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.reservation.request.SlotRules;
import com.alleycrm.reservation.request.StoreSlotReader;
import com.alleycrm.reservation.request.StoreSnapshot;
import com.alleycrm.setting.SettingKey;
import com.alleycrm.store.StoreJoinStatus;
import com.alleycrm.setting.SettingService;
import com.alleycrm.settlement.SettlementLock;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.FundBudgetService;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 예약 상태를 바꾸는 단 하나의 곳(D6 손님 취소 · D8 변경, D28 사장님 확정 취소 · 옛 신청 전환, D4 자동 취소).
 * 바꿀 때마다 {@link ReservationStatusChangedEvent}를 내보낸다. 자동 작업의 실행 주기는 D7(스케줄)이 정한다.
 */
@Service
public class ReservationStateService {

    private static final Logger log = LoggerFactory.getLogger(ReservationStateService.class);

    private final ReservationRepository reservations;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final SettingService settings;
    private final StoreSlotReader slots;
    private final WalletService wallets;
    private final SettlementLock settlementLocks;
    private final FundBudgetService fundBudgets;
    private final TransactionTemplate perRow;

    public ReservationStateService(ReservationRepository reservations, JdbcTemplate jdbc, Clock clock,
            ApplicationEventPublisher events, SettingService settings,
            StoreSlotReader slots, WalletService wallets, SettlementLock settlementLocks, FundBudgetService fundBudgets,
            PlatformTransactionManager txManager) {
        this.perRow = new TransactionTemplate(txManager);
        this.perRow.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.settlementLocks = settlementLocks;
        this.fundBudgets = fundBudgets;
        this.reservations = reservations;
        this.jdbc = jdbc;
        this.clock = clock;
        this.events = events;
        this.settings = settings;
        this.slots = slots;
        this.wallets = wallets;
    }

    /**
     * 손님 취소(D6, FR-RSV-06): 신청 · 확정 예약만. 다른 손님 예약은 없는 것처럼 404(#5).
     * <ul>
     *   <li>예약 시각 24시간 전까지: 100% 환불(#1 · #4, 가게 마감과 상관없이 보장)</li>
     *   <li>그 뒤 가게 취소 마감(예약 시각 − cancel_deadline_hours) 전: 가게 비율, 없으면 권역 설정값(#2). 1원 미만 버림</li>
     *   <li>마감이 지남: 거절(#3, conflict)</li>
     * </ul>
     * 환불 · 쿠폰 적용 취소 · 알림은 상태 변경 이벤트를 받는 쪽이 한다.
     */
    @Transactional
    public Reservation cancelByCustomer(long customerId, long reservationId) {
        Reservation r = reservations.findForUpdate(reservationId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (r.getCustomerId() != customerId) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        if (!ReservationStatus.REQUESTED.equals(r.getStatus()) && !ReservationStatus.CONFIRMED.equals(r.getStatus())) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        Instant now = now();
        String from = r.getStatus();
        Integer refund = customerCancelRefund(r.getStoreId(), r.getStartAt(), r.getDepositAmount(), now);
        if (refund == null) {
            throw new ApiException(ErrorCode.CONFLICT); // 가게 취소 마감이 지남(#3)
        }
        cancelAndReturnBudget(r, from, false, true, () -> r.cancelByCustomer(refund, now));
        return r;
    }

    /**
     * 지금 손님이 취소하면 돌려받을 예약금(D6 규칙). 마감이 지나 취소할 수 없으면 null.
     * 내 예약 목록(D13)이 '취소할 때 환불 금액' 안내에 같이 쓴다. 상태는 보지 않는다(부르는 쪽이 신청 · 확정만).
     */
    public Integer customerCancelRefund(long storeId, Instant startAt, int depositAmount, Instant now) {
        if (!now.isAfter(startAt.minus(Duration.ofHours(24)))) {
            return depositAmount;
        }
        Map<String, Object> s = jdbc.queryForMap(
                "SELECT region_id, cancel_deadline_hours, late_cancel_refund_rate FROM store WHERE id = ?", storeId);
        Instant deadline = startAt.minus(Duration.ofHours(((Number) s.get("cancel_deadline_hours")).longValue()));
        if (!now.isBefore(deadline)) {
            return null;
        }
        BigDecimal rate = s.get("late_cancel_refund_rate") != null
                ? (BigDecimal) s.get("late_cancel_refund_rate")
                : settings.getDecimal(((Number) s.get("region_id")).longValue(),
                        SettingKey.LATE_CANCEL_REFUND_RATE);
        return rate.multiply(BigDecimal.valueOf(depositAmount))
                .setScale(0, RoundingMode.DOWN).intValueExact();
    }

    /** 사장님 취소 사유 최대 길이(D28, reservation.cancel_note) */
    static final int MAX_CANCEL_NOTE = 200;

    /**
     * 사장님 확정 취소(D28): 확정 → 취소(가게 측 취소 store_rejected). 예약 시각 전까지만. 사유(앞뒤 공백 뺀 1~200자)는 필수다.
     * 환불 100% · 쿠폰 적용 취소 · 손님 알림은 상태 변경 이벤트를 받는 쪽이 한다. 다른 가게 예약은 없는 것처럼 404.
     */
    @Transactional
    public Reservation cancelByOwner(long storeId, long reservationId, String reason) {
        String note = reason == null ? "" : reason.strip();
        if (note.isEmpty() || note.length() > MAX_CANCEL_NOTE) {
            throw new ApiException(ErrorCode.INVALID);
        }
        Reservation r = lockOwn(storeId, reservationId);
        requireStatus(r, ReservationStatus.CONFIRMED);
        Instant now = now();
        if (!now.isBefore(r.getStartAt())) {
            throw new ApiException(ErrorCode.CONFLICT); // 예약 시각이 지나면 방문 처리 · 자동 취소 쪽이다
        }
        cancelAndReturnBudget(r, ReservationStatus.CONFIRMED, false, true, () -> r.cancelByStore(note, now));
        return r;
    }

    /**
     * 옛 신청 예약 한 건 전환(D28, {@link LegacyReservationTransition}): 가게를 잠그고 같은 시각 확정 예약 수가 정원보다 적으면 확정,
     * 아니면 가게 측 취소(store_rejected, 100% 환불 · 쿠폰 적용 취소). 이미 처리된 행이면 아무것도 하지 않는다.
     *
     * @return 확정했으면 true, 취소했으면 false, 건너뛰었으면 null
     */
    @Transactional
    public Boolean transitionLegacyRequested(long reservationId) {
        Reservation r = reservations.findForUpdate(reservationId).orElse(null);
        if (r == null || !ReservationStatus.REQUESTED.equals(r.getStatus())) {
            return null;
        }
        if (r.getPendingStartAt() != null) {
            // 옛 변경 대기(확정 → 신청): 바꿀 값을 버리고 원래 예약으로 확정 유지
            r.discardPendingChange();
            return null;
        }
        StoreSnapshot store = slots.lock(r.getStoreId()).orElseThrow();
        Instant now = now();
        if (slots.taken(store.id(), r.getStartAt()) < store.capacityPerSlot()) {
            r.confirm(now);
            publish(r, ReservationStatus.REQUESTED, true);
            return true;
        }
        cancelAndReturnBudget(r, ReservationStatus.REQUESTED, true, false, () -> r.cancel(CancelReason.STORE_REJECTED, now));
        return false;
    }

    /** 옛 변경 대기가 남은 확정 예약 한 건(D28 전환): 바꿀 값을 버리고 원래 예약 유지. 버렸으면 true */
    @Transactional
    public boolean discardLegacyPendingChange(long reservationId) {
        Reservation r = reservations.findForUpdate(reservationId).orElse(null);
        if (r == null || (r.getPendingStartAt() == null && r.getPendingPartySize() == null)) {
            return false;
        }
        if (!ReservationStatus.REQUESTED.equals(r.getStatus()) && !ReservationStatus.CONFIRMED.equals(r.getStatus())) {
            return false;
        }
        r.discardPendingChange();
        return true;
    }

    /** 방문 금액 상한(원). 입력 실수를 막는 값이다 */
    static final int MAX_VISIT_AMOUNT = 10_000_000;

    /**
     * 사장님 방문 처리: 확정 → 방문(FR-RSV-09 #1). 결제 금액(쿠폰 할인 전)이 없으면 거절(#2).
     * 상태 변경 이벤트와 '방문 처리됨' 이벤트를 같은 트랜잭션에서 내보낸다. 쿠폰은 건드리지 않는다(#3).
     */
    @Transactional
    public Reservation visit(long storeId, long reservationId, Integer visitAmount) {
        requireValidVisitAmount(visitAmount);
        Reservation r = lockOwn(storeId, reservationId);
        requireStatus(r, ReservationStatus.CONFIRMED);
        // 잠금 순서 쿠폰 → 행사 → 지갑(D27). 할인 기록(E) 뒤, 행사 예산을 이미 돌려줬으면 센 금액과의 차이를 맞춘다
        fundBudgets.lockForReservation(r.getId());
        Instant now = now();
        r.visit(visitAmount, now);
        publish(r, ReservationStatus.CONFIRMED, false);
        publishVisitProcessed(r, visitAmount, now, now);
        fundBudgets.syncCountedDiscount(r.getId());
        return r;
    }

    /**
     * 늦은 방문 처리(D23 · D25, FR-STL-09 #2 · #4, FR-RSV-02 #4): 자동 취소된 예약을 취소 → 방문. 상인회 대리 처리(D25)가
     * 조치 대기 미처리 신고를 잠근 뒤 같은 트랜잭션에서 부른다(신고 확인은 그쪽, 11-30 ① 상인회만). 소개 수수료 · 쿠폰 되돌리기 · 방문 금액 알림은 방문 처리와 같이 이벤트로 진행된다.
     * 정산 달은 원래 예약 달(#3). 예약금은 자동 취소 때 돌려주지 않았으므로 움직이지 않는다.
     */
    @Transactional
    public Reservation lateVisit(long storeId, long reservationId, Integer visitAmount) {
        requireValidVisitAmount(visitAmount);
        // 잠금 순서 권역 → 예약(신고 접수 · 정산 확정 · 대리 처리와 같은 순서). 가게의 권역은 바뀌지 않으므로 먼저 읽는다
        long regionId = StoreRegion.of(jdbc, storeId);
        settlementLocks.lockRegion(regionId);
        Reservation r = lockOwn(storeId, reservationId);
        requireStatus(r, ReservationStatus.CANCELED);
        if (!CancelReason.AUTO_CANCELED.equals(r.getCancelReason())) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        // 정산 달은 원래 예약 달. 그 달이 확정됐으면 바꾸지 않는다(11-29 결정 5)
        settlementLocks.requireOpen(regionId, ServiceTime.month(r.getStartAt()));
        // 잠금 순서 쿠폰 → 행사 → 지갑(D27): 수수료 · 쿠폰 리스너가 지갑을 잠그기 전에 상인회 쿠폰과 행사를 먼저 잠근다
        fundBudgets.lockForReservation(r.getId());
        Instant now = now();
        r.lateVisit(visitAmount, now);
        publish(r, ReservationStatus.CANCELED, false);
        publishVisitProcessed(r, visitAmount, now, r.getStartAt());
        // 쿠폰 복원 · 할인 기록(E, 같은 트랜잭션 리스너) 뒤: 이미 반환된 상인회 행사 예산이면 실제 할인액만큼 다시 잡는다
        fundBudgets.syncCountedDiscount(r.getId());
        return r;
    }

    private static void requireValidVisitAmount(Integer visitAmount) {
        if (visitAmount == null || visitAmount < 0 || visitAmount > MAX_VISIT_AMOUNT) {
            throw new ApiException(ErrorCode.INVALID);
        }
    }

    /** 마지막 인자는 정산 달을 정하는 기준 시각: 방문 처리는 지금, 늦은 방문 처리는 원래 예약 시각 */
    private void publishVisitProcessed(Reservation r, int visitAmount, Instant now, Instant settledAt) {
        events.publishEvent(new VisitProcessedEvent(r.getId(), r.getStoreId(), r.getCustomerId(), visitAmount, now,
                r.getCourseProposalId(), r.getSenderStoreId(), settledAt));
    }

    /**
     * 취소 공통 순서: 잠금 예약 → 쿠폰 → 행사 → 지갑(D27). 쿠폰 · 행사를 먼저 잠그고 취소한 뒤 상태 변경 이벤트를 내보내고,
     * 이미 반환된 상인회 행사 예산이면 그 쿠폰 몫으로 센 금액을 기금에 돌려준다.
     *
     * @param flush 이벤트 리스너가 DB에서 환불 금액 · 취소 사유를 읽어야 하면 true(요청 경로)
     */
    private void cancelAndReturnBudget(Reservation r, String from, boolean byScheduler, boolean flush, Runnable cancel) {
        fundBudgets.lockForReservation(r.getId());
        cancel.run();
        if (flush) {
            reservations.saveAndFlush(r);
        }
        publish(r, from, byScheduler);
        fundBudgets.returnCountedOnCancel(r.getId());
    }

    /** 자동 작업의 한 건 = 한 트랜잭션. 실패한 건은 로그만 남기고 넘어간다(다음 회차에 다시 대상이 된다) */
    private int eachInOwnTx(List<Long> ids, String job, java.util.function.LongPredicate one) {
        int n = 0;
        for (Long id : ids) {
            try {
                if (Boolean.TRUE.equals(perRow.execute(t -> one.test(id)))) {
                    n++;
                }
            } catch (RuntimeException ex) {
                log.error("{} 실패: reservation {}", job, id, ex);
            }
        }
        return n;
    }

    /**
     * 자동 취소(FR-RSV-02 #1): 확정 예약이 예약일 다음 날이 끝날 때까지 방문 처리 · 취소 없음 → 취소(자동 취소).
     * 운영 시간대 기준 '예약일 + 2일 00:00'이 지나면 대상이다. D7이 주기적으로 부른다.
     *
     * 예약 시각에 가게가 휴업 · 운영 중단이었으면 가게 측 취소(store_rejected, 100% 환불)로 남긴다(12-01).
     * 한 건씩 따로 커밋한다.
     *
     * @return 바꾼 건수
     */
    public int autoCancelDue() {
        Instant now = now();
        // start_at < (오늘 - 1일) 00:00 → 예약일이 그저께 이전 = 예약일 다음 날(어제)이 이미 끝남
        LocalDate today = LocalDate.ofInstant(now, ServiceTime.ZONE);
        Instant cutoff = today.minusDays(1).atStartOfDay(ServiceTime.ZONE).toInstant();
        List<Long> ids = jdbc.queryForList("""
                SELECT id FROM reservation WHERE status = ? AND start_at < ? ORDER BY id
                """, Long.class, ReservationStatus.CONFIRMED, utc(cutoff));
        return eachInOwnTx(ids, "자동 취소", id -> {
            Reservation r = reservations.findForUpdate(id).orElseThrow();
            if (!ReservationStatus.CONFIRMED.equals(r.getStatus())) {
                return false;
            }
            String reason = storeClosedAtStart(id) ? CancelReason.STORE_REJECTED : CancelReason.AUTO_CANCELED;
            // 늦은 방문으로 복원되면 그때 실제 할인액만큼 다시 잡는다(syncCountedDiscount)
            cancelAndReturnBudget(r, ReservationStatus.CONFIRMED, true, false, () -> r.cancel(reason, now));
            return true;
        });
    }

    /**
     * 예약 시각에 가게가 휴업(paused) · 운영 중단(closed)이었는지(11-30 (2)). 영업 상태는 지금 값과 바뀐 시각만 남으므로,
     * 지금도 닫혀 있고 예약 시각 전에 닫혔으면 그렇다고 본다(자동 취소 전에 다시 열었으면 알 수 없다).
     */
    private boolean storeClosedAtStart(long reservationId) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM reservation r JOIN store s ON s.id = r.store_id
                WHERE r.id = ? AND s.business_status IN ('paused', 'closed')
                  AND (s.business_status_changed_at IS NULL OR s.business_status_changed_at <= r.start_at)
                """, Integer.class, reservationId);
        return n != null && n > 0;
    }

    /**
     * 손님 예약 변경(D8 · D28, FR-RSV-07): 확정 예약만, 가게 취소 마감 전까지. 새 시각 · 인원을 예약 신청과 같은 규칙
     * (영업시간 · 휴무일 · 기간 · 자리 · 최대 인원)으로 가게 잠금 아래 확인하고, 맞으면 바로 반영한다(확정 유지).
     * 예약금 차액은 예약할 때의 1인 예약금으로 세어 바로 정산한다. 더 내야 하는데 회원 잔액이 모자라면
     * insufficient_balance로 거절하고 원래 예약 · 예약금 · 쿠폰은 그대로 둔다(트랜잭션 롤백).
     */
    @Transactional
    public Reservation change(long customerId, long reservationId, Instant newStart, Integer newParty) {
        // 잠금 순서 가게 → 예약(신규 신청과 같다). 예약을 먼저 잠그면 두 변경이 서로의 예약 · 가게를 기다려 교착이 났다(D29 재현).
        // 가게 ID는 바뀌지 않으므로 잠그기 전에 읽어도 된다
        Long storeId = jdbc.queryForList("SELECT store_id FROM reservation WHERE id = ?", Long.class, reservationId)
                .stream().findFirst().orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        slots.lock(storeId);
        Reservation r = reservations.findForUpdate(reservationId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (r.getCustomerId() != customerId) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        if (!ReservationStatus.CONFIRMED.equals(r.getStatus())) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        Instant now = now();
        if (customerCancelRefund(r.getStoreId(), r.getStartAt(), r.getDepositAmount(), now) == null) {
            throw new ApiException(ErrorCode.CONFLICT); // 가게 취소 마감이 지남(11-27)
        }
        Instant start = newStart == null ? r.getStartAt() : newStart;
        int party = newParty == null ? r.getPartySize() : newParty;
        if (party < 1 || (start.equals(r.getStartAt()) && party == r.getPartySize())) {
            throw new ApiException(ErrorCode.INVALID); // 바뀐 값이 없음
        }
        checkSlot(r, start, party, now);
        if (slots.hasActiveOf(r.getStoreId(), r.getCustomerId(), start, r.getId())) {
            throw new ApiException(ErrorCode.CONFLICT); // 같은 손님 · 같은 시각 중복(12-01)
        }
        int newDeposit = bookedPerPerson(r) * party;
        int diff = newDeposit - r.getDepositAmount();
        if (diff > 0 && !canPay(r, diff)) {
            throw new ApiException(ErrorCode.INSUFFICIENT_BALANCE);
        }
        if (diff != 0) {
            settleDeposit(r, diff);
        }
        r.applyChange(start, party, newDeposit);
        publish(r, ReservationStatus.CONFIRMED, false, ReservationStatusChangedEvent.CHANGED);
        return r;
    }

    /** 새 시각 · 인원이 예약 신청 규칙에 맞는지(D2 · D5와 같은 규칙). 자기 예약이 이미 그 시각이면 자리 계산에서 뺀다 */
    private StoreSnapshot checkSlot(Reservation r, Instant start, int party, Instant now) {
        StoreSnapshot store = slots.lock(r.getStoreId())
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (store.maxPartySize() != null && party > store.maxPartySize()) {
            throw new ApiException(ErrorCode.INVALID);
        }
        LocalDate today = LocalDate.ofInstant(now, ServiceTime.ZONE);
        LocalDate day = LocalDate.ofInstant(start, ServiceTime.ZONE);
        boolean taken = slots.taken(store.id(), start) - (start.equals(r.getStartAt()) ? 1 : 0) >= store.capacityPerSlot();
        // 탈퇴 신청 중이면 새 시각 · 인원으로 바꾸는 변경도 받지 않는다(기존 예약은 그대로, D25)
        if (!"open".equals(store.businessStatus()) || !store.reservationEnabled() || !start.isAfter(now)
                || StoreJoinStatus.WITHDRAW_REQUESTED.equals(store.joinStatus())
                || day.isAfter(today.plusDays(store.bookingWindowDays()))
                || !SlotRules.isSlotStart(store, start) || taken) {
            throw new ApiException(ErrorCode.SLOT_UNAVAILABLE);
        }
        return store;
    }

    /** 예약금 차액 정산(11-27): diff > 0이면 더 내고, < 0이면 돌려받는다 */
    private void settleDeposit(Reservation r, int diff) {
        String type = diff > 0 ? WalletTxType.DEPOSIT_PAID : WalletTxType.DEPOSIT_REFUNDED;
        if (isMember(r.getCustomerId())) {
            wallets.post(WalletOwner.customer(r.getCustomerId()), type, -diff, r.getId());
        } else {
            String phone = jdbc.queryForObject("SELECT phone FROM customer WHERE id = ?", String.class, r.getCustomerId());
            wallets.recordGuest(phone, type, -diff, r.getId());
        }
    }

    /** 예약할 때의 1인 예약금 */
    private static int bookedPerPerson(Reservation r) {
        return r.getDepositAmount() / r.getPartySize();
    }

    /** 더 낼 금액을 낼 수 있나. 비회원은 가상 납부 기록이라 늘 된다 */
    private boolean canPay(Reservation r, int amount) {
        return !isMember(r.getCustomerId()) || wallets.balance(WalletOwner.customer(r.getCustomerId())) >= amount;
    }

    private boolean isMember(long customerId) {
        return "member".equals(jdbc.queryForObject("SELECT type FROM customer WHERE id = ?", String.class, customerId));
    }

    private Reservation lockOwn(long storeId, long reservationId) {
        Reservation r = reservations.findForUpdate(reservationId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (r.getStoreId() != storeId) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return r;
    }

    private static void requireStatus(Reservation r, String status) {
        if (!status.equals(r.getStatus())) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
    }

    private void publish(Reservation r, String from, boolean byScheduler) {
        publish(r, from, byScheduler, null);
    }

    /** change: 예약 변경(D8)일 때만 ReservationStatusChangedEvent.CHANGED */
    private void publish(Reservation r, String from, boolean byScheduler, String change) {
        events.publishEvent(new ReservationStatusChangedEvent(r.getId(), r.getStoreId(), r.getCustomerId(),
                from, r.getStatus(), r.getCancelReason(), byScheduler, change));
    }

    private Instant now() {
        return Instant.now(clock);
    }
}

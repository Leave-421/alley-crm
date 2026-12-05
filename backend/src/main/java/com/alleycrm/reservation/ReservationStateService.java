package com.alleycrm.reservation;

import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.coupon.service.CouponApplicationService;
import com.alleycrm.coupon.service.CouponCancelRestoreRule;
import com.alleycrm.reservation.request.StoreSlotReader;
import com.alleycrm.reservation.request.StoreSnapshot;
import com.alleycrm.settlement.SettlementLock;
import com.alleycrm.wallet.FundBudgetService;
import com.alleycrm.wallet.WalletService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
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
    private final StoreSlotReader slots;
    private final CancelRefundPolicy refunds;
    private final ReservationChangeService changes;
    private final SettlementLock settlementLocks;
    private final FundBudgetService fundBudgets;
    private final TransactionTemplate perRow;
    private final StoreClosureHistory closures;
    private final ClosureCancelTargets closureTargets;
    private final CouponApplicationService couponApplications;

    public ReservationStateService(ReservationRepository reservations, JdbcTemplate jdbc, Clock clock,
            ApplicationEventPublisher events, StoreSlotReader slots, SettlementLock settlementLocks,
            FundBudgetService fundBudgets, CancelRefundPolicy refunds, ReservationChangeService changes,
            PlatformTransactionManager txManager, StoreClosureHistory closures,
            ClosureCancelTargets closureTargets, CouponApplicationService couponApplications) {
        this.closureTargets = closureTargets;
        this.couponApplications = couponApplications;
        this.closures = closures;
        this.perRow = new TransactionTemplate(txManager);
        this.perRow.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.settlementLocks = settlementLocks;
        this.fundBudgets = fundBudgets;
        this.reservations = reservations;
        this.jdbc = jdbc;
        this.clock = clock;
        this.events = events;
        this.slots = slots;
        this.refunds = refunds;
        this.changes = changes;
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
        lockStoreOf(reservationId);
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
     * 지금 손님이 취소하면 돌려받을 예약금(D6 규칙, {@link CancelRefundPolicy}). 마감이 지나 취소할 수 없으면 null.
     * 내 예약 목록(D13)이 '취소할 때 환불 금액' 안내에 같이 쓴다.
     */
    public Integer customerCancelRefund(long storeId, Instant startAt, int depositAmount, Instant now) {
        return refunds.customerCancelRefund(storeId, startAt, depositAmount, now);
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
        lockStore(storeId); // 가게 → 예약(쿠폰 복원이 가게 상태를 잠근 채 판단한다, E28 · E32)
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
     * 휴업으로 취소될 확정 예약(D30 #491, 12-04 최종 계약 1-5 preview · 4장 「취소 대상 조회」). 잠그지 않는 안내용 조회다.
     * 휴업 날짜 범위(Asia/Seoul, 시작일 ~ 종료 예정일 양 끝 포함, 종료 예정일 null = 무기한) 안이고 아직 시작하지 않은 확정 예약을
     * ID 오름차순으로 돌려준다. {@code refundAmount}는 예상 환불액(남은 예약금 전액). 새로 포함되는 범위만 넘기는 것은 부르는 쪽(C26)이 정한다.
     */
    @Transactional(readOnly = true)
    public List<ClosureTarget> closureTargets(long storeId, LocalDate startDate, LocalDate expectedEndDate) {
        return closureTargets.read(storeId, startDate, expectedEndDate, now(), false);
    }

    /** {@link #closureTargets}를 여러 범위에(C26 PUT의 새로 포함되는 범위, 앞뒤로 넓히면 둘). ID 오름차순 한 번씩, 범위가 없으면 빈 목록 */
    @Transactional(readOnly = true)
    public List<ClosureTarget> closureTargets(long storeId, List<ClosureRange> ranges) {
        return closureTargets.read(storeId, ranges, now(), false);
    }

    /**
     * {@link #closureTargets}와 같은 대상을 휴업 저장 트랜잭션 안에서 잠그고 최신 값으로 읽는다(가게 → 예약 ID 오름차순, 9장).
     * C26 PUT이 대상 버전을 다시 계산할 때 쓴다. 가게 행을 이미 잠갔어도 다시 잠근다(같은 트랜잭션이면 그대로 통과).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ClosureTarget> lockClosureTargets(long storeId, LocalDate startDate, LocalDate expectedEndDate) {
        return lockClosureTargets(storeId, List.of(new ClosureRange(startDate, expectedEndDate)));
    }

    /** {@link #lockClosureTargets}를 여러 범위에. 잠그는 읽기는 한 번(예약 잠금이 한 묶음) */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ClosureTarget> lockClosureTargets(long storeId, List<ClosureRange> ranges) {
        lockStore(storeId);
        return closureTargets.read(storeId, ranges, now(), true);
    }

    /**
     * 휴업 취소 · 전액 환불(D30 #491, 12-04 최종 계약 5장 「다건 취소 · 전액 환불」). C26 휴업 PUT이 일정 저장과 <b>같은 트랜잭션</b>에서
     * 부른다(트랜잭션이 없으면 거절). 범위는 {@link #closureTargets}와 같다.
     * <ol>
     *   <li>잠금: 가게 → 대상 예약(ID 오름차순) → 쿠폰 → 행사 → 지갑(손님 → 기금), 각각 ID 오름차순(9장)</li>
     *   <li>한 건씩 다시 확인: 확정 · 그 가게 · 예약 시각 전인 것만. 이미 취소 · 방문 · 시작한 예약은 건너뛴다</li>
     *   <li>기존 한 건 취소 순서({@code cancelAndReturnBudget})로 가게 측 취소(store_rejected) + 취소 상세 closure.
     *       같은 트랜잭션의 리스너가 남은 예약금 전액 환불 · 실제 환불액 기록 · 쿠폰 적용 취소를 하고, 손님 알림은 커밋 뒤 한 번 간다</li>
     * </ol>
     * 중간에 하나라도 실패하면 예외가 그대로 올라가 일정 저장까지 함께 롤백된다.
     *
     * @return 이번 호출에서 실제로 취소한 예약과 실제 환불액 합. 대상이 없으면 0건
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ClosureCancelResult cancelForClosure(long storeId, LocalDate startDate, LocalDate expectedEndDate) {
        return cancelForClosure(storeId, List.of(new ClosureRange(startDate, expectedEndDate)));
    }

    /**
     * {@link #cancelForClosure}를 여러 범위에 한 번에(C26 PUT이 앞뒤로 함께 넓힐 때). 대상을 한 번에 모아 잠그므로 같은 예약이 두 번
     * 처리되지 않고, 잠금 순서(가게 → 예약 → 쿠폰 → 행사 → 지갑)도 한 묶음으로 지킨다. 범위가 없으면 0건.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ClosureCancelResult cancelForClosure(long storeId, List<ClosureRange> ranges) {
        if (ranges.isEmpty()) {
            return new ClosureCancelResult(List.of(), 0);
        }
        List<Long> ids = lockClosureTargets(storeId, ranges).stream().map(ClosureTarget::reservationId).toList();
        if (ids.isEmpty()) {
            return new ClosureCancelResult(List.of(), 0);
        }
        closureTargets.lockRelated(storeId, ids, closureTargets.memberCustomers(closureTargets.customersOf(ids).values()));
        Instant now = now();
        List<Long> canceled = new ArrayList<>();
        long totalRefund = 0;
        for (Long id : ids) {
            Reservation r = reservations.findForUpdate(id).orElseThrow();
            if (r.getStoreId() != storeId || !ReservationStatus.CONFIRMED.equals(r.getStatus()) || !now.isBefore(r.getStartAt())) {
                continue;
            }
            cancelAndReturnBudget(r, ReservationStatus.CONFIRMED, false, true, () -> r.cancelByClosure(now));
            canceled.add(id);
            totalRefund += r.getRefundAmount() == null ? 0 : r.getRefundAmount();
        }
        return new ClosureCancelResult(List.copyOf(canceled), totalRefund);
    }

    private void lockStore(long storeId) {
        jdbc.queryForList("SELECT id FROM store WHERE id = ? FOR UPDATE", Long.class, storeId);
    }

    /**
     * 옛 신청 예약 한 건 전환(D28, {@link LegacyReservationTransition}): 가게를 잠그고 같은 시각 확정 예약 수가 정원보다 적으면 확정,
     * 아니면 가게 측 취소(store_rejected, 100% 환불 · 쿠폰 적용 취소). 이미 처리된 행이면 아무것도 하지 않는다.
     *
     * @return 확정했으면 true, 취소했으면 false, 건너뛰었으면 null
     */
    @Transactional
    public Boolean transitionLegacyRequested(long reservationId) {
        // 잠금 순서 가게 → 예약(신청 · 변경 · 취소와 같다). 예전에는 예약 → 가게였다(D30 #491에서 뒤집음)
        Long storeId = storeOf(reservationId).orElse(null);
        if (storeId == null) {
            return null;
        }
        StoreSnapshot store = slots.lock(storeId).orElseThrow();
        Reservation r = reservations.findForUpdate(reservationId).orElse(null);
        if (r == null || !ReservationStatus.REQUESTED.equals(r.getStatus())) {
            return null;
        }
        if (r.getPendingStartAt() != null) {
            // 옛 변경 대기(확정 → 신청): 바꿀 값을 버리고 원래 예약으로 확정 유지
            r.discardPendingChange();
            return null;
        }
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
        fundBudgets.syncCountedDiscount(r.getId(), WalletService.FUND_SHORT);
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
        fundBudgets.syncCountedDiscount(r.getId(), WalletService.FUND_SHORT_LATE_VISIT);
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
     * 취소 공통 순서: 잠금 가게 → 예약 → 쿠폰 → 행사 → 지갑(D27 · D30). 부르는 쪽이 가게 · 예약을 이미 잠갔다. 쿠폰 · 행사를 잠그고
     * 취소한 뒤 상태 변경 이벤트를 내보내고(같은 트랜잭션 리스너: 환불 · 쿠폰 적용 취소), 이미 반환된 상인회 행사 예산이면 그 쿠폰 몫으로
     * 센 금액을 기금에 돌려준다(③ 기금 보정). 그다음 복원 대상 취소면 같은 쿠폰을 다시 쓸 수 있게 연결을 푼다(④ ~ ⑥, E28 · E32,
     * 12-04 최종 계약 6장 · 8-2). 기금 보정이 연결을 기준으로 쿠폰을 찾으므로 해제는 반드시 보정 뒤다.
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
        if (CouponCancelRestoreRule.isRestoreCandidate(r.getStatus(), r.getCancelReason())) {
            // 해제는 예약 행을 JDBC로 다시 읽으므로 아직 flush하지 않은 취소(자동 취소 경로)를 먼저 내보낸다
            reservations.flush();
            couponApplications.releaseForReuse(r.getId());
        }
    }

    /** 예약의 가게 ID. 바뀌지 않는 칸이라 잠그기 전에 읽어도 된다. 예약이 없으면 비어 있다 */
    private Optional<Long> storeOf(long reservationId) {
        return jdbc.queryForList("SELECT store_id FROM reservation WHERE id = ?", Long.class, reservationId).stream().findFirst();
    }

    /**
     * 취소 경로의 가게 선잠금(D30 #491, E28 경쟁 재현 대응): 가게 → 예약. 쿠폰 복원이 가게의 운영 중단 · 탈퇴 여부를 잠근 채 판단하게 해,
     * 복원과 운영 중단 일괄 적용 취소가 엇갈려 운영 중단 가게에 쓸 수 있는 쿠폰이 남지 않게 한다. 예약이 없으면 아무것도 잠그지 않는다
     */
    private void lockStoreOf(long reservationId) {
        storeOf(reservationId).ifPresent(this::lockStore);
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
            lockStoreOf(id);
            Reservation r = reservations.findForUpdate(id).orElseThrow();
            if (!ReservationStatus.CONFIRMED.equals(r.getStatus())) {
                return false;
            }
            // 휴업(paused) 중이면 휴업으로 인한 취소(취소 상세 closure), 운영 중단(closed) 중이면 가게 측 취소만(상세 없음),
            // 둘 다 전액 환불 · 실제 환불액 기록. 영업 중이면 일반 미방문(환불 없음, refund_amount null). D30 #491 · 12-04 계약 1-4
            Optional<String> closed = closures.closedStatusAt(r.getStoreId(), r.getStartAt());
            Runnable cancel = closed.isEmpty() ? () -> r.cancel(CancelReason.AUTO_CANCELED, now)
                    : StoreClosureHistory.PAUSED.equals(closed.get()) ? () -> r.cancelByClosure(now)
                    : () -> r.cancel(CancelReason.STORE_REJECTED, now);
            // 늦은 방문으로 복원되면 그때 실제 할인액만큼 다시 잡는다(syncCountedDiscount)
            cancelAndReturnBudget(r, ReservationStatus.CONFIRMED, true, false, cancel);
            return true;
        });
    }

    /** 손님 예약 변경(D8 · D28, FR-RSV-07). 규칙과 잠금 순서는 {@link ReservationChangeService#change} */
    @Transactional
    public Reservation change(long customerId, long reservationId, Instant newStart, Integer newParty) {
        return changes.change(customerId, reservationId, newStart, newParty);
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
        events.publishEvent(new ReservationStatusChangedEvent(r.getId(), r.getStoreId(), r.getCustomerId(),
                from, r.getStatus(), r.getCancelReason(), byScheduler, null));
    }

    private Instant now() {
        return Instant.now(clock);
    }
}

package com.alleycrm.reservation;

import com.alleycrm.common.time.ServiceTime;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 예약(06-data RESERVATION). 테이블은 Flyway가 만들고, 여기서는 지금 쓰는 칸만 매핑한다. */
@Entity
@Table(name = "reservation")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Reservation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "reservation_no", nullable = false, length = 20)
    private String reservationNo;

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "start_at", nullable = false)
    private Instant startAt;

    @Column(name = "party_size", nullable = false)
    private Integer partySize;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "cancel_reason", length = 30)
    private String cancelReason;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "deposit_amount", nullable = false)
    private Integer depositAmount;

    @Column(name = "request_note", length = 200)
    private String requestNote;

    @Column(name = "course_root_id")
    private Long courseRootId;

    @Column(name = "course_proposal_id")
    private Long courseProposalId;

    @Column(name = "sender_store_id")
    private Long senderStoreId;

    @Column(name = "data_source", nullable = false, length = 10)
    private String dataSource;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "canceled_at")
    private Instant canceledAt;

    @Column(name = "visited_at")
    private Instant visitedAt;

    /**
     * 돌려준(돌려줄) 예약금. 손님 취소는 취소 때 정한 금액(D6), 가게 측 취소(사장님 확정 취소 · 휴업 취소 · 휴업 중 자동 취소)는
     * 실제로 돌려준 금액(돌려줄 돈이 없으면 0, D30 #491). 일반 미방문 · 이 변경 전의 가게 측 취소는 null
     */
    @Column(name = "refund_amount")
    private Integer refundAmount;

    /** 취소 상세({@link CancelDetail}). 휴업으로 인한 가게 측 취소만 closure, 그 밖은 null(D30 #491) */
    @Column(name = "cancel_detail", length = 20)
    private String cancelDetail;

    /** 방문 처리 때 사장님이 넣은 결제 금액(쿠폰 할인 전) */
    @Column(name = "visit_amount")
    private Integer visitAmount;

    /** 귀속 월 YYYY-MM(Asia/Seoul). 방문 처리 월, 늦은 방문 · 취소면 예약 시작 월. 신청 · 확정 중이면 null(SettlementMonth) */
    @Column(name = "settlement_month", length = 7)
    private String settlementMonth;

    /** 확정 → 방문(D11). 상태 확인은 부르는 쪽(ReservationStateService)이 한다 */
    void visit(int amount, Instant now) {
        this.status = ReservationStatus.VISITED;
        this.visitAmount = amount;
        this.visitedAt = now;
        this.settlementMonth = ServiceTime.month(now);
    }

    /** 늦은 방문 처리(D23): 자동 취소 → 방문. 취소 사유 · 시각은 지운다. 확인은 부르는 쪽이 한다 */
    void lateVisit(int amount, Instant now) {
        visit(amount, now);
        this.settlementMonth = ServiceTime.month(this.startAt); // 늦은 방문은 원래 예약 달(11-29)
        this.cancelReason = null;
        this.cancelDetail = null;
        this.canceledAt = null;
    }

    /** 옛 신청 → 확정(D28 전환). 상태 확인은 부르는 쪽(ReservationStateService)이 한다 */
    void confirm(Instant now) {
        this.status = ReservationStatus.CONFIRMED;
        this.confirmedAt = now;
    }

    /** → 취소. 사유는 CancelReason 값 */
    void cancel(String reason, Instant now) {
        this.status = ReservationStatus.CANCELED;
        this.cancelReason = reason;
        this.canceledAt = now;
        this.settlementMonth = ServiceTime.month(this.startAt); // 방문 없이 취소 = 예약 시작 달(12-01)
        this.pendingStartAt = null; // 변경 신청 중에 취소되면 바꿀 값은 버린다
        this.pendingPartySize = null;
    }

    /** 손님 취소(D6): 돌려줄 예약금을 같이 남긴다. 실제 환불은 DepositRefundListener가 이 금액으로 한다 */
    void cancelByCustomer(int refund, Instant now) {
        cancel(CancelReason.CUSTOMER_CANCELED, now);
        this.refundAmount = refund;
    }

    /** 가게 측 취소 때 사장님이 적은 사유(D28). 다른 취소면 null */
    @Column(name = "cancel_note", length = 200)
    private String cancelNote;

    /** 사장님 확정 취소(D28): 확정 → 취소(가게 측 취소). 환불 100% · 쿠폰 적용 취소는 이벤트를 받는 쪽이 한다 */
    void cancelByStore(String note, Instant now) {
        cancel(CancelReason.STORE_REJECTED, now);
        this.cancelNote = note;
    }

    /**
     * 휴업으로 인한 취소(D30 #491, 12-04 최종 계약 1-4): 확정 → 취소(가게 측 취소 store_rejected, 취소 상세 closure).
     * 휴업 확정 · 연장 · 시작 전 변경과 휴업 중 자동 취소가 쓴다. 사장님 사유는 없다. 전액 환불 · 쿠폰 적용 취소는 이벤트를 받는 쪽이 한다
     */
    void cancelByClosure(Instant now) {
        cancel(CancelReason.STORE_REJECTED, now);
        this.cancelDetail = CancelDetail.CLOSURE;
    }

    /**
     * 가게 측 취소로 실제 돌려준 예약금을 남긴다(D30 #491, {@link DepositRefundListener}). 같은 취소에서 두 번 불려도
     * 두 번째는 돌려준 금액이 0이라 합이 바뀌지 않는다
     */
    void recordStoreRefund(long refunded) {
        this.refundAmount = Math.toIntExact((refundAmount == null ? 0 : refundAmount) + refunded);
    }

    /**
     * 옛 변경 대기 값(D8). D28부터 변경은 바로 반영되어 새로 생기지 않는다. 남은 행은 시작 때 전환이 버린다
     * ({@link LegacyReservationTransition}).
     */
    @Column(name = "pending_start_at")
    private Instant pendingStartAt;

    @Column(name = "pending_party_size")
    private Integer pendingPartySize;

    /** 손님 변경 바로 반영(D28): 시각 · 인원 · 예약금을 바꾸고 확정을 유지한다. 확인 · 차액 정산은 부르는 쪽이 한다 */
    void applyChange(Instant newStart, int newParty, int newDeposit) {
        this.startAt = newStart;
        this.partySize = newParty;
        this.depositAmount = newDeposit;
    }

    /** 옛 변경 대기 버림(D28 전환): 원래 값으로 확정 유지 */
    void discardPendingChange() {
        this.pendingStartAt = null;
        this.pendingPartySize = null;
        this.status = ReservationStatus.CONFIRMED;
    }

    /** 바로 확정된 새 예약(D28). 값 검사는 신청 단계들이 끝낸 뒤 부른다. */
    public static Reservation booked(String reservationNo, Long storeId, Long customerId, Instant startAt,
            int partySize, Instant requestedAt, int depositAmount, String requestNote,
            Long courseRootId, Long courseProposalId, Long senderStoreId) {
        Reservation r = new Reservation();
        r.reservationNo = reservationNo;
        r.storeId = storeId;
        r.customerId = customerId;
        r.startAt = startAt;
        r.partySize = partySize;
        r.status = ReservationStatus.CONFIRMED;
        r.requestedAt = requestedAt;
        r.confirmedAt = requestedAt;
        r.depositAmount = depositAmount;
        r.requestNote = requestNote;
        r.courseRootId = courseRootId;
        r.courseProposalId = courseProposalId;
        r.senderStoreId = senderStoreId;
        r.dataSource = "real";
        return r;
    }
}

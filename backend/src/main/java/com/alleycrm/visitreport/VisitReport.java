package com.alleycrm.visitreport;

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

/**
 * 방문 신고(06-data VISIT_REPORT). 상태는 접수 → 사장님 확인 요청 → (인정) 조치 대기 → 끝, 불인정은 판정으로 끝난다(C24).
 * 손님 금액(claimed_amount)은 11-29 결정으로 받지 않고, 칸은 지난 기록을 위해 남는다.
 */
@Entity
@Table(name = "visit_report")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VisitReport {

    /** `visitReport.type` (CONTRACTS.md 「3」) */
    public static final String TYPE_AMOUNT = "amount";
    public static final String TYPE_NOT_PROCESSED = "not_processed";
    static final String TYPES = "amount|not_processed";

    /** `visitReport.status` */
    static final String STATUS_RECEIVED = "received";
    static final String STATUS_OWNER_CHECK_REQUESTED = "owner_check_requested";
    static final String STATUS_ACTION_PENDING = "action_pending";
    static final String STATUS_DONE = "done";
    static final String STATUSES = "received|owner_check_requested|action_pending|done";

    /** `visitReport.result` */
    static final String RESULT_VALID = "valid";
    static final String RESULT_INVALID = "invalid";
    static final String RESULTS = "valid|invalid";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "reservation_id", nullable = false)
    private Long reservationId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "type", nullable = false, length = 16)
    private String type;

    @Column(name = "status", nullable = false, length = 30)
    private String status;

    @Column(name = "owner_reply", length = 200)
    private String ownerReply;

    @Column(name = "owner_evidence", length = 1000)
    private String ownerEvidence;

    @Column(name = "owner_replied_at")
    private Instant ownerRepliedAt;

    @Column(name = "result", length = 10)
    private String result;

    /** 상인회가 인정한 방문 금액(원, 쿠폰 할인 전). 인정된 신고만 */
    @Column(name = "accepted_amount")
    private Integer acceptedAmount;

    /** 상인회 판단 근거(상인회만 본다, 12-01). 이 칸이 생기기 전 판정은 null */
    @Column(name = "association_reason", length = 1000)
    private String associationReason;

    /** 판정 시각 */
    @Column(name = "handled_at")
    private Instant handledAt;

    /** 인정된 신고가 끝난 시각(대리 처리 성공 · 같은 금액으로 바로 완료) */
    @Column(name = "action_completed_at")
    private Instant actionCompletedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    static VisitReport received(long reservationId, long customerId, String type, Instant now) {
        VisitReport r = new VisitReport();
        r.reservationId = reservationId;
        r.customerId = customerId;
        r.type = type;
        r.status = STATUS_RECEIVED;
        r.createdAt = now;
        return r;
    }

    void requestOwnerCheck() {
        status = STATUS_OWNER_CHECK_REQUESTED;
    }

    void reply(String reply, String evidence, Instant now) {
        ownerReply = reply;
        ownerEvidence = evidence;
        ownerRepliedAt = now;
    }

    /** 불인정은 끝. 인정은 고칠 게 없으면(nothingToFix) 바로 끝, 아니면 상인회 대리 처리를 기다린다 */
    void decide(String result, Integer acceptedAmount, String reason, boolean nothingToFix, Instant now) {
        this.result = result;
        this.acceptedAmount = acceptedAmount;
        this.associationReason = reason;
        this.handledAt = now;
        if (RESULT_INVALID.equals(result)) {
            status = STATUS_DONE;
        } else if (nothingToFix) {
            status = STATUS_DONE;
            actionCompletedAt = now;
        } else {
            status = STATUS_ACTION_PENDING;
        }
    }
}

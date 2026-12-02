package com.alleycrm.visitreport;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.time.Instant;

/** 신고 API 응답들. 상인회 · 사장님 응답에도 손님 이름 · 연락처는 넣지 않는다(FR-STL-08 #5). 수수료도 없다. */
final class VisitReportResponses {

    /**
     * 회원이 보는 내 신고(G-04 결과 표시). 사장님 답변 · 근거는 넣지 않는다.
     *
     * @param acceptedAmount 인정 금액. 인정된 신고만(판정 전 · 불인정은 null)
     * @param monthConfirmed 그 달 정산이 확정됐는지(확정되면 읽기 전용)
     */
    record Mine(String id, String reservationId, String type, String status, String result, Integer acceptedAmount,
                boolean monthConfirmed, Instant createdAt, Instant handledAt, Instant actionCompletedAt) {

        /** 막 만든 신고: 확정된 달이면 받지 않으므로 monthConfirmed는 false */
        static Mine created(VisitReport r) {
            return new Mine(String.valueOf(r.getId()), String.valueOf(r.getReservationId()), r.getType(), r.getStatus(),
                    r.getResult(), r.getAcceptedAmount(), false, r.getCreatedAt(), r.getHandledAt(),
                    r.getActionCompletedAt());
        }
    }

    /**
     * 상인회 · 사장님이 보는 신고 건: 가게 · 예약 번호 · 방문 일시 · 사장님이 넣은 금액 · 사장님 답변 · 근거 · 판정.
     *
     * @param startAt 예약(방문) 일시
     * @param month 정산에 들어가는 달(예약 시작 달, 운영 시간대) YYYY-MM
     * @param monthConfirmed 그 달 정산이 확정됐는지(확정되면 읽기 전용, ⑥)
     * @param visitAmount 사장님이 넣은 방문 금액. 방문 처리 안 된 예약(미처리 신고)이면 null
     * @param acceptedAmount 인정 금액. 인정된 신고만
     */
    record Detail(String id, String type, String status, String result, String storeId, String storeName,
                  String reservationId, String reservationNo, Instant startAt, String month, boolean monthConfirmed,
                  Integer visitAmount, Integer acceptedAmount, String ownerReply, String ownerEvidence,
                  Instant ownerRepliedAt, Instant createdAt, Instant handledAt, Instant actionCompletedAt) {
    }

    /**
     * 상인회가 보는 신고 건: {@link Detail}에 판단 근거를 더한다(12-01, 상인회만). 판정 전 · 칸이 생기기 전 판정은 null.
     * 사장님 · 회원 응답에는 이 칸 자체가 없다.
     */
    record AssociationDetail(@JsonUnwrapped Detail report, String associationReason) {
    }

    private VisitReportResponses() {
    }
}

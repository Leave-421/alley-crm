package com.alleycrm.reservation;

import java.time.Instant;

/**
 * 계약 CONTRACTS_API 「예약 응답 Reservation」. cancelNote는 사장님 확정 취소 사유(D28, 없으면 null). cancelDetail은 휴업으로 인한 취소면 closure(D30), refundAmount는 손님 취소 · 가게 측 취소의 환불액(일반 미방문 · 옛 가게 측 취소는 null).
 * pendingStartAt · pendingPartySize는 D28부터 늘 null이다(다음 정리 때 뺀다). 손님 이름 · 전화번호와 보낸 가게는 넣지 않는다(FR-CUS-05).
 */
public record ReservationResponse(
        String id,
        String reservationNo,
        String storeId,
        Instant startAt,
        int partySize,
        String status,
        String cancelReason,
        String cancelDetail,
        String cancelNote,
        Instant requestedAt,
        String requestNote,
        int depositAmount,
        AppliedCoupon coupon,
        String courseRootId,
        boolean fromRecommendation,
        Integer visitAmount,
        Instant visitedAt,
        Integer refundAmount,
        Instant pendingStartAt,
        Integer pendingPartySize) {

    /**
     * 적용된 쿠폰(CONTRACTS_API 3.5 · 예약 응답 {@code coupon}). 혜택 칸의 뜻은 3.2 CouponEvent와 같다.
     * 정률 할인은 신청 때 할인액을 정할 수 없어 {@code discountAmount}가 null이고, 실제 할인액은 방문 처리 때 정한다(E14).
     * {@code status}는 저장된 쿠폰 상태({@code applied} 예약에 적용됨 · {@code used} 사용 완료), {@code usedAt}은 사장님이
     * 사용 확인한 시각(사용 완료 전이면 null)이다(3.6 S-1).
     */
    public record AppliedCoupon(
            String couponId,
            String benefitType,
            Integer discountAmount,
            Integer discountPercent,
            Integer maxDiscountAmount,
            String serviceName,
            String status,
            Instant usedAt) {
    }

    public static ReservationResponse of(Reservation r, AppliedCoupon coupon) {
        return new ReservationResponse(
                String.valueOf(r.getId()),
                r.getReservationNo(),
                String.valueOf(r.getStoreId()),
                r.getStartAt(),
                r.getPartySize(),
                r.getStatus(),
                r.getCancelReason(),
                r.getCancelDetail(),
                r.getCancelNote(),
                r.getRequestedAt(),
                r.getRequestNote(),
                r.getDepositAmount(),
                coupon,
                r.getCourseRootId() == null ? null : String.valueOf(r.getCourseRootId()),
                r.getCourseProposalId() != null,
                r.getVisitAmount(),
                r.getVisitedAt(),
                r.getRefundAmount(),
                r.getPendingStartAt(),
                r.getPendingPartySize());
    }
}

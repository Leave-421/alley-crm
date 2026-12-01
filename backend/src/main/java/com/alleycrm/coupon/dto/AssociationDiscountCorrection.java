package com.alleycrm.coupon.dto;

/**
 * 금액 정정(E25 ②)으로 고친 상인회 쿠폰 할인 기록. D27이 수수료 · 기금 차액과 정정 이력에 쓴다.
 *
 * @param discountBefore 정정 전 할인 기록(원). 기록이 없었으면 null 그대로. 정정 이력의 이전 값은 이것을 쓴다
 *     (LockedAssociationCoupon.discountApplied()는 현재 값이라 ② 뒤에는 고친 값이다)
 * @param discountAfter 정정된 방문 금액으로 다시 계산한 할인액(원, 기존 할인 한도 적용)
 */
public record AssociationDiscountCorrection(long couponId, long associationEventId, Integer discountBefore,
        int discountAfter) {
}

package com.alleycrm.coupon.service;

import com.alleycrm.common.tx.TxToken;
import com.alleycrm.coupon.domain.Coupon;

/**
 * 금액 정정(E25 ①)으로 잠근 상인회 쿠폰. {@link CouponVisitService#lockAssociationCouponForCorrection}만 만든다(생성자는 이
 * 패키지 전용). 잠근 트랜잭션의 {@link TxToken}을 담아, 할인 기록 수정(②)이 같은 트랜잭션에서 얻은 잠금인지 확인한다.
 */
public final class LockedAssociationCoupon {

    private final Coupon coupon;
    private final TxToken tx;

    LockedAssociationCoupon(Coupon coupon, TxToken tx) {
        this.coupon = coupon;
        this.tx = tx;
    }

    public long couponId() {
        return coupon.getId();
    }

    /** 이 쿠폰의 상인회 행사. D가 이 ID로 행사를 잠근다(FundBudgetService.lockCouponEvent) */
    public long associationEventId() {
        return coupon.getAssociationEventId();
    }

    public long reservationId() {
        return coupon.getReservationId();
    }

    /** 잠글 때의 할인 기록. 방문 전이거나 기록이 없으면 null */
    public Integer discountApplied() {
        return coupon.getDiscountApplied();
    }

    public TxToken tx() {
        return tx;
    }

    Coupon coupon() {
        return coupon;
    }
}

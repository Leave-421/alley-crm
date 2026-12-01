package com.alleycrm.coupon.dto;

import com.alleycrm.coupon.domain.BenefitType;
import com.alleycrm.coupon.domain.CouponIssuer;
import com.alleycrm.coupon.domain.CouponStatus;
import com.alleycrm.coupon.domain.DownloadStatus;
import java.time.Instant;
import java.util.List;

/**
 * 회원 쿠폰 목록(E24 #403, CONTRACTS_API 「회원 쿠폰 목록」). {@code GET /api/v1/coupons/mine}.
 *
 * @param serverTime 이 응답의 기준 시각(서버 시계). {@code status} · 남은 기간은 이 시각으로 판단한다
 * @param items 본인 쿠폰(필터 적용 뒤)
 * @param stores 가게 쿠폰이 있는 가게마다 지금 그 가게 쿠폰을 받을 수 있는지(필터와 상관없음)
 */
public record MyCouponsResponse(Instant serverTime, List<Item> items, List<StoreDownload> stores) {

    /**
     * 쿠폰 한 장. 혜택 칸은 3.4 Coupon과 같은 뜻이다.
     *
     * @param status 화면 기준 상태: 저장값이 {@code downloaded}인데 기한이 지났으면 {@code expired}, 나머지는 저장값
     * @param usedAt 사장님 사용 확인 시각(저장값, {@code used}가 아니면 null)
     * @param discountApplied 방문 처리 때 실제로 깎은 금액(저장값, 없으면 null)
     */
    public record Item(
            String couponId,
            CouponIssuer issuerKind,
            String eventId,
            String associationCouponEventId,
            String storeId,
            StoreRef store,
            AssociationEventRef associationEvent,
            CouponStatus status,
            BenefitType benefitType,
            Integer discountAmount,
            Integer discountPercent,
            Integer maxDiscountAmount,
            String serviceName,
            String conditions,
            Instant downloadedAt,
            Instant expiresAt,
            Instant usedAt,
            Integer discountApplied,
            ReservationRef reservation) {
    }

    /** 가게 쿠폰의 대상 가게. 탈퇴한 가게도 준다. */
    public record StoreRef(String id, String name, String joinStatus) {
    }

    /** 상인회 쿠폰의 행사. 쓸 수 있는 가게 목록은 3.9 행사 카드에 있다. */
    public record AssociationEventRef(String id, String title, Instant validStartAt, Instant validEndAt) {
    }

    /** 쿠폰이 이어진 예약(저장값). {@code requestedAt}이 처음 적용 시각이다. */
    public record ReservationRef(String id, String reservationNo, String storeId, Instant startAt, String status,
            Instant requestedAt, Instant canceledAt, Instant visitedAt) {
    }

    /** 3.4 쿠폰 상세의 {@code downloadStatus} · {@code nextDownloadableAt}과 같은 계산. */
    public record StoreDownload(String storeId, DownloadStatus downloadStatus, Instant nextDownloadableAt) {
    }
}

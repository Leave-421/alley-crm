package com.alleycrm.coupon.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;

/**
 * 회원이 받은 쿠폰(표 coupon, D #134). 다운로드할 때 출처(추천 기준 가게 · 노출)를 함께 저장하고,
 * 나중에 다른 가게에서 같은 가게를 추천받아도 바꾸지 않는다(FR-CPN-10).
 *
 * <p>시각 칸은 UTC 값이다. 적용 · 사용 · 만료(E13 · E14)는 상태 칸을 바꾼다. 지금 쓰는 칸만 매핑한다.
 */
@Entity
@Table(name = "coupon")
public class Coupon {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "customer_id", nullable = false, updatable = false)
    private Long customerId;

    /** 발급 주체(D24). 가게 쿠폰은 store, 상인회 쿠폰(E20)은 association. */
    @Column(name = "issuer_kind", nullable = false, updatable = false)
    private CouponIssuer issuerKind;

    @Column(name = "coupon_policy_id", updatable = false)
    private Long couponPolicyId;

    /** 상인회 쿠폰(E19)만: 받은 상인회 행사. 가게 쿠폰은 null. */
    @Column(name = "association_event_id", updatable = false)
    private Long associationEventId;

    /** 가게 쿠폰만. 상인회 쿠폰은 null(쓸 수 있는 가게는 행사가 정한다, CONTRACTS_API 3.8). */
    @Column(name = "target_store_id", updatable = false)
    private Long targetStoreId;

    /**
     * 추천 출처(기준 가게 · 노출). E23(#361)부터 새 쿠폰은 채우지 않고 비운다. 그 전에 받은 쿠폰의 값은 지우지 않고 그대로 둔다
     * (칸 · 외래 키 유지, 06-data COUPON). 읽는 코드는 없다.
     */
    @Column(name = "source_base_store_id", updatable = false)
    private Long sourceBaseStoreId;

    @Column(name = "source_exposure_id", updatable = false)
    private Long sourceExposureId;

    @Column(name = "downloaded_at", nullable = false, updatable = false)
    private Instant downloadedAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "status", nullable = false)
    private CouponStatus status;

    @Column(name = "reservation_id")
    private Long reservationId;

    /** 방문 처리 때 정한 실제 할인액(원). 서비스 제공 쿠폰은 0. */
    @Column(name = "discount_applied")
    private Integer discountApplied;

    @Column(name = "used_at")
    private Instant usedAt;

    protected Coupon() {
    }

    /** 신청 시각에 이 쿠폰을 예약에 쓸 수 있는지: '다운로드됨'이고 기한 전(FR-CPN-05, 판단은 신청 시각). */
    public boolean isUsableAt(Instant requestedAt) {
        return status == CouponStatus.DOWNLOADED && requestedAt.isBefore(expiresAt);
    }

    /** 예약에 적용(FR-CPN-06). 쓸 수 있는지는 부르는 쪽이 행을 잠근 뒤 {@link #isUsableAt}으로 확인한다. */
    public void applyTo(long reservationId) {
        if (status != CouponStatus.DOWNLOADED) {
            throw new IllegalStateException("다운로드됨 상태가 아닌 쿠폰은 적용할 수 없다: " + status);
        }
        this.status = CouponStatus.APPLIED;
        this.reservationId = reservationId;
    }

    /**
     * 취소된 예약의 쿠폰을 같은 쿠폰 그대로 다시 쓸 수 있게 되돌린다(E32, 12-04 최종 결정): 활성 연결을 풀고 '다운로드됨'.
     * 발급 · 기한 · 30일 제한은 바꾸지 않는다. 이 예약에 '예약에 적용됨' 또는 '적용 취소'로 이어진 쿠폰만 되돌린다.
     * 기한 · 적용 이력 · 기금 보정 순서는 부르는 쪽(CouponApplicationService)이 행을 잠근 뒤 확인한다.
     */
    public void releaseForReuse(long reservationId) {
        if (this.reservationId == null || this.reservationId != reservationId) {
            throw new IllegalStateException("이 예약에 이어진 쿠폰이 아니다: coupon " + id + ", reservation " + reservationId);
        }
        if (status != CouponStatus.APPLIED && status != CouponStatus.APPLY_CANCELED) {
            throw new IllegalStateException("예약에 적용됐거나 적용 취소된 쿠폰만 되돌린다: " + status);
        }
        this.status = CouponStatus.DOWNLOADED;
        this.reservationId = null;
    }

    /**
     * 취소된 예약에서 되돌리지 않는 쿠폰을 기존 정책대로 둔다(E32, 계약 8-2 ⑥): '예약에 적용됨'이면 '적용 취소'로 바꾸고 연결은 유지한다.
     * 이미 '적용 취소'면 그대로다. 늦은 방문 복원({@code restoreForLateVisit})이 이 연결을 쓴다.
     */
    public void keepCanceledApplication(long reservationId) {
        if (this.reservationId == null || this.reservationId != reservationId) {
            throw new IllegalStateException("이 예약에 이어진 쿠폰이 아니다: coupon " + id + ", reservation " + reservationId);
        }
        if (status == CouponStatus.APPLIED) {
            this.status = CouponStatus.APPLY_CANCELED;
        } else if (status != CouponStatus.APPLY_CANCELED) {
            throw new IllegalStateException("예약에 적용됐거나 적용 취소된 쿠폰만 다룬다: " + status);
        }
    }

    /**
     * 다운로드(FR-CPN-03 · 05 · 10). 만료 시각 = 다운로드 시각 + 행사의 쿠폰 기간 × 24시간.
     * 추천 출처(기준 가게 · 노출)는 남기지 않는다(E23 #361).
     */
    public static Coupon download(long customerId, CouponPolicy event, Instant now) {
        Coupon coupon = new Coupon();
        coupon.customerId = customerId;
        coupon.issuerKind = CouponIssuer.STORE;
        coupon.couponPolicyId = event.getId();
        coupon.targetStoreId = event.getStoreId();
        coupon.downloadedAt = now;
        coupon.expiresAt = now.plus(Duration.ofHours(24L * event.getValidDays()));
        coupon.status = CouponStatus.DOWNLOADED;
        return coupon;
    }

    /**
     * 상인회 쿠폰 받기(FR-CPN-13, CONTRACTS_API 3.9). 가게 · 가게 행사 칸은 비우고, 만료 시각은 행사의 쓸 수 있는 기간 끝이다.
     * 발급 수는 부르는 쪽이 먼저 조건부 UPDATE로 올린다.
     */
    public static Coupon claimAssociation(long customerId, AssociationCouponEvent event, Instant now) {
        Coupon coupon = new Coupon();
        coupon.customerId = customerId;
        coupon.issuerKind = CouponIssuer.ASSOCIATION;
        coupon.associationEventId = event.getId();
        coupon.downloadedAt = now;
        coupon.expiresAt = event.getValidEndAt();
        coupon.status = CouponStatus.DOWNLOADED;
        return coupon;
    }

    public Long getAssociationEventId() {
        return associationEventId;
    }

    public Long getId() {
        return id;
    }

    public Long getCustomerId() {
        return customerId;
    }

    public CouponIssuer getIssuerKind() {
        return issuerKind;
    }

    public Long getCouponPolicyId() {
        return couponPolicyId;
    }

    public Long getTargetStoreId() {
        return targetStoreId;
    }

    public Instant getDownloadedAt() {
        return downloadedAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public CouponStatus getStatus() {
        return status;
    }

    /** 방문 처리 때 실제 할인액을 남긴다. 상태는 '예약에 적용됨' 그대로다(FR-CPN-08). */
    public void recordDiscount(int discount) {
        if (status != CouponStatus.APPLIED) {
            throw new IllegalStateException("예약에 적용된 쿠폰만 할인액을 남긴다: " + status);
        }
        this.discountApplied = discount;
    }

    /**
     * 금액 정정(FR-STL-09 · FR-CPN-14, E25)으로 다시 계산한 할인액을 남긴다. '예약에 적용됨' · '사용 완료' 쿠폰만 고치고,
     * 상태 · 사용 시각은 그대로 둔다. 쿠폰 · 행사 잠금 확인은 부르는 쪽(CouponVisitService)이 한다.
     */
    public void correctDiscount(int discount) {
        if (status != CouponStatus.APPLIED && status != CouponStatus.USED) {
            throw new IllegalStateException("예약에 적용됐거나 사용 완료된 쿠폰만 할인액을 정정한다: " + status);
        }
        if (discount < 0) {
            throw new IllegalArgumentException("할인액은 0 이상이다: " + discount);
        }
        this.discountApplied = discount;
    }

    /** 사장님 사용 확인(FR-CPN-08 #1). 방문 처리됐는지는 부르는 쪽이 확인한다. */
    /** 기한이 지난 '다운로드됨' 쿠폰을 '기간 만료'로(FR-CPN-05 #2). 다른 상태는 바꾸지 않는다. */
    public void expire() {
        if (status != CouponStatus.DOWNLOADED) {
            throw new IllegalStateException("다운로드됨 쿠폰만 만료한다: " + status);
        }
        this.status = CouponStatus.EXPIRED;
    }

    public void markUsed(Instant now) {
        if (status != CouponStatus.APPLIED) {
            throw new IllegalStateException("예약에 적용된 쿠폰만 사용 확인한다: " + status);
        }
        this.status = CouponStatus.USED;
        this.usedAt = now;
    }

    public Long getReservationId() {
        return reservationId;
    }

    public Integer getDiscountApplied() {
        return discountApplied;
    }

    public Instant getUsedAt() {
        return usedAt;
    }
}

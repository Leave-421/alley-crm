package com.alleycrm.coupon.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 쿠폰 적용 이력 한 건(E32, 표 coupon_application): 쿠폰 하나가 예약 하나에 적용된 사실. 지우거나 다른 예약으로 덮어쓰지 않는다.
 * 지금 활성 연결은 {@link Coupon#getReservationId()} 하나이고, 이 행은 그 연결을 풀어도 남는다(released_at · release_reason).
 *
 * <p>시각 칸은 UTC 값이다. 적용 시각은 그 예약의 신청 시각(requested_at)이다: 쿠폰 적용은 예약 신청 단계 90에서 예약 저장과
 * 같은 트랜잭션으로만 일어난다(CONTRACTS_API 3.4 「처음 적용」).
 */
@Entity
@Table(name = "coupon_application")
public class CouponApplication {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "coupon_id", nullable = false, updatable = false)
    private Long couponId;

    @Column(name = "reservation_id", nullable = false, updatable = false)
    private Long reservationId;

    @Column(name = "applied_at", nullable = false, updatable = false)
    private Instant appliedAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "release_reason")
    private CouponReleaseReason releaseReason;

    protected CouponApplication() {
    }

    public static CouponApplication of(long couponId, long reservationId, Instant appliedAt) {
        CouponApplication a = new CouponApplication();
        a.couponId = couponId;
        a.reservationId = reservationId;
        a.appliedAt = appliedAt;
        return a;
    }

    /** 활성 연결을 푼 사실을 남긴다. 이미 푼 행은 다시 풀지 않는다(부르는 쪽이 쿠폰 행을 잠근 뒤 부른다). */
    public void release(Instant at, CouponReleaseReason reason) {
        if (releasedAt != null) {
            throw new IllegalStateException("이미 연결을 푼 적용 이력이다: coupon " + couponId + ", reservation " + reservationId);
        }
        this.releasedAt = at;
        this.releaseReason = reason;
    }

    public boolean isReleased() {
        return releasedAt != null;
    }

    public Long getId() {
        return id;
    }

    public Long getCouponId() {
        return couponId;
    }

    public Long getReservationId() {
        return reservationId;
    }

    public Instant getAppliedAt() {
        return appliedAt;
    }

    public Instant getReleasedAt() {
        return releasedAt;
    }

    public CouponReleaseReason getReleaseReason() {
        return releaseReason;
    }
}

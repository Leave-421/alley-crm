package com.alleycrm.coupon.repository;

import com.alleycrm.coupon.domain.CouponApplication;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

/**
 * 쿠폰 적용 이력(E32). 쓰기는 {@code CouponApplicationService}만 하고, 쿠폰 행을 잠근 같은 트랜잭션 안에서만 한다
 * (잠금 순서 예약 → 쿠폰 → 이력, 기획 계약 9장 「E32 이력」).
 *
 * <p>쓰기 전 확인은 잠금 읽기(최신 커밋 값)로 한다. 일반 조회는 트랜잭션 앞쪽 조회 시점의 값을 보여 줘서, 그 사이 다른 트랜잭션이
 * 커밋한 연결 해제를 못 보고 활성 이력이 남은 것으로 잘못 판단할 수 있다.
 */
public interface CouponApplicationRepository extends JpaRepository<CouponApplication, Long> {

    /** 쿠폰 · 예약 한 쌍의 이력(유일 키 uk_coupon_application_coupon_reservation)을 잠가 읽는다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<CouponApplication> findWithLockByCouponIdAndReservationId(Long couponId, Long reservationId);

    /** 그 쿠폰의 아직 연결을 풀지 않은 이력을 잠가 읽는다. 정상이면 0건 또는 1건이다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<CouponApplication> findWithLockByCouponIdAndReleasedAtIsNull(Long couponId);

    /** 쿠폰의 이력 전부, 적용 순서대로. 잠그지 않는다. */
    List<CouponApplication> findByCouponIdOrderByIdAsc(Long couponId);
}

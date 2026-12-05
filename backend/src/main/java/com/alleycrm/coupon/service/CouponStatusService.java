package com.alleycrm.coupon.service;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.coupon.CouponStatusChangedEvent;
import com.alleycrm.coupon.domain.Coupon;
import com.alleycrm.coupon.domain.CouponStatus;
import com.alleycrm.coupon.dto.CouponUseResponse;
import com.alleycrm.coupon.repository.CouponRepository;
import com.alleycrm.coupon.repository.ReservationStatusReader;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 쿠폰 상태 변경(E14, CONTRACTS_API 3.6): 사장님 사용 확인, 가게 운영 중단 · 탈퇴 때 적용 취소, 늦은 방문 처리 때 되돌리기.
 */
@Service
public class CouponStatusService {

    private static final String VISITED = "visited";

    private final CouponRepository coupons;
    private final ReservationStatusReader reservations;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public CouponStatusService(CouponRepository coupons, ReservationStatusReader reservations,
            ApplicationEventPublisher events, Clock clock) {
        this.coupons = coupons;
        this.reservations = reservations;
        this.events = events;
        this.clock = clock;
    }

    /**
     * 사장님 쿠폰 사용 확인(FR-CPN-08). 그 가게 예약이 아니면 404, 방문 처리 전 · 적용된 쿠폰 없음 · 이미 사용 확인이면 409.
     * 쿠폰 행을 잠가 두 번 눌러도 한 번만 바뀐다.
     */
    @Transactional
    public CouponUseResponse confirmUse(long storeId, long reservationId) {
        String status = reservations.findStatusOfStoreReservation(reservationId, storeId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!VISITED.equals(status)) {
            throw new ApiException(ErrorCode.CONFLICT, "방문 처리된 예약만 쿠폰 사용을 확인할 수 있습니다.");
        }
        Coupon coupon = coupons.findWithLockByReservationIdAndStatusIn(reservationId, List.of(CouponStatus.APPLIED))
                .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "사용 확인할 쿠폰이 없습니다."));
        coupon.markUsed(now());
        Coupon saved = coupons.saveAndFlush(coupon);
        // 회원에게 사용 완료 알림(C14, 3.6 「쿠폰 상태 알림」)
        events.publishEvent(new CouponStatusChangedEvent(saved.getId(), saved.getCustomerId(), CouponStatus.USED.code()));
        return CouponUseResponse.from(saved);
    }

    /**
     * 대상 가게가 운영 중단(closed) · 최종 탈퇴하면 그 가게 쿠폰 중 앞으로 쓸 수 없는 미사용 쿠폰, 곧 예약에 이어지지 않은
     * '다운로드됨'이고 아직 기한 안인 것만 '적용 취소'로(FR-CPN-07 #4, 05-policy 「가게 상태와 쿠폰」, E28 #492).
     * '예약에 적용됨'(방문 전 확정 · 방문 처리 뒤 사용 확인 전)과 '사용 완료'는 그대로 둔다. 방문 할인 · 수수료 · 정정이 그 할인을
     * 계속 읽고(F11), 방문 전 예약이 나중에 취소되면 기존 취소 규칙을 따른다. 휴업은 부르지 않는다.
     * 여기서 적용 취소된 쿠폰(적용 취소 · 예약 연결 없음)만 30일 발급 제한에서 빠진다({@code CouponLimitRepository}).
     * 영업 상태 · 탈퇴를 바꾸는 곳(C)이 같은 트랜잭션에서 부른다. 바꾼 수를 돌려준다.
     */
    @Transactional
    public int cancelUnusedForStore(long storeId) {
        return coupons.cancelUnreservedForStore(storeId, CouponStatus.DOWNLOADED, CouponStatus.APPLY_CANCELED, now());
    }

    /** 자동 취소된 예약을 늦게 방문 처리하면(11-25 (5)) 적용 취소된 쿠폰을 '예약에 적용됨'으로 되돌린다. 사용 확인은 따로다. */
    @Transactional
    public void restoreForLateVisit(long reservationId) {
        coupons.changeStatusOfReservation(reservationId, CouponStatus.APPLY_CANCELED, CouponStatus.APPLIED);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}

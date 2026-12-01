package com.alleycrm.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.coupon.domain.CouponStatus;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 회원 쿠폰 목록의 화면 기준 상태(E24 #403). 만료 작업(expiresAt ≤ 지금)과 같은 경계를 고정 시각으로 확인한다. */
class MyCouponServiceTest {

    private static final Instant EXPIRES = Instant.parse("2026-12-07T03:00:00Z");

    @Test
    void 다운로드됨은_기한_직전까지_다운로드됨_정각부터_만료() {
        assertThat(MyCouponService.shownStatus(CouponStatus.DOWNLOADED, EXPIRES, EXPIRES.minusNanos(1000)))
                .isEqualTo(CouponStatus.DOWNLOADED);
        assertThat(MyCouponService.shownStatus(CouponStatus.DOWNLOADED, EXPIRES, EXPIRES)).isEqualTo(CouponStatus.EXPIRED);
        assertThat(MyCouponService.shownStatus(CouponStatus.DOWNLOADED, EXPIRES, EXPIRES.plusSeconds(1)))
                .isEqualTo(CouponStatus.EXPIRED);
    }

    @Test
    void 다운로드됨이_아니면_기한과_상관없이_저장값() {
        for (CouponStatus stored : new CouponStatus[] {CouponStatus.APPLIED, CouponStatus.USED, CouponStatus.EXPIRED,
                CouponStatus.APPLY_CANCELED}) {
            assertThat(MyCouponService.shownStatus(stored, EXPIRES, EXPIRES.plusSeconds(86400))).isEqualTo(stored);
            assertThat(MyCouponService.shownStatus(stored, EXPIRES, EXPIRES.minusSeconds(86400))).isEqualTo(stored);
        }
    }
}

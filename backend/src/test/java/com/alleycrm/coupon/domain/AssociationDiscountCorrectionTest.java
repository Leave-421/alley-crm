package com.alleycrm.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 금액 정정의 상인회 쿠폰 할인 다시 계산 · 기록(E25, FR-STL-09 #11 · #12, FR-CPN-14). DB 없이 확인한다. */
class AssociationDiscountCorrectionTest {

    private static final Instant NOW = Instant.parse("2026-12-01T09:00:00Z");

    /** 정률 10% · 한 장 최대 5,000원 상인회 행사 */
    private static final AssociationCouponEvent TEN_PERCENT_MAX_5000 = AssociationCouponEvent.confirm(1L,
            new AssociationCouponTerms("상인회 10%", BenefitType.PERCENT_DISCOUNT, null, 10, 5000, 100,
                    EligibleStoreScope.ALL, Set.of(), NOW, NOW.plusSeconds(86_400), NOW, NOW.plusSeconds(7 * 86_400)), NOW);

    @Test
    void 정정_금액_20000원은_할인_2000원_FR_STL_09_11() {
        assertThat(VisitDiscount.of(TEN_PERCENT_MAX_5000, 20_000).discountAmount()).isEqualTo(2_000);
    }

    @Test
    void 정정_금액_60000원은_최대_할인액_5000원까지_FR_STL_09_12() {
        assertThat(VisitDiscount.of(TEN_PERCENT_MAX_5000, 60_000).discountAmount()).isEqualTo(5_000);
        assertThat(VisitDiscount.of(TEN_PERCENT_MAX_5000, 50_000).discountAmount()).isEqualTo(5_000);
    }

    @Test
    void 예약에_적용된_쿠폰의_할인_기록을_고친다() {
        Coupon coupon = Coupon.claimAssociation(9L, TEN_PERCENT_MAX_5000, NOW);
        coupon.applyTo(1L);
        coupon.recordDiscount(3_000);

        coupon.correctDiscount(2_000);

        assertThat(coupon.getDiscountApplied()).isEqualTo(2_000);
        assertThat(coupon.getStatus()).isEqualTo(CouponStatus.APPLIED);
    }

    @Test
    void 사용_완료_쿠폰도_고치고_상태와_사용_시각은_그대로() {
        Coupon coupon = Coupon.claimAssociation(9L, TEN_PERCENT_MAX_5000, NOW);
        coupon.applyTo(1L);
        coupon.recordDiscount(3_000);
        coupon.markUsed(NOW);

        coupon.correctDiscount(5_000);

        assertThat(coupon.getDiscountApplied()).isEqualTo(5_000);
        assertThat(coupon.getStatus()).isEqualTo(CouponStatus.USED);
        assertThat(coupon.getUsedAt()).isEqualTo(NOW);
    }

    @Test
    void 적용되지_않은_쿠폰이나_음수_할인은_거절한다() {
        Coupon downloaded = Coupon.claimAssociation(9L, TEN_PERCENT_MAX_5000, NOW);
        assertThatThrownBy(() -> downloaded.correctDiscount(1_000)).isInstanceOf(IllegalStateException.class);

        Coupon expired = Coupon.claimAssociation(9L, TEN_PERCENT_MAX_5000, NOW);
        expired.expire();
        assertThatThrownBy(() -> expired.correctDiscount(1_000)).isInstanceOf(IllegalStateException.class);

        Coupon applied = Coupon.claimAssociation(9L, TEN_PERCENT_MAX_5000, NOW);
        applied.applyTo(1L);
        assertThatThrownBy(() -> applied.correctDiscount(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(applied.getDiscountApplied()).isNull();
    }
}

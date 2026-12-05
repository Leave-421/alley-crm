package com.alleycrm.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 취소 사유별 쿠폰 되돌리기 후보(E28 #492, 12-04 최종 계약 6장). E32 해제 코드와 상관없이 판단만 고정한다(아직 어떤 취소 경로도 부르지 않음).
 */
class CouponCancelRestoreRuleTest {

    @Test
    void 손님_취소는_후보() {
        assertThat(CouponCancelRestoreRule.isRestoreCandidate("canceled", "customer_canceled")).isTrue();
    }

    @Test
    void 가게_측_취소는_사장님_확정_취소_휴업_취소_휴업_중_자동_취소_모두_후보() {
        // 사장님 확정 취소 · 휴업 취소(D30 cancelDetail = closure) · 휴업 · 운영 중단 중 자동 취소는 모두 store_rejected로 남는다
        assertThat(CouponCancelRestoreRule.isRestoreCandidate("canceled", "store_rejected")).isTrue();
    }

    @Test
    void 일반_미방문_자동_취소는_늦은_방문_처리를_위해_후보가_아니다() {
        assertThat(CouponCancelRestoreRule.isRestoreCandidate("canceled", "auto_canceled")).isFalse();
    }

    @Test
    void 취소가_아닌_예약이나_알_수_없는_사유는_후보가_아니다() {
        assertThat(CouponCancelRestoreRule.isRestoreCandidate("visited", null)).isFalse();
        assertThat(CouponCancelRestoreRule.isRestoreCandidate("confirmed", null)).isFalse();
        assertThat(CouponCancelRestoreRule.isRestoreCandidate("visited", "customer_canceled")).isFalse();
        assertThat(CouponCancelRestoreRule.isRestoreCandidate("canceled", null)).isFalse();
        assertThat(CouponCancelRestoreRule.isRestoreCandidate("canceled", "unknown")).isFalse();
        assertThat(CouponCancelRestoreRule.isRestoreCandidate(null, "customer_canceled")).isFalse();
    }
}

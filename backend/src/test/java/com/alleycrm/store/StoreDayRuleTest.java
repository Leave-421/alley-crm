package com.alleycrm.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** C26 #490 · D30 #491 날짜 접수 공통 판단(12-04 최종 계약 1-2 · 1-3 · 4장 · 12장 「날짜 경계」). */
class StoreDayRuleTest {

    /** 계약 예시의 오늘 = 2026-12-04(KST), 예약 가능 기간 7일(12/04 ~ 12/10) */
    static final LocalDate TODAY = LocalDate.of(2026, 12, 4);

    static StoreDayRule.Facts open(int windowDays) {
        return new StoreDayRule.Facts("approved", "open", true, windowDays, null, null);
    }

    static StoreDayRule.Facts closure(String businessStatus, LocalDate start, LocalDate end) {
        return new StoreDayRule.Facts("approved", businessStatus, true, 7, start, end);
    }

    static LocalDate day(int dayOfMonth) {
        return LocalDate.of(2026, 12, dayOfMonth);
    }

    @Test
    void 예약_가능_기간은_오늘_포함_N일이고_N_1은_오늘만_N_7은_오늘부터_6일_뒤까지() {
        assertThat(StoreDayRule.acceptsNewOn(open(1), TODAY, TODAY)).isTrue();
        assertThat(StoreDayRule.acceptsNewOn(open(1), TODAY, TODAY.plusDays(1))).isFalse();
        assertThat(StoreDayRule.acceptsNewOn(open(7), TODAY, TODAY.plusDays(6))).isTrue();
        assertThat(StoreDayRule.acceptsNewOn(open(7), TODAY, TODAY.plusDays(7))).isFalse(); // +7 거절
        assertThat(StoreDayRule.acceptsNewOn(open(7), TODAY, TODAY.minusDays(1))).isFalse();
    }

    @Test
    void 휴업은_시작일과_종료_예정일을_모두_포함하고_전날과_다음_날은_받는다() {
        StoreDayRule.Facts scheduled = closure("open", day(7), day(9));
        assertThat(StoreDayRule.acceptsNewOn(scheduled, TODAY, day(6))).isTrue();
        assertThat(StoreDayRule.acceptsNewOn(scheduled, TODAY, day(7))).isFalse();
        assertThat(StoreDayRule.acceptsNewOn(scheduled, TODAY, day(9))).isFalse();
        assertThat(StoreDayRule.acceptsNewOn(scheduled, TODAY, day(10))).isTrue();
    }

    @Test
    void 유한_휴업_중에는_종료_예정일_다음_날부터_받고_무기한은_막는다() {
        StoreDayRule.Facts active = closure("open", day(2), day(5));
        assertThat(StoreDayRule.acceptsNewOn(active, TODAY, day(5))).isFalse();
        assertThat(StoreDayRule.acceptsNewOn(active, TODAY, day(6))).isTrue();
        assertThat(StoreDayRule.reservable(active, TODAY)).isTrue();

        StoreDayRule.Facts indefinite = closure("open", day(2), null);
        assertThat(StoreDayRule.acceptsNewOn(indefinite, TODAY, day(10))).isFalse();
        assertThat(StoreDayRule.reservable(indefinite, TODAY)).isFalse();
    }

    @Test
    void 종료_예정일이_지나도_직접_재개하지_않으면_자정부터_모든_날을_막는다() {
        StoreDayRule.Facts lastDay = closure("open", day(1), day(3));
        assertThat(StoreDayRule.acceptsNewOn(lastDay, day(3), day(4))).isTrue(); // 12/03 23:59까지는 12/04 접수 가능
        assertThat(StoreDayRule.acceptsNewOn(lastDay, day(4), day(4))).isFalse(); // 12/04 00:00 overdue
        assertThat(StoreDayRule.reservable(lastDay, day(4))).isFalse();
    }

    @Test
    void 운영_중단_예약_받기_꺼짐_탈퇴_신청_중_승인_전은_받지_않는다() {
        assertThat(StoreDayRule.reservable(closure("closed", null, null), TODAY)).isFalse();
        assertThat(StoreDayRule.reservable(new StoreDayRule.Facts("approved", "open", false, 7, null, null), TODAY)).isFalse();
        assertThat(StoreDayRule.reservable(new StoreDayRule.Facts("withdraw_requested", "open", true, 7, null, null), TODAY)).isFalse();
        assertThat(StoreDayRule.reservable(new StoreDayRule.Facts("requested", "open", true, 7, null, null), TODAY)).isFalse();
        // 일정 없이 휴업인 기존 행은 무기한으로 본다
        assertThat(StoreDayRule.reservable(closure("paused", null, null), TODAY)).isFalse();
    }

    @Test
    void 계약_1_2_예시_일곱_가게의_reservable() {
        assertThat(StoreDayRule.reservable(open(7), TODAY)).isTrue(); // 1 골목 카페
        assertThat(StoreDayRule.reservable(closure("open", day(10), day(14)), TODAY)).isTrue(); // 2 휴업 예정
        assertThat(StoreDayRule.reservable(closure("open", day(2), day(5)), TODAY)).isTrue(); // 3 유한 휴업 중
        assertThat(StoreDayRule.reservable(closure("open", day(2), null), TODAY)).isFalse(); // 4 무기한
        assertThat(StoreDayRule.reservable(closure("open", LocalDate.of(2026, 11, 28), day(3)), TODAY)).isFalse(); // 5 재개 지연(11/28 ~ 12/03)
        assertThat(StoreDayRule.reservable(closure("closed", null, null), TODAY)).isFalse(); // 6 운영 중단
        assertThat(StoreDayRule.reservable(new StoreDayRule.Facts("approved", "open", false, 7, null, null), TODAY)).isFalse(); // 7
    }

    @Test
    void 예정_휴업이_기간_전체를_덮으면_영업_중이어도_reservable은_false() {
        assertThat(StoreDayRule.reservable(closure("open", TODAY.plusDays(1), null), TODAY)).isTrue(); // 오늘은 받는다
        StoreDayRule.Facts oneDay = new StoreDayRule.Facts("approved", "open", true, 1, TODAY, TODAY);
        assertThat(StoreDayRule.reservable(oneDay, TODAY)).isFalse();
    }
}

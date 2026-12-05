package com.alleycrm.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** C26 실제 영업 상태 · 날짜별 휴업 판정 규칙(12-04 최종 계약 4장, FR-STO-02 #5 ~ #9). DB 없이 날짜 경계만 본다. */
class StoreClosureStateTest {

    static final LocalDate D10 = LocalDate.of(2026, 12, 10);
    static final LocalDate D14 = LocalDate.of(2026, 12, 14);

    static StoreClosureState open() {
        return new StoreClosureState("open", null, null);
    }

    static StoreClosureState scheduled(LocalDate start, LocalDate end) {
        return new StoreClosureState("open", start, end);
    }

    @Test
    void 정상_영업은_open이고_어느_날도_막지_않는다() {
        assertThat(open().status(D10)).isEqualTo("open");
        assertThat(open().closedOn(D10, D10)).isFalse();
    }

    @Test
    void 미래_휴업은_시작_전날까지_open_시작일_KST_0시부터_paused() {
        StoreClosureState s = scheduled(D10, D14);
        assertThat(s.status(D10.minusDays(1))).isEqualTo("open");
        assertThat(s.status(D10)).isEqualTo("paused");
        // 휴업 예정 가게: 시작 전 날짜는 접수, 시작일부터 막힘
        assertThat(s.closedOn(D10.minusDays(1), D10.minusDays(5))).isFalse();
        assertThat(s.closedOn(D10, D10.minusDays(5))).isTrue();
    }

    @Test
    void 유한_휴업은_양_끝_포함이고_종료_예정일_다음_날부터_접수() {
        StoreClosureState s = scheduled(D10, D14);
        LocalDate today = LocalDate.of(2026, 12, 12);
        assertThat(s.closedOn(D10, today)).isTrue();
        assertThat(s.closedOn(D14, today)).isTrue();
        assertThat(s.closedOn(D14.plusDays(1), today)).isFalse();
        // 종료 예정일 당일까지는 아직 휴업 중, 다음 날 접수 가능
        assertThat(s.closedOn(D14.plusDays(1), D14)).isFalse();
        assertThat(s.status(D14)).isEqualTo("paused");
    }

    @Test
    void 종료_예정일이_지났는데_재개하지_않으면_overdue로_모든_날을_막고_paused_유지() {
        StoreClosureState s = scheduled(D10, D14);
        LocalDate overdue = D14.plusDays(1);
        assertThat(s.status(overdue)).isEqualTo("paused"); // 자동 재개 없음
        assertThat(s.closedOn(overdue, overdue)).isTrue();
        assertThat(s.closedOn(overdue.plusDays(30), overdue)).isTrue();
    }

    @Test
    void 무기한_휴업은_시작일부터_모든_날을_막는다() {
        StoreClosureState s = scheduled(D10, null);
        assertThat(s.closedOn(D10.minusDays(1), D10.minusDays(3))).isFalse();
        assertThat(s.closedOn(D10.plusDays(100), D10.minusDays(3))).isTrue();
        assertThat(s.status(D10.plusDays(100))).isEqualTo("paused");
    }

    @Test
    void 운영_중단은_일정과_상관없이_closed이고_모든_날을_막는다() {
        StoreClosureState closed = new StoreClosureState("closed", null, null);
        assertThat(closed.status(D10)).isEqualTo("closed");
        assertThat(closed.closedOn(D10.plusDays(30), D10)).isTrue();
        // 이상 데이터(운영 중단인데 일정이 남음)도 closed가 이긴다
        StoreClosureState both = new StoreClosureState("closed", D10, D14);
        assertThat(both.status(D10)).isEqualTo("closed");
        assertThat(both.closedOn(D14.plusDays(1), D10)).isTrue();
    }

    @Test
    void 일정_없이_휴업인_기존_행은_무기한_휴업으로_본다() {
        StoreClosureState legacy = new StoreClosureState("paused", null, null);
        assertThat(legacy.status(D10)).isEqualTo("paused");
        assertThat(legacy.closedOn(D10.plusDays(7), D10)).isTrue();
    }

    @Test
    void 직접_재개로_일정이_비면_다시_open() {
        // 재개는 business_status = open, 일정 NULL로 남긴다
        assertThat(open().status(D14.plusDays(3))).isEqualTo("open");
        assertThat(open().closedOn(D14.plusDays(3), D14.plusDays(3))).isFalse();
    }
}

package com.alleycrm.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.reservation.ClosureRange;
import com.alleycrm.reservation.ClosureTarget;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** C26 #490 휴업 계산 규칙: 새로 포함되는 범위 · 대상 버전 · 공지 정규화(12-04 최종 계약 1-7 · 4장 · 12장). */
class ClosureRulesTest {

    static LocalDate d(int day) {
        return LocalDate.of(2026, 12, day);
    }

    @Test
    void 최초_등록은_요청_범위_전체() {
        assertThat(ClosureRules.newlyIncluded(null, null, d(10), d(14))).containsExactly(new ClosureRange(d(10), d(14)));
        assertThat(ClosureRules.newlyIncluded(null, null, d(10), null)).containsExactly(new ClosureRange(d(10), null));
    }

    @Test
    void 연장은_늘어난_뒤_조각만_무기한으로_바꾸면_끝이_없다() {
        assertThat(ClosureRules.newlyIncluded(d(10), d(14), d(10), d(16))).containsExactly(new ClosureRange(d(15), d(16)));
        assertThat(ClosureRules.newlyIncluded(d(10), d(14), d(10), null)).containsExactly(new ClosureRange(d(15), null));
    }

    @Test
    void 시작_전에_앞뒤로_넓히면_두_조각이고_겹치지_않는다() {
        assertThat(ClosureRules.newlyIncluded(d(10), d(14), d(8), d(16)))
                .containsExactly(new ClosureRange(d(8), d(9)), new ClosureRange(d(15), d(16)));
    }

    @Test
    void 단축_공지만_수정_무기한에서_끝을_정하면_새로_포함되는_날이_없다() {
        assertThat(ClosureRules.newlyIncluded(d(10), d(14), d(10), d(12))).isEmpty();
        assertThat(ClosureRules.newlyIncluded(d(10), d(14), d(10), d(14))).isEmpty();
        assertThat(ClosureRules.newlyIncluded(d(10), null, d(10), d(12))).isEmpty();
        assertThat(ClosureRules.newlyIncluded(d(10), d(14), d(12), d(14))).isEmpty(); // 시작 전 시작일 늦추기
    }

    @Test
    void 시작_전에_기간을_통째로_옮기면_새_범위_전체() {
        assertThat(ClosureRules.newlyIncluded(d(10), d(14), d(20), d(22))).containsExactly(new ClosureRange(d(20), d(22)));
        assertThat(ClosureRules.newlyIncluded(d(10), d(14), d(5), d(7))).containsExactly(new ClosureRange(d(5), d(7)));
        assertThat(ClosureRules.newlyIncluded(d(10), d(14), d(15), d(16))).containsExactly(new ClosureRange(d(15), d(16)));
    }

    @Test
    void 공지는_앞뒤_공백을_빼고_비면_null_줄바꿈과_HTML은_그대로() {
        assertThat(ClosureRules.normalizeNotice(null)).isNull();
        assertThat(ClosureRules.normalizeNotice("")).isNull();
        assertThat(ClosureRules.normalizeNotice(" \t\n ")).isNull();
        assertThat(ClosureRules.normalizeNotice("  공사\n중 <b>쉬어요</b>  ")).isEqualTo("공사\n중 <b>쉬어요</b>");
    }

    @Test
    void 공백_범위는_JS_trim과_같다_NBSP_FEFF_전각공백은_지우고_U001F는_남긴다() {
        // JS: ' '.trim() === '', '﻿'.trim() === '', '　'.trim() === '', '\u001F'.trim().length === 1
        assertThat(ClosureRules.normalizeNotice(" ")).isNull();
        assertThat(ClosureRules.normalizeNotice("﻿")).isNull();
        assertThat(ClosureRules.normalizeNotice("　")).isNull();
        assertThat(ClosureRules.normalizeNotice("  \u000B\f")).isNull();
        assertThat(ClosureRules.normalizeNotice("\u001F")).isEqualTo("\u001F");
        assertThat(" ".strip()).isEqualTo(" "); // Java strip()과 다른 점(그래서 쓰지 않는다)
    }

    @Test
    void 길이는_UTF16_코드_단위로_센다_이모지는_2() {
        String emoji = "😀";
        assertThat(emoji.length()).isEqualTo(2);
        assertThat(ClosureRules.normalizeNotice(" " + "가".repeat(500) + " ").length()).isEqualTo(ClosureRules.NOTICE_MAX);
        assertThat(ClosureRules.normalizeNotice("가".repeat(499) + emoji).length()).isEqualTo(501);
    }

    @Test
    void 대상_버전은_날짜_저장_일정_closure_version_대상_중_하나라도_바뀌면_달라진다() {
        LocalDate today = d(4);
        StoreClosureRow row = new StoreClosureRow(1, "approved", "open", true, 7, d(10), d(14), null, 3);
        ClosureTarget t = new ClosureTarget(41, "R41", Instant.parse("2026-12-11T03:00:00Z"), 2, "김*수", 20000, 20000);
        String base = ClosureRules.targetsVersion(d(10), d(16), row, today, List.of(t));

        assertThat(ClosureRules.targetsVersion(d(10), d(16), row, today, List.of(t))).isEqualTo(base).hasSize(32);
        assertThat(ClosureRules.targetsVersion(d(10), d(17), row, today, List.of(t))).isNotEqualTo(base);
        assertThat(ClosureRules.targetsVersion(d(10), d(16), row, today, List.of())).isNotEqualTo(base);
        assertThat(ClosureRules.targetsVersion(d(10), d(16),
                new StoreClosureRow(1, "approved", "open", true, 7, d(10), d(14), null, 4), today, List.of(t))).isNotEqualTo(base);
        assertThat(ClosureRules.targetsVersion(d(10), d(16), row, today,
                List.of(new ClosureTarget(41, "R41", t.startAt(), 3, "김*수", 20000, 20000)))).isNotEqualTo(base);
        assertThat(ClosureRules.targetsVersion(d(10), d(16), row, d(10), List.of(t))).isNotEqualTo(base); // 단계가 바뀜
    }
}

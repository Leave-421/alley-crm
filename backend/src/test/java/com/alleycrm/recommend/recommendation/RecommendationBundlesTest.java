package com.alleycrm.recommend.recommendation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.alleycrm.recommend.domain.ReasonType;
import com.alleycrm.recommend.domain.RecommendationBadge;
import com.alleycrm.recommend.recommendation.RecommendationRepository.StoreInfo;
import com.alleycrm.recommend.recommendation.RecommendationService.Ranked;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 유형별 묶음(2026-11-29 정책 결정 2, #332 E22, FR-CRS-06 · 10). 입력은 점수 순서({@code rankAt}의 {@code all})이고, 이름의 V는 방문 데이터
 * 기반 · P는 지역 인기 가게, 숫자는 유형 안 순위다. 기본 묶음 크기는 설정값 기본 3이다.
 */
class RecommendationBundlesTest {

    private static final int SIZE = 3;

    @Test
    void 후보가_충분하면_방문_2곳과_인기_1곳() {
        assertThat(names(RecommendationService.bundles(scoreOrder("P1", "V1", "P2", "V2", "P3", "V3", "P4"), SIZE)))
                .containsExactly(List.of("V1", "V2", "P1"), List.of("V3", "P2", "P3"), List.of("P4"));
    }

    @Test
    void 방문_기반이_1곳이면_인기_2곳으로_보완한다() {
        assertThat(names(RecommendationService.bundles(scoreOrder("P1", "P2", "V1", "P3", "P4"), SIZE)))
                .containsExactly(List.of("V1", "P1", "P2"), List.of("P3", "P4"));
    }

    @Test
    void 방문_기반이_없으면_인기_3곳() {
        assertThat(names(RecommendationService.bundles(scoreOrder("P1", "P2", "P3", "P4"), SIZE)))
                .containsExactly(List.of("P1", "P2", "P3"), List.of("P4"));
    }

    @Test
    void 인기_후보가_모자라면_남은_방문_기반으로_채운다() {
        assertThat(names(RecommendationService.bundles(scoreOrder("V1", "V2", "V3", "P1", "V4", "V5"), SIZE)))
                .containsExactly(List.of("V1", "V2", "P1"), List.of("V3", "V4", "V5"));
        assertThat(names(RecommendationService.bundles(scoreOrder("V1", "V2", "V3", "V4"), SIZE)))
                .containsExactly(List.of("V1", "V2", "V3"), List.of("V4"));
    }

    @Test
    void 후보가_3곳_미만이면_있는_만큼만_방문_기반을_먼저() {
        assertThat(RecommendationService.bundles(List.of(), SIZE)).isEmpty();
        assertThat(names(RecommendationService.bundles(scoreOrder("V1"), SIZE))).containsExactly(List.of("V1"));
        assertThat(names(RecommendationService.bundles(scoreOrder("P1"), SIZE))).containsExactly(List.of("P1"));
        assertThat(names(RecommendationService.bundles(scoreOrder("V1", "V2"), SIZE))).containsExactly(List.of("V1", "V2"));
        assertThat(names(RecommendationService.bundles(scoreOrder("P1", "P2"), SIZE))).containsExactly(List.of("P1", "P2"));
        assertThat(names(RecommendationService.bundles(scoreOrder("P1", "V1"), SIZE))).containsExactly(List.of("V1", "P1"));
    }

    @Test
    void 한_바퀴_안에_같은_가게는_한_번만_모든_후보가_나오고_유형_안은_점수_순() {
        List<Ranked> all = scoreOrder("P1", "V1", "P2", "P3", "V2", "V3", "P4", "V4", "P5", "V5", "P6", "P7", "V6", "P8");

        List<List<Ranked>> bundles = RecommendationService.bundles(all, SIZE);

        List<Ranked> cycle = bundles.stream().flatMap(List::stream).toList();
        assertThat(cycle).hasSameSizeAs(all).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(all);
        assertThat(bundles).hasSize((all.size() + SIZE - 1) / SIZE);
        assertThat(bundles.subList(0, bundles.size() - 1)).allSatisfy(b -> assertThat(b).hasSize(SIZE));
        for (RecommendationBadge badge : RecommendationBadge.values()) {
            assertThat(cycle.stream().filter(r -> r.badge() == badge).map(Ranked::rank).toList()).isSorted();
        }
        for (List<Ranked> bundle : bundles) {
            assertThat(bundle.stream().map(r -> r.badge() == RecommendationBadge.VISIT_DATA ? 0 : 1).toList()).isSorted();
        }
    }

    @Test
    void 같은_입력이면_같은_묶음이다() {
        List<Ranked> all = scoreOrder("P1", "V1", "P2", "V2", "V3", "P3", "P4");

        assertThat(RecommendationService.bundles(all, SIZE)).isEqualTo(RecommendationService.bundles(all, SIZE));
    }

    @Test
    void 묶음_크기_2면_방문_1곳과_인기_1곳이고_모자란_쪽은_다른_유형으로_채운다() {
        assertThat(names(RecommendationService.bundles(scoreOrder("P1", "V1", "P2", "V2", "V3"), 2)))
                .containsExactly(List.of("V1", "P1"), List.of("V2", "P2"), List.of("V3"));
        assertThat(names(RecommendationService.bundles(scoreOrder("P1", "P2", "V1", "P3"), 2)))
                .containsExactly(List.of("V1", "P1"), List.of("P2", "P3"));
        assertThat(names(RecommendationService.bundles(scoreOrder("V1", "P1", "V2", "V3"), 2)))
                .containsExactly(List.of("V1", "P1"), List.of("V2", "V3"));
    }

    @Test
    void 묶음_크기_1이면_방문_기반을_먼저_없으면_인기() {
        assertThat(names(RecommendationService.bundles(scoreOrder("P1", "V1", "P2", "V2"), 1)))
                .containsExactly(List.of("V1"), List.of("V2"), List.of("P1"), List.of("P2"));
        assertThat(names(RecommendationService.bundles(scoreOrder("P1", "P2"), 1))).containsExactly(List.of("P1"), List.of("P2"));
    }

    @Test
    void 방문_기반_자리는_크기_3이면_2_2면_1_1이면_1() {
        assertThat(List.of(3, 2, 1).stream().map(RecommendationService::visitDataSlots).toList()).containsExactly(2, 1, 1);
    }

    @Test
    void 묶음_크기가_1보다_작으면_계산하지_않는다() {
        assertThatThrownBy(() -> RecommendationService.bundles(scoreOrder("V1"), 0)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- 준비 ----

    /** 이름 순서 = 점수 순서. 이름의 숫자가 유형 안 순위가 되도록 쓴다. */
    private static List<Ranked> scoreOrder(String... names) {
        List<Ranked> all = new ArrayList<>();
        long id = 1;
        for (String name : names) {
            boolean visitData = name.startsWith("V");
            all.add(new Ranked(Integer.parseInt(name.substring(1)), new StoreInfo(id++, name, "cafe", "center", 0.0, 0.0),
                    visitData ? RecommendationBadge.VISIT_DATA : RecommendationBadge.LOCAL_POPULAR,
                    visitData ? ReasonType.VISIT_DATA : ReasonType.ATTRACTIVENESS, "", false));
        }
        return all;
    }

    private static List<List<String>> names(List<List<Ranked>> bundles) {
        return bundles.stream().map(b -> b.stream().map(r -> r.store().name()).toList()).toList();
    }
}

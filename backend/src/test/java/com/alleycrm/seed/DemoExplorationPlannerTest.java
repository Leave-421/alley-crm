package com.alleycrm.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.seed.DemoExplorationPlanner.Exposure;
import com.alleycrm.seed.DemoExplorationPlanner.Visitor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 가상 데이터 2의 탐색 기록(E17, 06-data 9단계): 방문자 · 지도 추천 노출. DB 없이 확인한다. */
class DemoExplorationPlannerTest {

    private static final SeedRegionData DATA = SeedDataLoader.loadRegionStores();
    private static final DemoReservationPlanner.Plan RESERVATIONS = DemoReservationPlanner.plan(DATA.stores(),
            DemoReservationPlannerTest.PERIOD, 600, 20261211L);
    private static final DemoExplorationPlanner.Plan PLAN = DemoExplorationPlanner.plan(DATA.stores(), RESERVATIONS, 20261212L);

    @Test
    void 같은_seed면_같은_데이터() {
        assertThat(DemoExplorationPlanner.plan(DATA.stores(), RESERVATIONS, 20261212L)).isEqualTo(PLAN);
    }

    @Test
    void 예약한_손님마다_방문자가_있고_첫_예약_신청_전에_이어진다_익명_방문자도_있다() {
        Map<Integer, Instant> firstRequest = new HashMap<>();
        RESERVATIONS.reservations().forEach(r ->
                firstRequest.merge(r.customerIndex(), r.requestedAt(), (a, b) -> a.isBefore(b) ? a : b));

        assertThat(PLAN.visitors()).filteredOn(v -> v.customerIndex() != null).hasSize(firstRequest.size())
                .allSatisfy(v -> {
                    assertThat(v.linkedAt()).isBefore(firstRequest.get(v.customerIndex()));
                    assertThat(v.createdAt()).isBeforeOrEqualTo(v.linkedAt());
                });
        assertThat(PLAN.visitors()).filteredOn(v -> v.customerIndex() == null).isNotEmpty()
                .allSatisfy(v -> assertThat(v.linkedAt()).isNull());
        assertThat(PLAN.visitors()).extracting(Visitor::anonId).doesNotHaveDuplicates();
    }

    @Test
    void 노출은_유형별_묶음이고_리롤은_다음_묶음_같은_표시_같은_가게는_한_번() {
        Set<String> unique = new HashSet<>();
        Map<Integer, Visitor> visitors = new HashMap<>();
        PLAN.visitors().forEach(v -> visitors.put(v.index(), v));

        assertThat(PLAN.exposures()).hasSizeGreaterThan(1000).allSatisfy(e -> {
            assertThat(unique.add(e.visitorIndex() + "/" + e.displayId() + "/" + e.recommendedStoreCode())).isTrue();
            assertThat(e.recommendedStoreCode()).isNotEqualTo(e.baseStoreCode());
            assertThat(e.rank()).isPositive();
            assertThat(e.page()).isIn(0, 1);
            assertThat(e.shownAt()).isAfterOrEqualTo(visitors.get(e.visitorIndex()).createdAt());
            assertThat(e.reasonType().equals("visit_data")).isEqualTo(e.badge().equals("visit_data"));
        });
        assertThat(PLAN.exposures()).extracting(Exposure::page).contains(0, 1);
        assertThat(PLAN.exposures()).extracting(Exposure::badge).contains("visit_data", "local_popular");
    }

    @Test
    void 표시마다_실제_서비스와_같은_유형별_묶음이다_11_29_정책_결정_2() {
        Map<String, List<List<DemoRecommendationBundles.Card>>> bundles = DemoRecommendationBundles.of(
                RESERVATIONS.customers(), RESERVATIONS.reservations(), DATA.stores());
        Map<String, List<Exposure>> displays = new LinkedHashMap<>();
        PLAN.exposures().forEach(e -> displays.computeIfAbsent(e.displayId(), k -> new ArrayList<>()).add(e));

        assertThat(displays.values()).allSatisfy(cards -> {
            Exposure first = cards.get(0);
            List<DemoRecommendationBundles.Card> expected = bundles.get(first.baseStoreCode()).get(first.page());
            // 기록한 카드 = 그 기준 가게 · 그 page의 묶음 그대로(가게 · 화면 순서 · 배지 · 유형 안 순위)
            assertThat(cards).extracting(Exposure::recommendedStoreCode)
                    .containsExactlyElementsOf(expected.stream().map(DemoRecommendationBundles.Card::storeCode).toList());
            assertThat(cards).extracting(Exposure::badge)
                    .containsExactlyElementsOf(expected.stream().map(DemoRecommendationBundles.Card::badge).toList());
            assertThat(cards).extracting(Exposure::rank)
                    .containsExactlyElementsOf(expected.stream().map(DemoRecommendationBundles.Card::rank).toList());
            assertThat(cards).hasSizeBetween(1, DemoRecommendationBundles.SIZE);
            // 방문 데이터 기반 그룹 먼저
            List<String> badges = cards.stream().map(Exposure::badge).toList();
            int firstPopular = badges.indexOf("local_popular");
            assertThat(firstPopular < 0 || !badges.subList(firstPopular, badges.size()).contains("visit_data")).isTrue();
        });
    }

    @Test
    void 묶음은_방문_데이터_기반_2_지역_인기_1이고_모자라면_다른_유형으로_유형_안_순위는_각각_1부터() {
        Map<String, List<List<DemoRecommendationBundles.Card>>> bundles = DemoRecommendationBundles.of(
                RESERVATIONS.customers(), RESERVATIONS.reservations(), DATA.stores());

        assertThat(bundles.values()).allSatisfy(cycle -> {
            List<DemoRecommendationBundles.Card> all = cycle.stream().flatMap(List::stream).toList();
            long visits = all.stream().filter(DemoRecommendationBundles.Card::visitData).count();
            long populars = all.size() - visits;
            // 한 바퀴: 모든 후보가 한 번씩, 유형 안 순위는 각각 1 ~ n
            assertThat(all).extracting(DemoRecommendationBundles.Card::storeCode).doesNotHaveDuplicates();
            assertThat(all.stream().filter(DemoRecommendationBundles.Card::visitData).map(DemoRecommendationBundles.Card::rank))
                    .containsExactlyElementsOf(java.util.stream.LongStream.rangeClosed(1, visits).mapToObj(i -> (int) i).toList());
            assertThat(all.stream().filter(c -> !c.visitData()).map(DemoRecommendationBundles.Card::rank))
                    .containsExactlyElementsOf(java.util.stream.LongStream.rangeClosed(1, populars).mapToObj(i -> (int) i).toList());
            // 첫 묶음: 두 유형이 다 있으면 방문 기반 최대 2 + 지역 인기, 한 유형뿐이면 그 유형으로 3곳
            List<DemoRecommendationBundles.Card> first = cycle.get(0);
            long firstVisits = first.stream().filter(DemoRecommendationBundles.Card::visitData).count();
            assertThat(first).hasSize((int) Math.min(DemoRecommendationBundles.SIZE, all.size()));
            assertThat(firstVisits).isEqualTo(populars == 0 ? first.size() : Math.min(visits, first.size() - 1));
        });
        // 시드에 두 유형이 섞인 기준 가게와 지역 인기만 있는 기준 가게가 모두 있다
        assertThat(bundles.values()).anySatisfy(cycle -> assertThat(cycle.get(0)).extracting(DemoRecommendationBundles.Card::visitData)
                .contains(true, false));
        assertThat(bundles.values()).anySatisfy(cycle -> assertThat(cycle.get(0)).noneMatch(DemoRecommendationBundles.Card::visitData));
    }
}

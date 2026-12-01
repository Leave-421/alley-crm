package com.alleycrm.seed;

import com.alleycrm.recommend.recommendation.TypedBundles;
import com.alleycrm.seed.DemoReservationPlanner.Customer;
import com.alleycrm.seed.DemoReservationPlanner.Reservation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 시드의 추천 묶음(06-data 「가상 데이터 생성」 8 · 9단계). 지도 추천 노출(E17 탐색 기록)과 정식 코스 제안이 같이 쓴다.
 *
 * <ul>
 *   <li>후보 순서: 같은 날 바로 다음에 간 가게 순위({@link DemoReservationPlanner#nextStoreRanking}) — 05-policy 점수의 근사</li>
 *   <li>배지: 05-policy 6단계({@code n_AB ≥ 5}이고 기준 가게 방문 손님 ≥ k = 10)면 방문 데이터 기반, 아니면 지역 인기 가게</li>
 *   <li>{@code rank}: 유형(배지) 안 순위, 각각 1부터(#332부터의 뜻, CONTRACTS_API 3.1)</li>
 *   <li>묶음: 실제 서비스와 같은 규칙 {@link TypedBundles#of}(방문 데이터 기반 2 + 지역 인기 1, 모자라면 다른 유형으로, 후보가
 *       모자라면 있는 만큼)</li>
 * </ul>
 * 시드 가게는 모두 참여 가게라 추천 대상 제한(탈퇴 신청 중 등)에 걸리는 가게가 없다. 시드에 그런 가게를 더하면 여기서 후보를 걸러야 한다.
 */
final class DemoRecommendationBundles {

    /** 한 묶음 크기(설정 recommend_count 기본값, 3.1). */
    static final int SIZE = 3;
    /** '방문 데이터 기반' 배지 기준(05-policy 6단계: n_AB ≥ 5, n_A ≥ k = 10). */
    static final int VISIT_DATA_MIN_PAIR = 5;
    static final int VISIT_DATA_MIN_BASE = 10;

    /** 묶음의 카드 한 장. */
    record Card(String storeCode, boolean visitData, int rank) {
        String badge() {
            return visitData ? "visit_data" : "local_popular";
        }
    }

    private DemoRecommendationBundles() {
    }

    /** 기준 가게 코드 → 한 바퀴 묶음들(첫 묶음이 page 0). */
    static Map<String, List<List<Card>>> of(List<Customer> customers, List<Reservation> reservations,
            List<SeedRegionData.Store> stores) {
        Map<String, List<String>> ranking = DemoReservationPlanner.nextStoreRanking(customers, reservations, stores);
        Map<String, Map<String, Set<Integer>>> pairs = DemoReservationPlanner.transitionCustomers(reservations);
        Map<String, Long> baseVisitors = new HashMap<>();
        reservations.stream().filter(r -> "visited".equals(r.status()))
                .map(r -> r.storeCode() + "#" + r.customerIndex()).distinct()
                .forEach(key -> baseVisitors.merge(key.substring(0, key.indexOf('#')), 1L, Long::sum));

        Map<String, List<List<Card>>> bundles = new HashMap<>();
        for (SeedRegionData.Store base : stores) {
            boolean enoughBase = baseVisitors.getOrDefault(base.code(), 0L) >= VISIT_DATA_MIN_BASE;
            Map<String, Set<Integer>> next = pairs.getOrDefault(base.code(), Map.of());
            int visitRank = 0;
            int popularRank = 0;
            List<Card> cards = new ArrayList<>();
            for (String store : ranking.get(base.code())) {
                boolean visitData = enoughBase && next.getOrDefault(store, Set.of()).size() >= VISIT_DATA_MIN_PAIR;
                cards.add(new Card(store, visitData, visitData ? ++visitRank : ++popularRank));
            }
            bundles.put(base.code(), TypedBundles.of(cards, Card::visitData, SIZE));
        }
        return bundles;
    }
}

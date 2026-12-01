package com.alleycrm.recommend.recommendation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Predicate;

/**
 * 추천 유형별 묶음 규칙(2026-11-29 정책 결정 2, #332 E22, CONTRACTS_API 3.1 「공통 규칙」). 지도 추천 · 정식 코스 제안
 * ({@link RecommendationService#bundles})과 시연 데이터(시드)가 같은 규칙을 쓰도록 한 곳에 둔다.
 *
 * <p>점수 순서 그대로 방문 데이터 기반 · 지역 인기 가게 대기열을 나누고, 묶음마다
 * <ol>
 * <li>방문 데이터 기반에서 최대 {@link #visitDataSlots}곳</li>
 * <li>나머지 자리를 지역 인기 가게로</li>
 * <li>지역 인기 가게가 모자라면 남은 방문 데이터 기반으로</li>
 * </ol>
 * 채운다(방문 데이터 기반이 모자라면 2에서 지역 인기 가게가 그 자리를 채운다). 묶음 안은 방문 데이터 기반 그룹이 먼저이고, 그룹 안은
 * 점수 순이다. 두 대기열이 모두 비면 한 바퀴가 끝난다. 그래서 한 바퀴 안에 같은 후보가 두 번 나오지 않고 모든 후보가 한 번씩
 * 나오며, 묶음 수는 (후보 수 ÷ size)의 올림이다.
 */
public final class TypedBundles {

    private TypedBundles() {
    }

    /** 한 묶음에서 방문 데이터 기반에 먼저 주는 자리 수(최소 1). 크기 3이면 2. */
    public static int visitDataSlots(int size) {
        return Math.max(1, size - 1);
    }

    /**
     * @param scoreOrder 두 유형을 함께 담은 후보(점수 순)
     * @param visitData 방문 데이터 기반인지
     * @param size 묶음 크기(1 이상)
     */
    public static <T> List<List<T>> of(List<T> scoreOrder, Predicate<T> visitData, int size) {
        if (size < 1) {
            throw new IllegalArgumentException("묶음 크기는 1 이상이어야 합니다: " + size);
        }
        Deque<T> visits = new ArrayDeque<>();
        Deque<T> populars = new ArrayDeque<>();
        for (T candidate : scoreOrder) {
            (visitData.test(candidate) ? visits : populars).add(candidate);
        }
        List<List<T>> bundles = new ArrayList<>();
        while (!visits.isEmpty() || !populars.isEmpty()) {
            List<T> bundle = take(visits, visitDataSlots(size));
            List<T> popular = take(populars, size - bundle.size());
            bundle.addAll(take(visits, size - bundle.size() - popular.size()));
            bundle.addAll(popular);
            bundles.add(List.copyOf(bundle));
        }
        return bundles;
    }

    private static <T> List<T> take(Deque<T> queue, int count) {
        List<T> taken = new ArrayList<>();
        while (taken.size() < count && !queue.isEmpty()) {
            taken.add(queue.poll());
        }
        return taken;
    }
}

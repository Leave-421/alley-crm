package com.alleycrm.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.time.AppClock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * NFR-08 #1(E17 #108): 가상 데이터를 실제 MySQL에 넣은 뒤 패턴 3개가 집계에 드러나는지 확인한다. Docker 필요.
 * 계획 단계 검사(DemoReservationPlannerTest)와 달리 적재된 표를 SQL로 센다. 정의는 #108 분석 자료의 SQL과 같다:
 * <ul>
 *   <li>패턴 1: 같은 손님 · 같은 날(예약 시작 시각의 Asia/Seoul 날짜) 방문 처리 예약을 시작 시각 순으로 놓고, 카페 방문의 바로
 *       다음 방문이 디저트인 비율. 연령 구간은 customer.age_group('age_20_or_under' = 20대 이하)</li>
 *   <li>패턴 2: 주점의 취소 아닌 예약 중 저녁(TimeBand.EVENING 17 ~ 21시, Asia/Seoul)을 요일별로, 문 연 주점 · 날 1곳당으로 센다</li>
 *   <li>패턴 3: FR-ANL-06 재방문(방문일 하루 한 번, 바로 앞 방문일과 1 ~ 60일 간격). 코스 추천 이용자 = 관찰 기간 안에 소개
 *       수수료가 생긴 예약의 회원, 비교 = 방문한 그 밖의 회원. 가게 단위는 손님 · 가게 쌍(코스 추천 이용자는 소개로 간 그 가게)</li>
 * </ul>
 * 모든 집계와 집단 분류는 같은 관찰 기간(예약 시작 시각의 Asia/Seoul 날짜)으로 자른다. 패턴 3은 관찰 기간 전체의 재방문을
 * 비교하므로 소개 방문 전의 재방문도 들어갈 수 있다. 가상 데이터에서 소개가 확정된 회원의 재방문율이 더 높은지를 볼 뿐,
 * 코스 추천의 인과 효과를 검증하지 않는다.
 * 가상 손님 수는 시드 설정값 그대로 쓴다(시연 데이터와 같은 크기). 시계는 SeedLoaderIntegrationTest와 같은 시각이다.
 */
@SpringBootTest(properties = {"seed.close-after-run=false",
        "DEMO_CUSTOMER_PASSWORD=", "DEMO_OWNER_PASSWORD=", "DEMO_ASSOCIATION_PASSWORD="})
@ActiveProfiles("seed")
@Import(TestcontainersConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SeedPatternIntegrationTest {

    /** 관찰 기간: 2026-12-01 14:00 KST에 넣은 가상 데이터의 지난 기록(9/1 ~ 11/30). */
    static final Instant NOW = Instant.parse("2026-12-01T05:00:00Z");
    static final String FROM = "2026-09-01";
    static final String TO = "2026-11-30";
    static final int REVISIT_DAYS = 60;

    private static final String KST_DAY = "DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR))";

    /** 패턴 1: [20대 이하 여부, 카페 방문 수, 그중 같은 날 바로 다음이 디저트] */
    private static final String CAFE_TO_DESSERT = """
            WITH visits AS (
                SELECT r.customer_id, s.category,
                       LEAD(s.category) OVER (PARTITION BY r.customer_id, %1$s ORDER BY r.start_at, r.id) AS next_category
                FROM reservation r JOIN store s ON s.id = r.store_id
                WHERE r.status = 'visited' AND %1$s BETWEEN ? AND ?
            )
            SELECT COALESCE(c.age_group = 'age_20_or_under', 0) AS twenties, COUNT(*) AS cafe_visits,
                   COALESCE(SUM(v.next_category = 'dessert'), 0) AS to_dessert
            FROM visits v JOIN customer c ON c.id = v.customer_id
            WHERE v.category = 'cafe'
            GROUP BY twenties
            """.formatted(KST_DAY);

    /** 패턴 2: 요일(1 = 월요일)별 주점 저녁 예약 수와 문 연 주점 · 날 수 */
    private static final String PUB_EVENING_BY_DAY = """
            WITH RECURSIVE dates AS (
                SELECT DATE(?) AS d UNION ALL SELECT d + INTERVAL 1 DAY FROM dates WHERE d < DATE(?)
            ),
            open_days AS (
                SELECT WEEKDAY(d.d) + 1 AS dow, COUNT(*) AS open_days
                FROM dates d JOIN store s ON s.category = 'pub'
                WHERE FIND_IN_SET(ELT(WEEKDAY(d.d) + 1, 'mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'), s.closed_days) = 0
                GROUP BY dow
            ),
            evening AS (
                SELECT WEEKDAY(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) + 1 AS dow, COUNT(*) AS n
                FROM reservation r JOIN store s ON s.id = r.store_id
                WHERE s.category = 'pub' AND r.status <> 'canceled'
                  AND HOUR(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN 17 AND 20
                  AND %s BETWEEN ? AND ?
                GROUP BY dow
            )
            SELECT o.dow, o.open_days, COALESCE(e.n, 0) AS evening
            FROM open_days o LEFT JOIN evening e ON e.dow = o.dow
            ORDER BY o.dow
            """.formatted(KST_DAY);

    /** 패턴 3 권역 단위: [코스 추천 이용자 여부, 회원 수, 재방문 회원 수] */
    private static final String REGION_REVISIT = """
            WITH visit_days AS (
                SELECT DISTINCT r.customer_id, %1$s AS d FROM reservation r
                WHERE r.status = 'visited' AND %1$s BETWEEN ? AND ?
            ),
            per_customer AS (
                SELECT customer_id, COALESCE(MAX(gap BETWEEN 1 AND ?), 0) AS revisited
                FROM (SELECT customer_id, DATEDIFF(d, LAG(d) OVER (PARTITION BY customer_id ORDER BY d)) AS gap
                      FROM visit_days) g
                GROUP BY customer_id
            ),
            course_users AS (
                SELECT DISTINCT r.customer_id FROM referral_fee f JOIN reservation r ON r.id = f.reservation_id
                WHERE %1$s BETWEEN ? AND ?
            )
            SELECT cu.customer_id IS NOT NULL AS course_user, COUNT(*) AS customers, SUM(p.revisited) AS revisited
            FROM per_customer p JOIN customer c ON c.id = p.customer_id
            LEFT JOIN course_users cu ON cu.customer_id = p.customer_id
            WHERE c.type = 'member'
            GROUP BY course_user
            """.formatted(KST_DAY);

    /** 패턴 3 가게 단위: [코스 가게 쌍 여부, 쌍 수, 재방문 쌍 수]. 코스 추천 이용자의 그 밖의 가게는 뺀다 */
    private static final String STORE_REVISIT = """
            WITH visit_days AS (
                SELECT DISTINCT r.customer_id, r.store_id, %1$s AS d FROM reservation r
                WHERE r.status = 'visited' AND %1$s BETWEEN ? AND ?
            ),
            per_pair AS (
                SELECT customer_id, store_id, COALESCE(MAX(gap BETWEEN 1 AND ?), 0) AS revisited
                FROM (SELECT customer_id, store_id,
                             DATEDIFF(d, LAG(d) OVER (PARTITION BY customer_id, store_id ORDER BY d)) AS gap
                      FROM visit_days) g
                GROUP BY customer_id, store_id
            ),
            course_pairs AS (
                SELECT DISTINCT r.customer_id, r.store_id FROM referral_fee f JOIN reservation r ON r.id = f.reservation_id
                WHERE %1$s BETWEEN ? AND ?
            ),
            course_users AS (SELECT DISTINCT customer_id FROM course_pairs)
            SELECT cp.customer_id IS NOT NULL AS course_pair, COUNT(*) AS pairs, SUM(p.revisited) AS revisited
            FROM per_pair p JOIN customer c ON c.id = p.customer_id
            LEFT JOIN course_pairs cp ON cp.customer_id = p.customer_id AND cp.store_id = p.store_id
            LEFT JOIN course_users cu ON cu.customer_id = p.customer_id
            WHERE c.type = 'member' AND (cp.customer_id IS NOT NULL OR cu.customer_id IS NULL)
            GROUP BY course_pair
            """.formatted(KST_DAY);

    @Autowired
    SeedLoader loader;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AppClock clock;

    @BeforeAll
    void loadOnce() {
        clock.setTo(NOW);
        loader.resetAndLoad(SeedDataLoader.loadRegionStores());
    }

    @AfterAll
    void resetClock() {
        clock.reset();
    }

    @Test
    void 이십대_이하는_카페_다음에_디저트로_훨씬_자주_이어간다_NFR_08_1_패턴_1() {
        Map<Boolean, long[]> byTwenties = counts(CAFE_TO_DESSERT, "twenties", "cafe_visits", "to_dessert", FROM, TO);
        long[] twenties = byTwenties.get(true);
        long[] others = byTwenties.get(false);

        assertThat(twenties[1]).as("20대 이하 카페 → 디저트 건수").isGreaterThanOrEqualTo(50);
        assertThat(rate(twenties)).as("20대 이하 %s vs 그 밖 %s", rate(twenties), rate(others))
                .isGreaterThan(rate(others) * 2);
    }

    @Test
    void 주점_저녁_예약은_금요일에_가장_많고_다른_요일의_두_배를_넘는다_NFR_08_1_패턴_2() {
        List<Map<String, Object>> rows = jdbc.queryForList(PUB_EVENING_BY_DAY, FROM, TO, FROM, TO);
        assertThat(rows).hasSize(7);
        double friday = 0;
        long othersEvening = 0;
        long othersOpenDays = 0;
        double maxOthers = 0;
        for (Map<String, Object> row : rows) {
            long evening = ((Number) row.get("evening")).longValue();
            long openDays = ((Number) row.get("open_days")).longValue();
            if (((Number) row.get("dow")).intValue() == 5) {
                friday = (double) evening / openDays;
            } else {
                othersEvening += evening;
                othersOpenDays += openDays;
                maxOthers = Math.max(maxOthers, (double) evening / openDays);
            }
        }
        double othersRate = (double) othersEvening / othersOpenDays;

        assertThat(friday).as("금요일 %s vs 다른 요일 %s(문 연 주점 · 날 1곳당)", friday, othersRate)
                .isGreaterThan(othersRate * 2)
                .isGreaterThan(maxOthers);
    }

    @Test
    void 코스_추천_이용자는_60일_재방문율이_더_높다_NFR_08_1_패턴_3() {
        Map<Boolean, long[]> region = counts(REGION_REVISIT, "course_user", "customers", "revisited",
                FROM, TO, REVISIT_DAYS, FROM, TO);
        Map<Boolean, long[]> store = counts(STORE_REVISIT, "course_pair", "pairs", "revisited",
                FROM, TO, REVISIT_DAYS, FROM, TO);

        assertThat(region.get(true)[0]).as("코스 추천 이용자 수(5명 미만이면 숨기는 집계라 표본 확인)").isGreaterThanOrEqualTo(30);
        // 권역 단위(FR-ANL-06 대시보드와 같은 정의)
        assertThat(rate(region.get(true))).as("권역 단위 코스 추천 이용자 %s vs 그 밖의 회원 %s",
                rate(region.get(true)), rate(region.get(false))).isGreaterThan(rate(region.get(false)));
        // 가게 단위: 소개로 간 그 가게를 다시 찾는 비율이 그 밖의 회원의 가게 재방문율보다 뚜렷하게 높다
        assertThat(rate(store.get(true))).as("가게 단위 코스 가게 %s vs 그 밖의 회원 %s",
                rate(store.get(true)), rate(store.get(false)))
                .isGreaterThan(rate(store.get(false)) * 2)
                .isGreaterThan(0.3);
    }

    /** 집계 결과를 [분모, 분자]로. 키는 0/1 칸 */
    private Map<Boolean, long[]> counts(String sql, String key, String denominator, String numerator, Object... args) {
        Map<Boolean, long[]> result = new java.util.HashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(sql, args)) {
            result.put(((Number) row.get(key)).intValue() == 1,
                    new long[] {((Number) row.get(denominator)).longValue(), ((Number) row.get(numerator)).longValue()});
        }
        assertThat(result).containsKeys(true, false);
        return result;
    }

    private static double rate(long[] counts) {
        return counts[0] == 0 ? 0 : (double) counts[1] / counts[0];
    }
}

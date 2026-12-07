package com.alleycrm.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.recommend.todaycourse.TodayCourseService;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * E30 #496 최종 시드의 휴업 · 운영 중단 사례(C26 #490 · D30 #491 · E28 #492 · E32 #534). 사례마다 실제 서비스 경로의 결과가
 * 남았는지 본다. 설정은 {@link SeedLoaderIntegrationTest}와 같다(시연 계정 없이 — 사례 손님은 첫 시연 회원).
 */
@SpringBootTest(properties = {"seed.close-after-run=false", "seed.demo.customers=80",
        "DEMO_CUSTOMER_PASSWORD=", "DEMO_OWNER_PASSWORD=", "DEMO_ASSOCIATION_PASSWORD="})
@ActiveProfiles("seed")
@Import(TestcontainersConfiguration.class)
class SeedClosureIntegrationTest {

    /** 2026-12-01(화) 14:00 KST */
    static final Instant NOW = Instant.parse("2026-12-01T05:00:00Z");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    @Autowired
    SeedLoader loader;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;

    @Autowired
    TodayCourseService todayCourses;

    Map<String, Long> ids;

    @BeforeEach
    void fixClock() {
        clock.setTo(NOW);
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void 시연일_휴업과_운영_중단이_있어도_평일_오후와_저녁에_두_코스_이상_보인다() {
        clock.setTo(Instant.parse("2026-12-10T01:00:00Z"));
        SeedLoader.Result result = loader.resetAndLoad(SeedDataLoader.loadRegionStores());
        long regionId = result.regionStores().regionId();

        assertThat(result.demoClosures().cases()).hasSize(6);
        assertThat(result.todayCourseVisits()).isPositive();
        clock.setTo(Instant.parse("2026-12-10T06:00:00Z"));
        assertThat(todayCourses.todayCourses(regionId).items()).hasSizeBetween(2, 3);
        clock.setTo(Instant.parse("2026-12-10T09:30:00Z"));
        assertThat(todayCourses.todayCourses(regionId).items()).hasSizeBetween(2, 3);
    }

    @Test
    void 휴업_예정_유한_휴업_무기한_재개_지연_운영_중단_직접_재개_사례가_실제_규칙대로_남는다() {
        SeedLoader.Result result = loader.resetAndLoad(SeedDataLoader.loadRegionStores());
        ids = result.regionStores().storeIdsByCode();
        DemoClosureSeeder.Result closures = result.demoClosures();

        assertThat(closures.cases()).containsKeys("휴업 예정", "유한 휴업 중", "무기한 휴업", "운영 중단", "직접 영업 재개 · 쿠폰 되돌림 후 재적용");
        assertThat(schedule("S12")).containsEntry("closure_start_date", Date.valueOf(TODAY.plusDays(3)))
                .containsEntry("closure_expected_end_date", Date.valueOf(TODAY.plusDays(5)));
        assertThat(schedule("S13")).containsEntry("closure_start_date", Date.valueOf(TODAY))
                .containsEntry("closure_expected_end_date", Date.valueOf(TODAY.plusDays(2)));
        assertThat(schedule("S11")).containsEntry("closure_start_date", Date.valueOf(TODAY)).containsEntry("closure_expected_end_date", null);
        // 휴업 기간의 확정 예약이 남지 않는다(휴업 취소 · 전액 환불)
        for (String code : List.of("S12", "S13", "S11")) {
            assertThat(confirmedInClosure(code)).as(code).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservation WHERE cancel_detail = 'closure'", Integer.class))
                .isEqualTo(closures.canceled());
        // 무기한 휴업: 예약 가능 기간보다 먼 장기 예약도 휴업 취소 · 전액 환불
        assertThat(jdbc.queryForMap("""
                SELECT r.status, r.cancel_detail, r.refund_amount FROM reservation r WHERE r.store_id = ? AND r.start_at > ? AND r.deposit_amount = ?
                """, ids.get("S11"), NOW.plusSeconds(19 * 86_400L), DemoClosureSeeder.DEPOSIT))
                .containsEntry("status", "canceled").containsEntry("cancel_detail", "closure").containsEntry("refund_amount", DemoClosureSeeder.DEPOSIT);

        // 재개 지연: 어제 하루 휴업이 지났는데 재개하지 않음(열린 구간), 오늘 이후 확정 예약 없음
        assertThat(closures.overdueStore()).isIn(DemoClosureSeeder.OVERDUE_CANDIDATES);
        assertThat(schedule(closures.overdueStore())).containsEntry("closure_expected_end_date", Date.valueOf(TODAY.minusDays(1)));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM reservation r
                WHERE r.store_id = ? AND r.status = 'confirmed' AND r.start_at > ?
                """, Integer.class, ids.get(closures.overdueStore()), NOW)).isZero();

        // 운영 중단: 예약에 이어지지 않은 미사용 쿠폰만 적용 취소, 확정 예약에 적용된 쿠폰은 그대로
        assertThat(jdbc.queryForObject("SELECT business_status FROM store WHERE id = ?", String.class, ids.get("S14"))).isEqualTo("closed");
        assertThat(closures.closedCouponsCanceled()).isEqualTo(2);
        assertThat(jdbc.queryForList("""
                SELECT c.status FROM coupon c
                WHERE c.target_store_id = ? AND c.reservation_id IS NOT NULL
                """, String.class, ids.get("S14"))).containsExactly("applied");

        // 직접 영업 재개: 일정 없음 · 구간 닫힘, 휴업 취소된 예약은 그대로, 되돌아온 쿠폰을 새 예약에 다시 적용(이력 2건)
        assertThat(schedule("S15")).containsEntry("closure_start_date", null);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM store_closure_period p WHERE p.store_id = ? AND p.end_at IS NULL
                """, Integer.class, ids.get("S15"))).isZero();
        Map<String, Object> reused = jdbc.queryForMap("""
                SELECT c.id, c.status, COUNT(a.id) AS applications, SUM(a.released_at IS NOT NULL) AS released
                FROM coupon c JOIN coupon_application a ON a.coupon_id = c.id
                WHERE c.target_store_id = ? AND c.coupon_policy_id = (SELECT MAX(id) FROM coupon_policy WHERE store_id = ?)
                GROUP BY c.id, c.status
                """, ids.get("S15"), ids.get("S15"));
        assertThat(reused).containsEntry("status", "applied");
        assertThat(((Number) reused.get("applications")).intValue()).isEqualTo(2);
        assertThat(((Number) reused.get("released")).intValue()).isEqualTo(1);

        // 시연 사장님 가게는 정상 영업(휴업 관리 시연용)
        assertThat(schedule("S01")).containsEntry("closure_start_date", null);
        assertThat(jdbc.queryForObject("SELECT business_status FROM store WHERE id = ?", String.class, ids.get("S01"))).isEqualTo("open");
    }

    @Test
    void 일요일_다음_날_월요일에_시드해도_재개_지연_사례가_생기고_지난_예약과_어긋나지_않는다() {
        // 12-07(월) 10:00 KST: 어제(일)에 예전 후보 S10 · S09 · S06이 모두 영업해 사례가 빠지던 날짜(12-06 확인)
        Instant monday = Instant.parse("2026-12-07T01:00:00Z");
        clock.setTo(monday);

        SeedLoader.Result result = loader.resetAndLoad(SeedDataLoader.loadRegionStores());
        ids = result.regionStores().storeIdsByCode();
        String overdue = result.demoClosures().overdueStore();

        assertThat(result.demoClosures().cases()).hasSize(6).containsEntry("재개 지연", overdue);
        assertThat(overdue).isIn(DemoClosureSeeder.OVERDUE_CANDIDATES).isNotIn("S01", "S05", "S08", "S11", "S12", "S13", "S14", "S15");
        assertThat(schedule(overdue)).containsEntry("closure_start_date", Date.valueOf("2026-12-06"))
                .containsEntry("closure_expected_end_date", Date.valueOf("2026-12-06"));
        // 휴업 구간(어제 00:00 KST부터 열림) 안에 지난 예약이 없다: 방문 · 취소 이력과 어긋나지 않음
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM reservation WHERE store_id = ? AND start_at >= '2026-12-05 15:00:00' AND start_at < ?
                """, Integer.class, ids.get(overdue), monday)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM store_closure_period WHERE store_id = ? AND type = 'paused' AND end_at IS NULL
                  AND start_at = '2026-12-05 15:00:00'
                """, Integer.class, ids.get(overdue))).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM reservation WHERE store_id = ? AND status = 'confirmed' AND start_at > ?
                """, Integer.class, ids.get(overdue), monday)).isZero();
        assertThat(jdbc.queryForObject("SELECT business_status FROM store WHERE id = ?", String.class, ids.get("S01"))).isEqualTo("open");
    }

    private Map<String, Object> schedule(String code) {
        return jdbc.queryForMap("SELECT closure_start_date, closure_expected_end_date FROM store WHERE id = ?", ids.get(code));
    }

    private int confirmedInClosure(String code) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM reservation r JOIN store s ON s.id = r.store_id
                WHERE s.id = ? AND r.status = 'confirmed' AND r.start_at > ?
                  AND r.start_at >= TIMESTAMP(s.closure_start_date) - INTERVAL 9 HOUR
                  AND (s.closure_expected_end_date IS NULL OR r.start_at < TIMESTAMP(s.closure_expected_end_date) + INTERVAL 15 HOUR)
                """, Integer.class, ids.get(code), NOW);
    }
}

package com.alleycrm.seed;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

/**
 * ⑦ 가상 데이터 2의 쿠폰 시연 사례(E17 #279, NFR-08 #5): {@link DemoCouponPlanner}의 계획을 가게 쿠폰 행사 · 추천 노출 · 쿠폰으로
 * 넣는다. 쿠폰의 추천 출처 칸은 비운다(E23 #361). 행사의 발급 수는 넣은 쿠폰 수와 같다. 쿠폰 · 노출은 {@code data_source = 'demo'}이고 시각 칸은 UTC 값이다.
 */
@Component
@Profile("seed")
@EnableConfigurationProperties(DemoDataProperties.class)
class DemoCouponSeeder {

    static final String DEMO = DemoReservationSeeder.DEMO;

    private final JdbcTemplate jdbc;
    private final DemoDataProperties properties;

    DemoCouponSeeder(JdbcTemplate jdbc, DemoDataProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    /** 넣은 행사 · 쿠폰 수와 사례별 쿠폰 수. */
    /** @param exposureRows 받기 전에 본 노출 · 반복 발급 제한 노출로 넣은 노출 행 수(한 표시 = 그 묶음 카드 전부) */
    record Result(int events, int coupons, Map<DemoCouponPlanner.Case, Long> byCase, int blockedRevisits, int exposureRows) {
    }

    Result insert(SeedRegionData data, RegionStoreSeeder.Result regionStores, DemoReservationSeeder.Result reservations,
            DemoCourseSeeder.Result courses) {
        Map<String, Long> storeIds = regionStores.storeIdsByCode();
        DemoCouponPlanner.Plan plan = DemoCouponPlanner.plan(data.stores(), reservations.plan(), courses.exploration(),
                properties.randomSeed() + 2);

        Map<String, Long> issued = plan.coupons().stream()
                .collect(Collectors.groupingBy(DemoCouponPlanner.Coupon::eventKey, Collectors.counting()));
        Map<String, Long> eventIds = new HashMap<>();
        for (DemoCouponPlanner.Event e : plan.events()) {
            eventIds.put(e.key(), insertEvent(e, storeId(storeIds, e.storeCode()), issued.getOrDefault(e.key(), 0L)));
        }
        // 받기 전에 본 노출 · 반복 발급 제한 노출은 탐색 기록으로 넣고, 쿠폰과 잇지 않는다(출처 칸은 비움, E23 #361)
        plan.exposures().forEach(e -> insertExposure(e, courses.visitorIds(), storeIds));
        plan.blockedRevisits().forEach(e -> insertExposure(e, courses.visitorIds(), storeIds));

        Map<String, DemoCouponPlanner.Event> events = plan.events().stream()
                .collect(Collectors.toMap(DemoCouponPlanner.Event::key, Function.identity()));
        List<Object[]> rows = plan.coupons().stream().map(c -> new Object[] {
                reservations.customerIds().get(c.customerIndex()), eventIds.get(c.eventKey()),
                storeId(storeIds, events.get(c.eventKey()).storeCode()), utc(c.downloadedAt()), utc(c.expiresAt()), c.status(),
                c.reservationNo() == null ? null : reservations.reservationIds().get(c.reservationNo()),
                c.discountApplied(), utc(c.usedAt()), DEMO}).toList();
        jdbc.batchUpdate("""
                INSERT INTO coupon (customer_id, issuer_kind, coupon_policy_id, target_store_id, downloaded_at, expires_at,
                                    status, reservation_id, discount_applied, used_at, data_source)
                VALUES (?, 'store', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, rows);
        insertApplications();

        Map<DemoCouponPlanner.Case, Long> byCase = plan.coupons().stream()
                .collect(Collectors.groupingBy(DemoCouponPlanner.Coupon::kind, Collectors.counting()));
        int exposureRows = java.util.stream.Stream.concat(plan.exposures().stream(), plan.blockedRevisits().stream())
                .mapToInt(e -> e.bundle().size()).sum();
        return new Result(plan.events().size(), plan.coupons().size(), byCase, plan.blockedRevisits().size(), exposureRows);
    }

    /**
     * 시드 쿠폰은 쿠폰 적용(CouponApplyService)을 거치지 않고 바로 넣으므로, 예약에 이어진 쿠폰마다 적용 이력(E32)을 같이 넣는다.
     * 규칙은 마이그레이션 백필과 같다: 적용 시각 = 그 예약의 신청 시각, 해제 정보 없음. 시드 계획의 쿠폰은 예약 신청 때 적용된 것이다.
     */
    private void insertApplications() {
        jdbc.update("""
                INSERT INTO coupon_application (coupon_id, reservation_id, applied_at)
                SELECT c.id, c.reservation_id, r.requested_at
                FROM coupon c
                JOIN reservation r ON r.id = c.reservation_id
                WHERE NOT EXISTS (SELECT 1 FROM coupon_application a WHERE a.coupon_id = c.id AND a.reservation_id = c.reservation_id)
                ORDER BY c.id
                """);
    }

    private long insertEvent(DemoCouponPlanner.Event e, long storeId, long issuedCount) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, discount_rate, max_discount_amount,
                                               service_name, service_value, valid_days, total_quantity, issued_count,
                                               confirmed_at, stopped_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, storeId);
            ps.setString(2, e.benefitType());
            ps.setObject(3, e.discountAmount());
            ps.setObject(4, e.discountPercent());
            ps.setObject(5, e.maxDiscountAmount());
            ps.setString(6, e.serviceName());
            ps.setObject(7, e.serviceValue());
            ps.setInt(8, e.validDays());
            ps.setInt(9, e.totalQuantity());
            ps.setLong(10, issuedCount);
            ps.setObject(11, utc(e.confirmedAt()));
            ps.setObject(12, utc(e.stoppedAt()));
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    /**
     * 받기 전에 본 노출 · 반복 발급 제한 노출(탐색 기록). 그 가게 카드가 있던 묶음을 화면 순서대로 한 표시로 넣는다(배지 · 유형 안 순위는
     * 묶음 값 그대로, 지역 인기 가게의 근거 종류는 매력도).
     */
    private void insertExposure(DemoCouponPlanner.SeenExposure e, Map<Integer, Long> visitorIds, Map<String, Long> storeIds) {
        jdbc.batchUpdate("""
                INSERT INTO recommendation_exposure (visitor_id, display_id, base_store_id, recommended_store_id, `rank`,
                                                     page, badge, reason_type, shown_at, data_source)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, e.bundle().stream().map(card -> new Object[] {visitorIds.get(e.visitorIndex()), e.displayId(),
                        storeId(storeIds, e.baseStoreCode()), storeId(storeIds, card.storeCode()), card.rank(), e.page(),
                        card.badge(), card.visitData() ? "visit_data" : "attractiveness", utc(e.shownAt()), DEMO}).toList());
    }

    private static long storeId(Map<String, Long> storeIds, String code) {
        Long id = storeIds.get(code);
        if (id == null) {
            throw new IllegalStateException("가상 데이터의 가게가 시드에 없습니다: " + code);
        }
        return id;
    }

    /** DB의 DATETIME 칸은 UTC 시각 그대로다(JdbcTemplate은 LocalDateTime을 바꾸지 않는다). */
    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}

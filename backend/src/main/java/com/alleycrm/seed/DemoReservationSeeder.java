package com.alleycrm.seed;

import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.store.StoreService;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

/**
 * ⑤ 가상 데이터 1(E16 #107): {@link DemoReservationPlanner}의 계획을 손님 · 예약 표에 넣는다.
 * 표 · 칸은 D1 · D19 마이그레이션 그대로 쓰고, 모든 행은 {@code data_source = 'demo'}(NFR-10)다.
 * 시각 칸은 UTC 값이다. 예약금 · 방문 금액은 예약 칸에만 남기고 가상 잔액 거래는 만들지 않는다.
 */
@Component
@Profile("seed")
@EnableConfigurationProperties(DemoDataProperties.class)
class DemoReservationSeeder {

    static final String DEMO = "demo";

    private final JdbcTemplate jdbc;
    private final DemoDataProperties properties;
    private final StoreService stores;

    DemoReservationSeeder(JdbcTemplate jdbc, DemoDataProperties properties, StoreService stores) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.stores = stores;
    }

    /**
     * 넣은 손님 · 예약 수와 가상 데이터 2(E17)가 이어 쓸 계획 · ID.
     *
     * @param customerIds 계획의 손님 번호 → 손님 ID
     * @param reservationIds 예약번호 → 예약 ID
     */
    record Result(int customers, int reservations, int canceled, int visited, DemoReservationPlanner.Plan plan,
            Map<Integer, Long> customerIds, Map<String, Long> reservationIds) {
    }

    /** @param period 지난 기록의 기간(시드를 돌린 날 기준, {@link SeedLoader}가 서버 시계로 정한다) */
    Result insert(SeedRegionData data, RegionStoreSeeder.Result regionStores, DemoPeriod period) {
        DemoReservationPlanner.Plan plan = DemoReservationPlanner.plan(
                data.stores(), period, properties.customers(), properties.randomSeed());
        Map<Integer, List<DemoReservationPlanner.Reservation>> byCustomer = plan.reservations().stream()
                .collect(Collectors.groupingBy(DemoReservationPlanner.Reservation::customerIndex));
        Map<Integer, Long> customerIds = new HashMap<>();
        for (DemoReservationPlanner.Customer customer : plan.customers()) {
            customerIds.put(customer.index(),
                    insertCustomer(customer, byCustomer.getOrDefault(customer.index(), List.of())));
        }
        insertReservations(plan.reservations(), customerIds, regionStores.storeIdsByCode());
        Map<String, Long> reservationIds = new HashMap<>();
        jdbc.query("SELECT id, reservation_no FROM reservation WHERE data_source = ?",
                rs -> {
                    reservationIds.put(rs.getString("reservation_no"), rs.getLong("id"));
                }, DEMO);
        int canceled = (int) plan.reservations().stream().filter(r -> "canceled".equals(r.status())).count();
        return new Result(plan.customers().size(), plan.reservations().size(), canceled,
                plan.reservations().size() - canceled, plan, customerIds, reservationIds);
    }

    int addShowcaseVisits(SeedRegionData data, RegionStoreSeeder.Result regionStores, Result history) {
        List<Long> candidates = jdbc.queryForList("""
                SELECT id FROM store WHERE region_id = ? AND join_status = 'approved'
                    AND business_status = 'open' AND reservation_enabled = TRUE
                """, Long.class, regionStores.regionId());
        Map<Long, String> statuses = stores.effectiveStatuses(candidates);
        Set<String> bookableCodes = regionStores.storeIdsByCode().entrySet().stream()
                .filter(entry -> "open".equals(statuses.get(entry.getValue())))
                .map(Map.Entry::getKey).collect(Collectors.toSet());
        Set<String> reservationNos = new HashSet<>(jdbc.queryForList("SELECT reservation_no FROM reservation", String.class));
        List<DemoReservationPlanner.Reservation> visits = DemoReservationPlanner.showcaseVisits(
                data.stores(), history.plan(), properties.randomSeed(), bookableCodes, reservationNos);
        insertReservations(visits, history.customerIds(), regionStores.storeIdsByCode());
        return visits.size();
    }

    private long insertCustomer(DemoReservationPlanner.Customer c, List<DemoReservationPlanner.Reservation> mine) {
        LocalDateTime lastVisit = latest(mine, DemoReservationPlanner.Reservation::visitedAt);
        LocalDateTime lastCancel = latest(mine, DemoReservationPlanner.Reservation::canceledAt);
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO customer (type, name, phone, gender, age_group, last_visit_at, last_cancel_at, data_source)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, c.type());
            ps.setString(2, c.name());
            ps.setString(3, c.phone());
            ps.setString(4, c.gender());
            ps.setString(5, c.ageGroup());
            ps.setObject(6, lastVisit);
            ps.setObject(7, lastCancel);
            ps.setString(8, DEMO);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    private void insertReservations(List<DemoReservationPlanner.Reservation> reservations, Map<Integer, Long> customerIds,
            Map<String, Long> storeIds) {
        List<Object[]> rows = new ArrayList<>();
        for (DemoReservationPlanner.Reservation r : reservations) {
            Long storeId = storeIds.get(r.storeCode());
            if (storeId == null) {
                throw new IllegalStateException("가상 예약의 가게가 시드에 없습니다: " + r.storeCode());
            }
            rows.add(new Object[] {
                    r.reservationNo(), storeId, customerIds.get(r.customerIndex()), utc(r.startAt()), r.partySize(),
                    r.status(), r.cancelReason(), utc(r.requestedAt()), utc(r.confirmedAt()), utc(r.visitedAt()),
                    utc(r.canceledAt()), r.depositAmount(), r.visitAmount(), settlementMonth(r), DEMO});
        }
        jdbc.batchUpdate("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, cancel_reason,
                                         requested_at, confirmed_at, visited_at, canceled_at, deposit_amount, visit_amount,
                                         settlement_month, data_source)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, rows);
    }

    /**
     * 예약의 귀속 월(D26 ②, FR-STL-05, 앱의 Reservation.visit · cancel과 같은 규칙). 방문은 방문 처리 월(가상 데이터의 소개 수수료도
     * 방문 처리 월이라 수수료 정산 월과 같다), 방문 없이 취소는 예약 시작 월, 신청 · 확정은 null(읽는 쪽이 예약 시작 월로 본다).
     * 가상 데이터 계획에는 늦은 방문이 없다.
     */
    static String settlementMonth(DemoReservationPlanner.Reservation r) {
        if (r.visitedAt() != null) {
            return ServiceTime.month(r.visitedAt());
        }
        return "canceled".equals(r.status()) ? ServiceTime.month(r.startAt()) : null;
    }

    private static LocalDateTime latest(List<DemoReservationPlanner.Reservation> reservations,
            Function<DemoReservationPlanner.Reservation, Instant> at) {
        Optional<Instant> latest = reservations.stream().map(at).filter(t -> t != null).max(Comparator.naturalOrder());
        return latest.map(DemoReservationSeeder::utc).orElse(null);
    }

    /** DB의 DATETIME 칸은 UTC 시각 그대로다(JdbcTemplate은 LocalDateTime을 바꾸지 않는다). */
    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}

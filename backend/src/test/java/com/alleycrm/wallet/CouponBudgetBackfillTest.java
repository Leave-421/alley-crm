package com.alleycrm.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * D27 2단계(개발 저장소 #432): budget_counted_amount가 생기기 전에 예산을 돌려준 행사의 쿠폰 채우기.
 * 마이그레이션의 UPDATE를 준비한 행에 다시 돌려, 그때 반환이 실제로 센 금액이 복원되는지 본다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CouponBudgetBackfillTest {

    static final String MIGRATION = "db/migration/V202612021000__coupon_budget_counted_backfill.sql";
    static final String RELEASED = "2026-11-30 12:00:00";

    @Autowired
    JdbcTemplate jdbc;

    long region;
    long store;
    long customer;
    long event;

    @BeforeEach
    void seed() {
        region = insert("INSERT INTO region (name) VALUES ('권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", 'B', 'cafe', 'center', 'approved')");
        customer = insert("INSERT INTO customer (type) VALUES ('member')");
        event = insert("INSERT INTO association_coupon_event (region_id, title, benefit_type, discount_amount, total_quantity, issued_count,"
                + " eligible_store_scope, issue_start_at, issue_end_at, valid_start_at, valid_end_at, reserved_budget, budget_released_at,"
                + " confirmed_at) VALUES (" + region + ", '행사', 'fixed_discount', 3000, 10, 4, 'all', '2026-11-01 00:00:00',"
                + " '2026-11-20 00:00:00', '2026-11-01 00:00:00', '" + RELEASED + "', 30000, '" + RELEASED + "', '2026-11-01 00:00:00')");
    }

    @AfterEach
    void clean() {
        for (String t : new String[] {"visit_report", "coupon", "association_coupon_event", "reservation", "customer", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void 반환_전_방문은_할인액_반환_뒤_방문과_방문_전은_최대_할인액() throws IOException {
        long before = coupon(reservation("visited", "2026-11-28 10:00:00", "2026-11-29 10:00:00", null), "used", 2000);
        long after = coupon(reservation("visited", "2026-11-28 10:00:00", "2026-12-01 10:00:00", null), "applied", 1500);
        long notYet = coupon(reservation("confirmed", "2026-11-28 10:00:00", null, null), "applied", null);

        runBackfill();

        assertThat(counted(before)).isEqualTo(2000);
        assertThat(counted(after)).isEqualTo(3000);
        assertThat(counted(notYet)).isEqualTo(3000);
    }

    @Test
    void 적용_취소_쿠폰은_반환_뒤에_취소됐으면_최대_할인액_반환_전에_취소됐으면_세지_않음() throws IOException {
        long canceledAfter = coupon(reservation("canceled", "2026-11-29 10:00:00", null, "2026-12-01 15:00:00"), "apply_canceled", null);
        long canceledBefore = coupon(reservation("canceled", "2026-11-28 10:00:00", null, "2026-11-29 15:00:00"), "apply_canceled", null);

        runBackfill();

        assertThat(counted(canceledAfter)).isEqualTo(3000); // 반환 때는 적용 상태라 최대 할인액으로 셌다
        assertThat(counted(canceledBefore)).isNull();        // 반환 때 이미 적용 취소 → 세지 않았다
    }

    @Test
    void 늦은_방문_복원_쿠폰은_실제_할인액에_반환_때_셌으면_최대_할인액을_더한다() throws IOException {
        // 자동 취소 시각(예약일 다음 날 끝, 서울) = 11-30 00:00 서울 = 11-29 15:00 UTC < 반환(11-30 12:00) → 반환 때 세지 않음
        long lateBefore = lateVisited("2026-11-28 10:00:00", 2500);
        // 자동 취소 시각 = 12-01 00:00 서울 = 11-30 15:00 UTC > 반환 → 반환 때 최대 3,000으로 셌고, 예전 코드가 2,500을 또 잡았다
        long lateAfter = lateVisited("2026-11-29 10:00:00", 2500);

        runBackfill();

        assertThat(counted(lateBefore)).isEqualTo(2500);
        assertThat(counted(lateAfter)).isEqualTo(5500);
    }

    private long lateVisited(String startAt, int discount) {
        long r = reservation("visited", startAt, "2026-12-02 10:00:00", null);
        jdbc.update("INSERT INTO visit_report (reservation_id, customer_id, type, status, result, created_at)"
                + " VALUES (?, ?, 'not_processed', 'done', 'valid', NOW(6))", r, customer);
        return coupon(r, "applied", discount);
    }

    private void runBackfill() throws IOException {
        String sql = new ClassPathResource(MIGRATION).getContentAsString(StandardCharsets.UTF_8);
        Arrays.stream(sql.split(";"))
                .map(s -> s.lines().filter(l -> !l.trim().startsWith("--")).reduce("", (a, b) -> a + "\n" + b).trim())
                .filter(s -> s.startsWith("UPDATE"))
                .forEach(jdbc::update);
    }

    private long reservation(String status, String startAt, String visitedAt, String canceledAt) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, cancel_reason, requested_at,"
                + " visited_at, canceled_at) VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + store + ", " + customer
                + ", '" + startAt + "', 2, '" + status + "', " + ("canceled".equals(status) ? "'auto_canceled'" : "NULL")
                + ", '2026-11-27 00:00:00', " + q(visitedAt) + ", " + q(canceledAt) + ")");
    }

    private static String q(String v) {
        return v == null ? "NULL" : "'" + v + "'";
    }

    private long coupon(long reservation, String status, Integer discount) {
        long member = insert("INSERT INTO customer (type) VALUES ('member')"); // 상인회 쿠폰은 행사당 회원 한 장
        return insert("INSERT INTO coupon (customer_id, issuer_kind, association_event_id, downloaded_at, expires_at, status, reservation_id,"
                + " discount_applied) VALUES (" + member + ", 'association', " + event + ", '2026-11-10 00:00:00', '" + RELEASED + "', '"
                + status + "', " + reservation + ", " + discount + ")");
    }

    private Integer counted(long coupon) {
        return jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

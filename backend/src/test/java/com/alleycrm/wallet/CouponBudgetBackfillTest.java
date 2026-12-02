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
    void 반환_전_방문은_할인액_반환_뒤_방문과_방문_전은_최대_할인액_늦은_방문은_실제_할인액() throws IOException {
        long before = coupon(reservation("visited", "2026-11-29 10:00:00"), "used", 2000);
        long after = coupon(reservation("visited", "2026-12-01 10:00:00"), "applied", 1500);
        long notYet = coupon(reservation("confirmed", null), "applied", null);
        long lateRes = reservation("visited", "2026-12-02 10:00:00");
        long late = coupon(lateRes, "applied", 2500);
        jdbc.update("INSERT INTO visit_report (reservation_id, customer_id, type, status, result, created_at)"
                + " VALUES (?, ?, 'not_processed', 'done', 'valid', NOW(6))", lateRes, customer);
        long canceled = coupon(reservation("canceled", null), "apply_canceled", null);

        runBackfill();

        assertThat(counted(before)).isEqualTo(2000);
        assertThat(counted(after)).isEqualTo(3000);
        assertThat(counted(notYet)).isEqualTo(3000);
        assertThat(counted(late)).isEqualTo(2500);
        assertThat(counted(canceled)).isNull();
    }

    private void runBackfill() throws IOException {
        String sql = new ClassPathResource(MIGRATION).getContentAsString(StandardCharsets.UTF_8);
        Arrays.stream(sql.split(";"))
                .map(s -> s.lines().filter(l -> !l.trim().startsWith("--")).reduce("", (a, b) -> a + "\n" + b).trim())
                .filter(s -> s.startsWith("UPDATE"))
                .forEach(jdbc::update);
    }

    private long reservation(String status, String visitedAt) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, visited_at)"
                + " VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + store + ", " + customer
                + ", '2026-11-28 10:00:00', 2, '" + status + "', '2026-11-27 00:00:00', " + (visitedAt == null ? "NULL" : "'" + visitedAt + "'") + ")");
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

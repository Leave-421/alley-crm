package com.alleycrm.settlement;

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
 * D26 ②(개발 저장소 #428) 기존 행 채우기(FR-STL-05 #17): 마이그레이션의 UPDATE를 준비한 행에 다시 돌려 규칙대로 채워지는지 본다.
 * 월 경계: 11-30 밤(서울) 예약을 12-01에 방문 처리한 경우로 고른다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SettlementMonthBackfillTest {

    static final String MIGRATION = "db/migration/V202612011600__reservation_settlement_month.sql";
    static final String START = "2026-11-30 14:00:00";   // 서울 11-30 23:00
    static final String VISITED = "2026-11-30 16:00:00"; // 서울 12-01 01:00

    @Autowired
    JdbcTemplate jdbc;

    long store;
    long other;
    long customer;

    @BeforeEach
    void seed() {
        long region = insert("INSERT INTO region (name) VALUES ('권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", 'B', 'cafe', 'center', 'approved')");
        other = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", 'A', 'cafe', 'center', 'approved')");
        customer = insert("INSERT INTO customer (type) VALUES ('member')");
    }

    @AfterEach
    void clean() {
        for (String t : new String[] {"visit_report", "referral_fee", "reservation", "customer", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void FR_STL_05_17_수수료_정산_달_늦은_방문은_예약_달_그_밖의_방문은_방문_달_취소는_예약_달() throws IOException {
        long referral = reservation("visited", VISITED);
        jdbc.update("""
                INSERT INTO referral_fee (reservation_id, receiving_store_id, sender_store_id, visit_amount, coupon_discount,
                                          fee_base, fee_rate, fee_amount, coupon_cost, settlement_month)
                VALUES (?, ?, ?, 10000, 0, 10000, 0.04, 400, 0, '2026-12')
                """, referral, store, other);
        long late = reservation("visited", VISITED); // 늦은 방문: 취소 사유는 지워졌고 인정된 미처리 신고가 남아 있다
        jdbc.update("INSERT INTO visit_report (reservation_id, customer_id, type, status, result, created_at)"
                + " VALUES (?, ?, 'not_processed', 'done', 'valid', NOW(6))", late, customer);
        long normal = reservation("visited", VISITED);
        long canceled = reservation("canceled", null);
        long confirmed = reservation("confirmed", null);

        jdbc.update("UPDATE reservation SET settlement_month = NULL");
        runBackfill();

        assertThat(month(referral)).isEqualTo("2026-12"); // 수수료 정산 달이 우선
        assertThat(month(late)).isEqualTo("2026-11");     // 방문 처리는 12월이지만 늦은 방문 → 예약 달
        assertThat(month(normal)).isEqualTo("2026-12");   // 방문 처리 달(서울)
        assertThat(month(canceled)).isEqualTo("2026-11"); // 방문 없이 취소 → 예약 달
        assertThat(month(confirmed)).isNull();            // 진행 중 → 비워 두고 읽을 때 예약 달
    }

    private void runBackfill() throws IOException {
        String sql = new ClassPathResource(MIGRATION).getContentAsString(StandardCharsets.UTF_8);
        Arrays.stream(sql.split(";"))
                .map(s -> s.lines().filter(l -> !l.trim().startsWith("--")).reduce("", (a, b) -> a + "\n" + b).trim())
                .filter(s -> s.startsWith("UPDATE"))
                .forEach(jdbc::update);
    }

    private long reservation(String status, String visitedAt) {
        String cancel = "canceled".equals(status) ? "'auto_canceled'" : "NULL";
        String visited = visitedAt == null ? "NULL" : "'" + visitedAt + "'";
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, cancel_reason, requested_at, visited_at)"
                + " VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + store + ", " + customer + ", '" + START
                + "', 2, '" + status + "', " + cancel + ", '2026-11-29 00:00:00', " + visited + ")");
    }

    private String month(long reservation) {
        return jdbc.queryForObject("SELECT settlement_month FROM reservation WHERE id = ?", String.class, reservation);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

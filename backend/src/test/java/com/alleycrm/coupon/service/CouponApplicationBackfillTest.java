package com.alleycrm.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.alleycrm.TestcontainersConfiguration;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * E32 마이그레이션(V202612041800)의 표 · 제약 · 백필. 백필 INSERT 문을 마이그레이션 파일에서 그대로 읽어 준비한 행에 돌린다
 * (Flyway는 같은 버전을 다시 돌리지 않으므로, 문장 자체의 재실행 안전성을 따로 본다). C21 applied 후보 집계도 같이 비교한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class CouponApplicationBackfillTest {

    static final String MIGRATION = "db/migration/V202612041800__create_coupon_application.sql";

    /** 지금 C21 쿠폰 지표(ExtraMetricsService COUPONS)와 같은 모양, 이 가게 쿠폰만. */
    static final String CURRENT_METRICS = """
            SELECT COUNT(*) AS downloads, SUM(c.reservation_id IS NOT NULL) AS applied, SUM(c.status = 'expired') AS expired,
                   SUM(r.status = 'visited') AS applied_visited, SUM(c.status = 'used') AS used
            FROM coupon c LEFT JOIN reservation r ON r.id = c.reservation_id
            WHERE c.target_store_id = ?
            """;
    /** E32 뒤 C 후속 후보: applied만 이력이 있는 고유 쿠폰 수(EXISTS, 이력 JOIN 없음)로 바꾼다. */
    static final String HISTORY_METRICS = """
            SELECT COUNT(*) AS downloads,
                   SUM(EXISTS (SELECT 1 FROM coupon_application a WHERE a.coupon_id = c.id)) AS applied,
                   SUM(c.status = 'expired') AS expired,
                   SUM(r.status = 'visited') AS applied_visited, SUM(c.status = 'used') AS used
            FROM coupon c LEFT JOIN reservation r ON r.id = c.reservation_id
            WHERE c.target_store_id = ?
            """;

    @Autowired
    JdbcTemplate jdbc;

    long store;
    long policy;
    long customer;

    @BeforeEach
    void seed() {
        long region = insert("INSERT INTO region (name) VALUES ('백필 권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region
                + ", '백필 가게', 'cafe', 'center', 'approved')");
        policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + store + ", 'fixed_discount', 3000, 7, 50, 7, UTC_TIMESTAMP(6))");
        customer = insert("INSERT INTO customer (type) VALUES ('member')");
    }

    @Test
    void 예약에_이어진_쿠폰마다_신청_시각으로_1건을_만들고_다시_돌려도_중복이_없고_기존_행은_그대로다() throws IOException {
        long confirmed = reservation("confirmed", "2026-11-20 03:00:00.123456");
        long visited = reservation("visited", "2026-11-18 04:00:00");
        long canceled = reservation("canceled", "2026-11-19 05:00:00");
        long applied = coupon("applied", confirmed, null);
        long used = coupon("used", visited, 3000);
        long applyCanceled = coupon("apply_canceled", canceled, null);
        long unlinkedCanceled = coupon("apply_canceled", null, null); // 가게 운영 중단 · 탈퇴로 적용 취소된 미사용 쿠폰
        long downloaded = coupon("downloaded", null, null);
        long expired = coupon("expired", null, null);
        List<Map<String, Object>> couponsBefore = rows("coupon");
        List<Map<String, Object>> reservationsBefore = rows("reservation");
        Map<String, Object> metricsBefore = jdbc.queryForMap(CURRENT_METRICS, store);

        runBackfill();
        runBackfill();

        List<Map<String, Object>> history = jdbc.queryForList("""
                SELECT a.coupon_id, a.reservation_id, a.applied_at = r.requested_at AS same_time, a.released_at, a.release_reason
                FROM coupon_application a JOIN reservation r ON r.id = a.reservation_id
                WHERE r.store_id = ? ORDER BY a.coupon_id
                """, store);
        assertThat(history).extracting(h -> h.get("coupon_id")).containsExactly(applied, used, applyCanceled);
        assertThat(history).extracting(h -> h.get("reservation_id")).containsExactly(confirmed, visited, canceled);
        assertThat(history).allSatisfy(h -> {
            assertThat(((Number) h.get("same_time")).intValue()).isEqualTo(1);
            assertThat(h.get("released_at")).isNull();
            assertThat(h.get("release_reason")).isNull();
        });
        for (long c : new long[] {unlinkedCanceled, downloaded, expired}) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM coupon_application WHERE coupon_id = ?", Integer.class, c)).isZero();
        }
        // 기존 업무 행(상태 · 연결 · 할인액 · 시각 · 수정 시각 포함)은 한 칸도 바뀌지 않는다
        assertThat(rows("coupon")).isEqualTo(couponsBefore);
        assertThat(rows("reservation")).isEqualTo(reservationsBefore);
        // C21: 백필 직후 이력 기반 지표 = 지금 지표
        assertThat(jdbc.queryForMap(HISTORY_METRICS, store)).isEqualTo(metricsBefore);
    }

    @Test
    void 재적용한_쿠폰은_이력_2건이어도_applied는_고유_쿠폰_수이고_다른_지표는_중복되지_않는다() {
        long first = reservation("canceled", "2026-11-18 04:00:00");
        long second = reservation("visited", "2026-11-19 04:00:00");
        long other = reservation("confirmed", "2026-11-20 04:00:00");
        long a = coupon("applied", second, 3000); // 쿠폰 A: 예약 1 → 되돌림 → 예약 2
        history(a, first, "2026-11-18 04:00:00", "2026-11-18 06:00:00");
        history(a, second, "2026-11-19 04:00:00", null);
        long b = coupon("applied", other, null);   // 쿠폰 B: 예약 하나
        history(b, other, "2026-11-20 04:00:00", null);
        long restored = coupon("downloaded", null, null); // 되돌린 뒤 아직 다시 쓰지 않은 쿠폰
        long r3 = reservation("canceled", "2026-11-21 04:00:00");
        history(restored, r3, "2026-11-21 04:00:00", "2026-11-21 05:00:00");
        coupon("downloaded", null, null);

        Map<String, Object> m = jdbc.queryForMap(HISTORY_METRICS, store);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM coupon_application a JOIN coupon c ON c.id = a.coupon_id "
                + "WHERE c.target_store_id = ?", Integer.class, store)).isEqualTo(4);
        assertThat(((Number) m.get("downloads")).intValue()).isEqualTo(4);
        assertThat(((Number) m.get("applied")).intValue()).isEqualTo(3); // A · B · 되돌린 쿠폰
        assertThat(((Number) m.get("applied_visited")).intValue()).isEqualTo(1); // A의 지금 예약만
        // 지금 지표라면 되돌린 쿠폰의 과거 적용이 빠진다(연결 해제가 C21 반영보다 먼저 배포되면 안 되는 이유)
        assertThat(((Number) jdbc.queryForMap(CURRENT_METRICS, store).get("applied")).intValue()).isEqualTo(2);
    }

    @Test
    void 표의_키_외래_키_인덱스와_제약() {
        assertThat(jdbc.queryForList("""
                SELECT CONSTRAINT_NAME FROM information_schema.TABLE_CONSTRAINTS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'coupon_application'
                """, String.class)).contains("PRIMARY", "uk_coupon_application_coupon_reservation",
                "fk_coupon_application_coupon", "fk_coupon_application_reservation", "ck_coupon_application_release");
        assertThat(jdbc.queryForList("""
                SELECT DISTINCT INDEX_NAME FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'coupon_application'
                """, String.class)).contains("uk_coupon_application_coupon_reservation", "ix_coupon_application_reservation");

        long r = reservation("confirmed", "2026-11-20 03:00:00");
        long c = coupon("applied", r, null);
        history(c, r, "2026-11-20 03:00:00", null);
        assertThatThrownBy(() -> history(c, r, "2026-11-20 03:00:00", null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at) "
                + "VALUES (?, ?, NOW(6))", c, 999_999_999L)).isInstanceOf(DataIntegrityViolationException.class);
        long r2 = reservation("canceled", "2026-11-20 03:00:00");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at, released_at) "
                + "VALUES (?, ?, NOW(6), NOW(6))", c, r2)).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_coupon_application_release"); // 해제 시각만 있고 사유가 없음
        // 이력이 남은 쿠폰 · 예약은 지울 수 없다(이력 보존, 시드 초기화는 외래 키 순서로 이력부터 지운다)
        assertThatThrownBy(() -> jdbc.update("DELETE FROM coupon WHERE id = ?", c)).isInstanceOf(DataIntegrityViolationException.class);
    }

    private void runBackfill() throws IOException {
        String sql = new ClassPathResource(MIGRATION).getContentAsString(StandardCharsets.UTF_8);
        List<String> inserts = Arrays.stream(sql.split(";"))
                .map(s -> s.lines().filter(l -> !l.trim().startsWith("--")).reduce("", (x, y) -> x + "\n" + y).trim())
                .filter(s -> s.startsWith("INSERT INTO coupon_application"))
                .toList();
        assertThat(inserts).hasSize(1);
        jdbc.update(inserts.get(0));
    }

    private List<Map<String, Object>> rows(String table) {
        String where = "coupon".equals(table) ? "target_store_id = " + store : "store_id = " + store;
        return jdbc.queryForList("SELECT * FROM " + table + " WHERE " + where + " ORDER BY id");
    }

    private long reservation(String status, String requestedAt) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at) "
                + "VALUES ('" + UUID.randomUUID().toString().substring(0, 12) + "', " + store + ", " + customer
                + ", '2026-11-25 09:00:00', 2, '" + status + "', '" + requestedAt + "')");
    }

    private long coupon(String status, Long reservation, Integer discount) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status,
                                    reservation_id, discount_applied)
                VALUES (?, ?, ?, '2026-11-15 00:00:00', '2026-11-22 00:00:00', ?, ?, ?)
                """, customer, policy, store, status, reservation, discount);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void history(long coupon, long reservation, String appliedAt, String releasedAt) {
        jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at, released_at, release_reason) "
                + "VALUES (?, ?, ?, ?, ?)", coupon, reservation, appliedAt, releasedAt, releasedAt == null ? null : "restored");
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

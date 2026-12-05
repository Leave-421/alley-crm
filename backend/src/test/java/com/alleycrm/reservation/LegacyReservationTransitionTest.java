package com.alleycrm.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.time.AppClock;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** D28 옛 신청 · 변경 대기 전환({@link LegacyReservationTransition}). 정원 1, 인원당 예약금 10,000원. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class LegacyReservationTransitionTest {

    /** 2026-11-27 10:00 Asia/Seoul */
    static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");
    static final String PHONE = "01012345678";

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    LegacyReservationTransition transition;

    long store;
    long guest;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        long region = insert("INSERT INTO region (name) VALUES ('전환 권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, capacity_per_slot)"
                + " VALUES (" + region + ", 'A', 'cafe', 'center', 'approved', '10:00', '22:00', 1)");
        guest = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '비회원', '" + PHONE + "')");
    }

    @AfterEach
    void clean() {
        clock.reset();
        jdbc.update("DELETE FROM notification");
        for (String t : new String[] {"coupon_application", "coupon", "coupon_policy", "wallet_tx", "reservation", "customer", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void 자리가_있으면_확정_없으면_가게_측_취소와_환불_변경_대기는_버리고_두_번째는_아무것도_안_한다() {
        // 같은 슬롯(정원 1)에 신청 두 건: 먼저 신청한 쪽만 확정
        long first = reservation("2026-11-29 09:00:00", "requested", "2026-11-20 00:00:00", null);
        long second = reservation("2026-11-29 09:00:00", "requested", "2026-11-21 00:00:00", null);
        jdbc.update("INSERT INTO wallet_tx (guest_phone, type, amount, reservation_id) VALUES (?, 'deposit_paid', -20000, ?)",
                PHONE, second);
        // 옛 변경 대기: 확정 → 신청(바꿀 값 대기), 그리고 확정인데 대기 값만 남은 행
        long changeRequested = reservation("2026-11-30 09:00:00", "requested", "2026-11-19 00:00:00", "2026-11-30 10:00:00");
        long confirmedWithPending = reservation("2026-12-01 09:00:00", "confirmed", "2026-11-19 00:00:00", "2026-12-01 10:00:00");

        LegacyReservationTransition.Result result = transition.run();

        assertThat(result).isEqualTo(new LegacyReservationTransition.Result(2, 1, 1));
        assertThat(row(first).get("status")).isEqualTo("confirmed");
        assertThat(row(first).get("confirmed_at")).isNotNull();
        Map<String, Object> canceled = row(second);
        assertThat(canceled.get("status")).isEqualTo("canceled");
        assertThat(canceled.get("cancel_reason")).isEqualTo("store_rejected");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM wallet_tx WHERE reservation_id = ?",
                Long.class, second)).isZero(); // 100% 환불
        for (long id : new long[] {changeRequested, confirmedWithPending}) {
            Map<String, Object> row = row(id);
            assertThat(row.get("status")).isEqualTo("confirmed");
            assertThat(row.get("pending_start_at")).isNull();
            assertThat(row.get("pending_party_size")).isNull();
            assertThat(row.get("start_at").toString()).endsWith("T09:00");
        }
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM reservation WHERE status = 'requested' OR pending_start_at IS NOT NULL
                """, Integer.class)).isZero();

        assertThat(transition.run()).isEqualTo(new LegacyReservationTransition.Result(0, 0, 0));
    }

    @Test
    void FR_RSV_02_3_자리가_없어_가게_측_취소된_옛_신청의_쿠폰은_되돌리고_신청_이력은_남는다() {
        reservation("2026-11-29 09:00:00", "requested", "2026-11-20 00:00:00", null);
        long rejected = reservation("2026-11-29 09:00:00", "requested", "2026-11-21 00:00:00", null);
        long policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, total_quantity, issued_count, confirmed_at)"
                + " VALUES (" + store + ", 'fixed_discount', 3000, 10, 1, NOW(6))");
        long coupon = insert("INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status, reservation_id)"
                + " VALUES (" + guest + ", " + policy + ", " + store + ", NOW(6), NOW(6) + INTERVAL 30 DAY, 'applied', " + rejected + ")");

        transition.run();

        assertThat(row(rejected).get("status")).isEqualTo("canceled");
        assertThat(row(rejected).get("requested_at")).isNotNull(); // 신청 이력은 지우지 않는다
        // 12-04 최종 계약 6장(D30 #491): 옛 신청 전환의 자리 없음도 가게 측 취소라 기한 안의 쿠폰은 되돌린다(예전: 적용 취소)
        assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon)).isEqualTo("downloaded");
        assertThat(jdbc.queryForObject("SELECT reservation_id FROM coupon WHERE id = ?", Long.class, coupon)).isNull();
        // 백필에 없던 연결이라 해제 때 적용 이력을 만들고 해제 시각을 남긴다(E32)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM coupon_application WHERE coupon_id = ? AND reservation_id = ? AND released_at IS NOT NULL",
                Integer.class, coupon, rejected)).isEqualTo(1);
    }

    private long reservation(String startUtc, String status, String requestedUtc, String pendingUtc) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at,"
                + " deposit_amount, pending_start_at, pending_party_size) VALUES ('"
                + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + store + ", " + guest + ", '" + startUtc + "', 2, '"
                + status + "', '" + requestedUtc + "', 20000, " + (pendingUtc == null ? "NULL, NULL" : "'" + pendingUtc + "', 3") + ")");
    }

    private Map<String, Object> row(long id) {
        return jdbc.queryForMap("SELECT * FROM reservation WHERE id = ?", id);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

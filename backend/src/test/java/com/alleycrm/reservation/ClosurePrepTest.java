package com.alleycrm.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.reservation.request.StoreSlotReader;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** D30 준비: 공통 가용성 판단 · 그 시각 휴업 여부 · 휴업과 겹치는 확정 예약. 휴업 일정(C26) 전의 지금 동작을 고정한다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ClosurePrepTest {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StoreSlotReader slots;
    @Autowired
    StoreClosureHistory closures;
    @Autowired
    ClosureConflictReader conflicts;

    long store;
    long other;
    long guest;

    @BeforeEach
    void seed() {
        long region = insert("INSERT INTO region (name) VALUES ('휴업 권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time) VALUES ("
                + region + ", 'A', 'cafe', 'center', 'approved', '10:00', '22:00')");
        other = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time) VALUES ("
                + region + ", 'B', 'cafe', 'center', 'approved', '10:00', '22:00')");
        guest = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '비회원', '01000000000')");
    }

    @AfterEach
    void clean() {
        for (String t : new String[] {"reservation", "customer", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void 영업_중_예약_받기_켜짐_탈퇴_신청_아님일_때만_받는다() {
        LocalDate day = LocalDate.of(2026, 12, 6);
        assertThat(slots.acceptsOn(slots.read(store).orElseThrow(), day.minusDays(1), day)).isTrue();

        jdbc.update("UPDATE store SET business_status = 'paused' WHERE id = ?", store);
        assertThat(slots.acceptsOn(slots.read(store).orElseThrow(), day.minusDays(1), day)).isFalse();

        jdbc.update("UPDATE store SET business_status = 'open', reservation_enabled = FALSE WHERE id = ?", store);
        assertThat(slots.acceptsOn(slots.read(store).orElseThrow(), day.minusDays(1), day)).isFalse();

        jdbc.update("UPDATE store SET reservation_enabled = TRUE, join_status = 'withdraw_requested' WHERE id = ?", store);
        assertThat(slots.acceptsOn(slots.read(store).orElseThrow(), day.minusDays(1), day)).isFalse();
    }

    @Test
    void 그_시각_전에_닫혀_지금도_닫혀_있으면_휴업으로_본다_다시_열었으면_알_수_없다() {
        Instant start = Instant.parse("2026-12-06T03:00:00Z");
        assertThat(closures.wasClosedAt(store, start)).isFalse();

        jdbc.update("UPDATE store SET business_status = 'paused', business_status_changed_at = '2026-12-05 15:00:00' WHERE id = ?", store);
        assertThat(closures.wasClosedAt(store, start)).isTrue();
        assertThat(closures.wasClosedAt(store, Instant.parse("2026-12-05T14:00:00Z"))).isFalse(); // 닫기 전 시각

        jdbc.update("UPDATE store SET business_status = 'closed', business_status_changed_at = NULL WHERE id = ?", store);
        assertThat(closures.wasClosedAt(store, start)).isTrue(); // 바뀐 시각 없는 기존 행

        // 지금 한계: 예약 시각 뒤에 다시 열면 그때 닫혀 있었는지 알 수 없다(C26 이력으로 풀 예정)
        jdbc.update("UPDATE store SET business_status = 'open', business_status_changed_at = '2026-12-06 15:00:00' WHERE id = ?", store);
        assertThat(closures.wasClosedAt(store, start)).isFalse();
        assertThat(closures.wasClosedAt(other, start)).isFalse();
    }

    @Test
    void 휴업과_겹치는_확정_예약만_시작_시각_순으로_돌려준다() {
        reservation(store, "2026-12-05 14:59:00", "confirmed"); // 12-05 23:59 서울, 시작일 전
        long first = reservation(store, "2026-12-05 15:00:00", "confirmed"); // 12-06 00:00 서울
        long later = reservation(store, "2026-12-20 03:00:00", "confirmed");
        long eighth = reservation(store, "2026-12-08 14:00:00", "confirmed"); // 12-08 23:00 서울
        reservation(store, "2026-12-08 15:00:00", "confirmed"); // 12-09 00:00 서울, 끝 제외
        reservation(store, "2026-12-07 03:00:00", "canceled");
        reservation(other, "2026-12-07 03:00:00", "confirmed");

        assertThat(conflicts.confirmedBetween(store, LocalDate.of(2026, 12, 6), LocalDate.of(2026, 12, 9)))
                .extracting(ClosureConflictReader.Conflict::reservationId).containsExactly(first, eighth);
        assertThat(conflicts.confirmedBetween(store, LocalDate.of(2026, 12, 6), null))
                .extracting(ClosureConflictReader.Conflict::reservationId).hasSize(4).startsWith(first).endsWith(later);
        ClosureConflictReader.Conflict c = conflicts.confirmedBetween(store, LocalDate.of(2026, 12, 6), LocalDate.of(2026, 12, 7)).get(0);
        assertThat(c.startAt()).isEqualTo(Instant.parse("2026-12-05T15:00:00Z"));
        assertThat(c.partySize()).isEqualTo(2);
    }

    private long reservation(long storeId, String startUtc, String status) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at"
                + ("canceled".equals(status) ? ", cancel_reason, canceled_at" : "") + ") VALUES ('"
                + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + storeId + ", " + guest + ", '" + startUtc + "', 2, '"
                + status + "', '2026-12-01 00:00:00'" + ("canceled".equals(status) ? ", 'customer', '2026-12-02 00:00:00'" : "") + ")");
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

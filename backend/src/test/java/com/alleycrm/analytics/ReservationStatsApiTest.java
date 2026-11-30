package com.alleycrm.analytics;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

/** 사장님 예약 · 취소 분석 (O-14, FR-ANL-06 · 07, #394). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ReservationStatsApiTest {

    static final String PASSWORD = "password1";
    static final String URL = "/api/v1/owner/reservation-stats";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AccountService accountService;
    @Autowired
    AppClock clock;

    long regionId;
    long storeA;
    long storeB;
    String owner;
    String association;
    final List<Long> customers = new ArrayList<>();
    int seq;

    @BeforeEach
    void seed() {
        clock.setTo(Instant.parse("2026-11-28T01:00:00Z")); // 2026-11-28(토) 10:00 KST
        jdbc.update("INSERT INTO region (name) VALUES ('예약 분석 권역')");
        regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        storeA = store("예약 분석 A");
        storeB = store("예약 분석 B");
        owner = "rsowner" + System.nanoTime();
        accountService.createOwner(storeA, owner, PASSWORD);
        association = "rsassoc" + System.nanoTime();
        accountService.createAssociation(regionId, association, PASSWORD);
    }

    @AfterEach
    void clean() {
        clock.reset();
        jdbc.update("DELETE r FROM reservation r JOIN store s ON s.id = r.store_id WHERE s.region_id = ?", regionId);
        for (long c : customers) {
            jdbc.update("DELETE FROM customer WHERE id = ?", c);
        }
        jdbc.update("DELETE FROM account WHERE login_id LIKE 'rs%'");
        jdbc.update("DELETE FROM store WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM region WHERE id = ?", regionId);
    }

    @Test
    void 이번_주는_월요일부터_이번_달은_1일부터_운영_시간대_날짜로_센다() throws Exception {
        long c = customer();
        reservation(storeA, c, kst("2026-10-31T23:59"), "visited", null); // 두 기간 밖(바로 앞 달)
        reservation(storeA, customer(), kst("2026-11-01T00:00"), "canceled", "store_rejected"); // 달 첫 순간
        reservation(storeA, customer(), kst("2026-11-22T23:59"), "canceled", "customer_canceled"); // 주 바로 앞(일요일)
        reservation(storeA, c, kst("2026-11-23T00:00"), "visited", null); // 주 첫 순간(월요일)
        reservation(storeA, customer(), kst("2026-11-25T12:00"), "canceled", "auto_canceled");
        reservation(storeA, customer(), kst("2026-11-29T23:30"), "confirmed", null); // 주 마지막 날: 예약 수에만
        reservation(storeA, customer(), kst("2026-11-30T23:30"), "confirmed", null); // 달 마지막 날, 주 밖
        reservation(storeB, customer(), kst("2026-11-24T12:00"), "visited", null); // 다른 가게

        mvc.perform(get(URL).param("period", "week").session(login(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.period").value("week"))
                .andExpect(jsonPath("$.from").value("2026-11-23"))
                .andExpect(jsonPath("$.to").value("2026-11-29"))
                .andExpect(jsonPath("$.reservations.total").value(3))
                .andExpect(jsonPath("$.reservations.visited").value(1))
                .andExpect(jsonPath("$.reservations.canceled").value(1))
                .andExpect(jsonPath("$.reservations.cancelRate").value(0.5))
                .andExpect(jsonPath("$.reservations.canceledByReason.autoCanceled").value(1))
                .andExpect(jsonPath("$.reservations.canceledByReason.customerCanceled").value(0))
                .andExpect(jsonPath("$.reservations.cancelRateByReason.autoCanceled").value(0.5))
                .andExpect(jsonPath("$.reservations.belowMinimum").value(false));

        // 기본은 이번 달
        mvc.perform(get(URL).session(login(owner)))
                .andExpect(jsonPath("$.period").value("month"))
                .andExpect(jsonPath("$.from").value("2026-11-01"))
                .andExpect(jsonPath("$.to").value("2026-11-30"))
                .andExpect(jsonPath("$.reservations.total").value(6))
                .andExpect(jsonPath("$.reservations.visited").value(1))
                .andExpect(jsonPath("$.reservations.canceled").value(3))
                .andExpect(jsonPath("$.reservations.cancelRate").value(0.75))
                .andExpect(jsonPath("$.reservations.canceledByReason.customerCanceled").value(1))
                .andExpect(jsonPath("$.reservations.canceledByReason.storeRejected").value(1))
                .andExpect(jsonPath("$.reservations.canceledByReason.autoCanceled").value(1))
                .andExpect(jsonPath("$.reservations.cancelRateByReason.storeRejected").value(0.25))
                // 재방문율은 기간과 관계없는 전체 기간 값(10/31 · 11/23 방문한 손님 1명 → 5명 미만으로 숨김)
                .andExpect(jsonPath("$.revisitDays").value(60))
                .andExpect(jsonPath("$.revisit.belowMinimum").value(true))
                .andExpect(jsonPath("$.revisit.rate").doesNotExist());
    }

    @Test
    void 사장님만_보고_기간_값이_틀리면_400() throws Exception {
        mvc.perform(get(URL).param("period", "year").session(login(owner))).andExpect(status().isBadRequest());
        mvc.perform(get(URL).session(login(association))).andExpect(status().isForbidden());
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
    }

    private static LocalDateTime kst(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(java.time.ZoneId.of("Asia/Seoul"))
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    private long customer() {
        jdbc.update("INSERT INTO customer (type, name, phone) VALUES ('guest', '분석손님', ?)",
                "010" + (System.nanoTime() % 100_000_000L));
        long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        customers.add(id);
        return id;
    }

    private void reservation(long storeId, long customerId, LocalDateTime start, String status, String cancelReason) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, cancel_reason,
                                         requested_at, visited_at)
                VALUES (?, ?, ?, ?, 2, ?, ?, ?, ?)
                """, "R" + (System.nanoTime() % 100_000_000L) + "-" + (seq++), storeId, customerId, start, status,
                cancelReason, start.minusDays(1), "visited".equals(status) ? start.plusHours(1) : null);
    }

    private long store(String name) {
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, capacity_per_slot)
                VALUES (?, ?, 'cafe', 'center', 'approved', '10:00', '22:00', 5)
                """, regionId, name);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }
}

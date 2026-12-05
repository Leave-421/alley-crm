package com.alleycrm.coupon.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * 가게 쿠폰 행사 중단(FR-CPN-11 #1 · #4, E11 #23 · E14 #45, CONTRACTS_API 3.2 · 3.4 · 3.5). 중단은 새 발급만 멈추고
 * 이미 받은 · 적용된 쿠폰은 자기 기한까지 그대로다. 가게 휴업(FR-CPN-07 #4)은 받은 쿠폰도 적용 취소해 둘이 다르다.
 * 중단 · 발급 · 예약 신청 · 영업 상태 변경은 모두 실제 API로 부른다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class CouponEventStopTest {

    private static final String PASSWORD = "password1";
    /** 2026-11-27 10:00 Asia/Seoul */
    private static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    /** 2026-11-28 18:00 Asia/Seoul */
    private static final String START = "2026-11-28T09:00:00Z";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AccountService accounts;

    @Autowired
    AppClock clock;

    long region;
    long store;
    long event;
    long customerId;
    MockHttpSession owner;
    MockHttpSession member;

    @BeforeEach
    void seed() throws Exception {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('쿠폰 행사 중단 권역')");
        store = insert("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time,
                                   capacity_per_slot, booking_window_days)
                VALUES (%d, '중단 가게', 'cafe', 'center', 'approved', '10:00', '22:00', 5, 7)
                """.formatted(region));
        event = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + store + ", 'fixed_discount', 3000, 7, 10, 0, UTC_TIMESTAMP(6))");
        String ownerLogin = "es" + System.nanoTime();
        accounts.createOwner(store, ownerLogin, PASSWORD);
        owner = login(ownerLogin);
        String memberLogin = "es" + System.nanoTime();
        long accountId = accounts.signupCustomer(memberLogin, PASSWORD, "회원", null, null).id();
        customerId = jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, accountId);
        member = login(memberLogin);
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void 행사를_중단하면_새_발급은_거절되고_받은_쿠폰과_적용된_쿠폰은_그대로_FR_CPN_11_1() throws Exception {
        long downloaded = coupon("downloaded", null);
        long applied = coupon("applied", reservation("confirmed"));

        stop().andExpect(status().isOk());

        mvc.perform(post("/api/v1/coupons").session(member).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"storeId\":\"" + store + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
        assertThat(statusOf(applied)).isEqualTo("applied");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM coupon WHERE customer_id = ?", Integer.class, customerId))
                .isEqualTo(2);
        mvc.perform(get("/api/v1/coupon-offers/" + store).session(member))
                .andExpect(jsonPath("$.event").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.downloadStatus").value("unavailable"))
                .andExpect(jsonPath("$.myCoupons.length()").value(2));
    }

    @Test
    void 중단_전에_받은_기한_안_쿠폰은_중단_뒤에도_예약에_적용된다_FR_CPN_11_4() throws Exception {
        long coupon = coupon("downloaded", null);
        stop().andExpect(status().isOk());

        mvc.perform(post("/api/v1/reservations").session(member).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"storeId":"%d","startAt":"%s","partySize":2,"shareConsent":true,"couponId":"%d"}
                                """.formatted(store, START, coupon)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.coupon.couponId").value(String.valueOf(coupon)));

        assertThat(statusOf(coupon)).isEqualTo("applied");
        assertThat(jdbc.queryForObject("SELECT reservation_id FROM coupon WHERE id = ?", Long.class, coupon)).isNotNull();
    }

    @Test
    void 행사_중단과_가게_휴업은_받은_쿠폰을_그대로_두고_운영_중단은_미예약_쿠폰만_적용_취소한다_FR_CPN_11_1_FR_CPN_07_4_7() throws Exception {
        long downloaded = coupon("downloaded", null);
        long applied = coupon("applied", reservation("confirmed"));

        stop().andExpect(status().isOk());
        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
        assertThat(statusOf(applied)).isEqualTo("applied");

        // 휴업은 쿠폰을 일괄 취소하지 않는다(E28 #492). 휴업은 휴업 일정으로만 정하므로(C26, 상태 API의 새 휴업은 409) 오늘 시작한 일정을 둔다
        pauseFromToday();
        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
        assertThat(statusOf(applied)).isEqualTo("applied");

        // 운영 중단은 예약에 이어지지 않은 쿠폰만 적용 취소하고 확정 예약의 적용 쿠폰은 둔다(FR-CPN-07 #4 · #8)
        changeStatus("closed").andExpect(status().isOk());
        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
        assertThat(statusOf(applied)).isEqualTo("applied");
    }

    /** 오늘(KST) 시작한 휴업 일정: 저장값은 open이고 실제 상태는 휴업(C26) */
    private void pauseFromToday() {
        jdbc.update("UPDATE store SET closure_start_date = ? WHERE id = ?",
                java.time.LocalDate.ofInstant(NOW, java.time.ZoneId.of("Asia/Seoul")), store);
    }

    private ResultActions changeStatus(String businessStatus) throws Exception {
        return mvc.perform(put("/api/v1/owner/store/status").session(owner).with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessStatus\":\"" + businessStatus + "\",\"reservationEnabled\":true}"));
    }

    // ---- 준비 ----

    private ResultActions stop() throws Exception {
        return mvc.perform(post("/api/v1/coupon-events/" + event + "/stop").session(owner).with(TestCsrf.csrf(mvc)));
    }

    private long reservation(String status) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, ?)
                """, "R" + UUID.randomUUID().toString().substring(0, 12), store, customerId,
                NOW_UTC.plusHours(5), status, NOW_UTC.minusDays(1));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 이 회원이 하루 전에 받은 쿠폰(만료 시각은 다운로드 + 7 × 24시간). */
    private long coupon(String status, Long reservationId) {
        LocalDateTime downloadedAt = NOW_UTC.minusDays(1);
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status,
                                    reservation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, customerId, event, store, downloadedAt, downloadedAt.plusDays(7), status, reservationId);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private String statusOf(long coupon) {
        return jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon);
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

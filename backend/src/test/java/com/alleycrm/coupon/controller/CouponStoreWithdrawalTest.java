package com.alleycrm.coupon.controller;

import static org.assertj.core.api.Assertions.assertThat;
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
 * 가게 탈퇴 → 그 가게 미사용 가게 쿠폰 적용 취소(FR-CPN-07 #4, E14 #45, CONTRACTS_API 3.6). 탈퇴는 C7의 실제 경로
 * (사장님 신청 {@code POST /api/v1/owner/store/withdrawal} → 상인회 처리 {@code POST /api/v1/store-joins/{id}/withdraw},
 * {@code StoreJoinService.withdraw})로 부르고, 미정산 확인 같은 선행 조건을 건너뛰지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class CouponStoreWithdrawalTest {

    private static final String PASSWORD = "password1";
    /** 2026-12-01 10:00 Asia/Seoul */
    private static final Instant NOW = Instant.parse("2026-12-01T01:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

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
    long otherStore;
    long event;
    long otherEvent;
    long customer;
    MockHttpSession owner;
    MockHttpSession association;

    @BeforeEach
    void seed() throws Exception {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('쿠폰 탈퇴 권역')");
        store = store("탈퇴 가게");
        otherStore = store("다른 가게");
        event = event(store);
        otherEvent = event(otherStore);
        customer = insert("INSERT INTO customer (type) VALUES ('member')");
        String ownerLogin = "cw" + System.nanoTime();
        accounts.createOwner(store, ownerLogin, PASSWORD);
        owner = login(ownerLogin);
        String associationLogin = "cw" + System.nanoTime();
        accounts.createAssociation(region, associationLogin, PASSWORD);
        association = login(associationLogin);
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void 탈퇴_처리하면_그_가게의_다운로드됨과_예약에_적용됨_쿠폰은_적용_취소되고_사용_완료와_다른_가게_쿠폰은_그대로_FR_CPN_07_4()
            throws Exception {
        long downloaded = coupon(event, store, "downloaded", null);
        long applied = coupon(event, store, "applied", reservation(store, "confirmed"));
        long used = coupon(event, store, "used", reservation(store, "visited"));
        long otherDownloaded = coupon(otherEvent, otherStore, "downloaded", null);
        long otherApplied = coupon(otherEvent, otherStore, "applied", reservation(otherStore, "confirmed"));

        requestWithdrawal().andExpect(status().isOk());
        withdraw().andExpect(status().isOk()).andExpect(jsonPath("$.joinStatus").value("withdrawn"));

        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
        assertThat(statusOf(applied)).isEqualTo("apply_canceled");
        assertThat(statusOf(used)).isEqualTo("used");
        assertThat(statusOf(otherDownloaded)).isEqualTo("downloaded");
        assertThat(statusOf(otherApplied)).isEqualTo("applied");
    }

    @Test
    void 탈퇴_신청만_했거나_처리가_거절되면_쿠폰은_그대로() throws Exception {
        long downloaded = coupon(event, store, "downloaded", null);
        long applied = coupon(event, store, "applied", reservation(store, "confirmed"));

        withdraw().andExpect(status().isConflict()); // 신청 전이라 처리할 수 없다
        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
        assertThat(statusOf(applied)).isEqualTo("applied");

        requestWithdrawal().andExpect(status().isOk()); // 신청만으로는 처리 전까지 그대로 운영된다(FR-STO-03 #3)
        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
        assertThat(statusOf(applied)).isEqualTo("applied");
    }

    // ---- 준비 ----

    private ResultActions requestWithdrawal() throws Exception {
        return mvc.perform(post("/api/v1/owner/store/withdrawal").session(owner).with(TestCsrf.csrf(mvc)));
    }

    private ResultActions withdraw() throws Exception {
        return mvc.perform(post("/api/v1/store-joins/{id}/withdraw", store).session(association).with(TestCsrf.csrf(mvc)));
    }

    private long store(String name) {
        return insert("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, closed_days)
                VALUES (%d, '%s', 'cafe', 'center', 'approved', '10:00', '22:00', '')
                """.formatted(region, name));
    }

    /** 확정된 정액 할인 3,000원 행사(쿠폰 기간 7일). */
    private long event(long storeId) {
        return insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + storeId + ", 'fixed_discount', 3000, 7, 10, 0, UTC_TIMESTAMP(6))");
    }

    private long reservation(long storeId, String status) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, ?)
                """, "R" + UUID.randomUUID().toString().substring(0, 12), storeId, customer,
                NOW_UTC.plusHours(5), status, NOW_UTC.minusDays(1));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 하루 전에 받은 쿠폰(만료 시각은 다운로드 + 7 × 24시간). */
    private long coupon(long eventId, long storeId, String status, Long reservationId) {
        LocalDateTime downloadedAt = NOW_UTC.minusDays(1);
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status,
                                    reservation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, customer, eventId, storeId, downloadedAt, downloadedAt.plusDays(7), status, reservationId);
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

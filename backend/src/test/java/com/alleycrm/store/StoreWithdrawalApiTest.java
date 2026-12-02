package com.alleycrm.store;

import static org.assertj.core.api.Assertions.assertThat;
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
import java.util.List;
import org.hamcrest.Matchers;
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

/** C7 가게 탈퇴: 사장님 신청 → 상인회가 남은 예약 · 정산 확정을 확인하고 처리 (FR-STO-03, #401). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class StoreWithdrawalApiTest {

    static final String PASSWORD = "password1";
    /** 2026-12-01(화) 09:00 KST */
    static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    static final String WEDNESDAY = "2026-12-02";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AccountService accountService;
    @Autowired
    AppClock clock;

    long regionId;
    long otherRegionId;
    long storeId;
    long senderStoreId;
    long customerId;
    String ownerLogin;
    String associationLogin;
    String otherAssociationLogin;
    String customerLogin;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        jdbc.update("INSERT INTO region (name) VALUES ('탈퇴 테스트 권역')");
        regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("INSERT INTO region (name) VALUES ('탈퇴 테스트 다른 권역')");
        otherRegionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        storeId = store("approved");
        senderStoreId = store("approved");
        ownerLogin = "wdowner" + System.nanoTime();
        accountService.createOwner(storeId, ownerLogin, PASSWORD);
        associationLogin = "wdassoc" + System.nanoTime();
        accountService.createAssociation(regionId, associationLogin, PASSWORD);
        otherAssociationLogin = "wdassoc" + System.nanoTime();
        accountService.createAssociation(otherRegionId, otherAssociationLogin, PASSWORD);
        customerLogin = "wdcustomer" + System.nanoTime();
        long accountId = accountService.signupCustomer(customerLogin, PASSWORD, "회원", null, null).id();
        customerId = jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, accountId);
    }

    @AfterEach
    void clean() {
        clock.reset();
        jdbc.update("DELETE FROM referral_fee WHERE receiving_store_id = ?", storeId);
        jdbc.update("DELETE FROM settlement WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM coupon WHERE target_store_id = ?", storeId);
        jdbc.update("DELETE FROM coupon_policy WHERE store_id = ?", storeId);
        jdbc.update("DELETE FROM reservation WHERE store_id = ?", storeId);
        jdbc.update("DELETE FROM customer WHERE id = ?", customerId);
        jdbc.update("DELETE FROM account WHERE login_id LIKE 'wd%'");
        jdbc.update("DELETE FROM store WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM region WHERE id IN (?, ?)", regionId, otherRegionId);
    }

    @Test
    void FR_STO_03_3_탈퇴를_신청해도_처리_전까지_가게는_그대로_운영된다() throws Exception {
        requestWithdrawal(login(ownerLogin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.joinStatus").value("withdraw_requested"))
                .andExpect(jsonPath("$.withdrawRequestedAt").value(Matchers.startsWith("2026-12-01T00:00:")));

        mvc.perform(get("/api/v1/owner/store").session(login(ownerLogin))).andExpect(status().isOk());
        stores().andExpect(jsonPath("$.items[*].id").value(Matchers.hasItem(String.valueOf(storeId))));
        // 탈퇴 신청 뒤에는 새 예약만 받지 않는다(#329 협의, D25). 가게는 아직 탈퇴 상태가 아니다(#3)
        slots().andExpect(status().isOk()).andExpect(jsonPath("$.acceptingReservations").value(false));
        mvc.perform(get("/api/v1/store-joins").param("status", "withdraw_requested").session(login(associationLogin)))
                .andExpect(jsonPath("$.items[*].storeId").value(Matchers.contains(String.valueOf(storeId))))
                .andExpect(jsonPath("$.items[0].withdrawRequestedAt").value(Matchers.startsWith("2026-12-01T00:00:")));
    }

    @Test
    void 탈퇴_화면은_남은_예약_수와_예약이_있는_달별_수수료_확정_여부를_본다_O_16_A_09() throws Exception {
        referralFee("2026-10");
        referralFee("2026-11");
        referralFee("2026-11");
        reservation("canceled", "2026-09-15T03:00:00Z");  // 수수료 없는 달도 0원으로 보인다
        reservation("requested", "2026-12-02T03:00:00Z"); // 남은 예약
        reservation("confirmed", "2026-12-03T03:00:00Z");
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-10', 'confirmed', ?)",
                regionId, utc(NOW));
        jdbc.update("INSERT INTO settlement (region_id, month, status) VALUES (?, '2026-11', 'aggregated')", regionId);

        for (var request : List.of(get("/api/v1/owner/store/withdrawal/fees").session(login(ownerLogin)),
                get("/api/v1/store-joins/{id}/fees", storeId).session(login(associationLogin)))) {
            mvc.perform(request)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.openReservationCount").value(2))
                    .andExpect(jsonPath("$.items.length()").value(4))
                    .andExpect(jsonPath("$.items[0].month").value("2026-09"))
                    .andExpect(jsonPath("$.items[0].fee").value(0))
                    .andExpect(jsonPath("$.items[0].confirmed").value(false))
                    .andExpect(jsonPath("$.items[1].month").value("2026-10"))
                    .andExpect(jsonPath("$.items[1].fee").value(1500))
                    .andExpect(jsonPath("$.items[1].confirmed").value(true))
                    .andExpect(jsonPath("$.items[2].month").value("2026-11"))
                    .andExpect(jsonPath("$.items[2].fee").value(3000))
                    .andExpect(jsonPath("$.items[2].confirmed").value(false))
                    .andExpect(jsonPath("$.items[3].month").value("2026-12"))
                    .andExpect(jsonPath("$.items[3].fee").value(0));
        }
        // 예약이 없는 가게는 남은 예약 0, 빈 목록
        mvc.perform(get("/api/v1/store-joins/{id}/fees", senderStoreId).session(login(associationLogin)))
                .andExpect(jsonPath("$.openReservationCount").value(0))
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void 달별_수수료는_내_가게와_내_권역만_본다() throws Exception {
        mvc.perform(get("/api/v1/store-joins/{id}/fees", storeId).session(login(otherAssociationLogin)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/store-joins/{id}/fees", storeId).session(login(ownerLogin))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/owner/store/withdrawal/fees").session(login(customerLogin))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/owner/store/withdrawal/fees")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/store-joins/{id}/fees", storeId)).andExpect(status().isUnauthorized());
    }

    @Test
    void FR_STO_03_1_신청은_받고_남은_예약이나_확정_안_된_달이_있으면_최종_처리를_거절() throws Exception {
        referralFee("2026-11");
        reservation("canceled", "2026-10-15T03:00:00Z"); // 수수료 없는 달
        long open = reservation("confirmed", "2026-12-02T03:00:00Z");

        // 신청은 남은 예약 · 미정산이 있어도 받는다(최종 처리에서 확인)
        requestWithdrawal(login(ownerLogin)).andExpect(status().isOk());

        withdraw(login(associationLogin)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        jdbc.update("UPDATE reservation SET status = 'visited', visited_at = start_at WHERE id = ?", open);
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', ?)",
                regionId, utc(NOW));
        jdbc.update("INSERT INTO settlement (region_id, month, status) VALUES (?, '2026-12', 'aggregated')", regionId);
        // 예약이 끝나도 확정 안 된 달(수수료 없는 10월 · 집계만 된 12월)이 있으면 거절
        withdraw(login(associationLogin)).andExpect(status().isConflict());
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-10', 'confirmed', ?)",
                regionId, utc(NOW));
        withdraw(login(associationLogin)).andExpect(status().isConflict());
        assertThat(joinStatus()).isEqualTo("withdraw_requested");

        jdbc.update("UPDATE settlement SET status = 'confirmed', confirmed_at = ? WHERE region_id = ? AND month = '2026-12'",
                utc(NOW), regionId);
        withdraw(login(associationLogin)).andExpect(status().isOk());
        assertThat(joinStatus()).isEqualTo("withdrawn");
    }

    @Test
    void FR_STO_03_8_월_경계_방문은_방문_처리_달이_확정돼야_처리된다() throws Exception {
        // 소개 아닌 예약 11-30 23:00 시작 · 12-01 01:00 방문 처리(Asia/Seoul) → 귀속 월 12월
        long boundary = reservation("visited", "2026-11-30T14:00:00Z");
        jdbc.update("UPDATE reservation SET visited_at = ?, settlement_month = '2026-12' WHERE id = ?",
                utc(Instant.parse("2026-11-30T16:00:00Z")), boundary);
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', ?)",
                regionId, utc(NOW));
        requestWithdrawal(login(ownerLogin)).andExpect(status().isOk());

        mvc.perform(get("/api/v1/store-joins/{id}/fees", storeId).session(login(associationLogin)))
                .andExpect(jsonPath("$.items[*].month").value(Matchers.contains("2026-12")))
                .andExpect(jsonPath("$.items[0].confirmed").value(false));
        withdraw(login(associationLogin)).andExpect(status().isConflict());

        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-12', 'confirmed', ?)",
                regionId, utc(NOW));
        withdraw(login(associationLogin)).andExpect(status().isOk());
    }

    @Test
    void FR_STO_03_9_월_경계_미방문_자동_취소는_예약_시작_달로_본다() throws Exception {
        // 11-30 23:00 시작, 방문 처리 없이 자동 취소(늦은 방문 처리 없음) → 귀속 월 11월
        reservation("canceled", "2026-11-30T14:00:00Z");
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', ?)",
                regionId, utc(NOW));
        requestWithdrawal(login(ownerLogin)).andExpect(status().isOk());

        withdraw(login(associationLogin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.joinStatus").value("withdrawn"));
    }

    @Test
    void 예약이_없는_가게는_신청_뒤_바로_탈퇴_처리된다() throws Exception {
        requestWithdrawal(login(ownerLogin)).andExpect(status().isOk());
        withdraw(login(associationLogin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.joinStatus").value("withdrawn"));
    }

    @Test
    void FR_STO_03_2_정산을_마친_가게를_처리하면_목록에서_빠지고_미사용_쿠폰은_적용_취소() throws Exception {
        referralFee("2026-11");
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', ?)",
                regionId, utc(NOW));
        long downloaded = coupon("downloaded");
        long used = coupon("used");
        requestWithdrawal(login(ownerLogin)).andExpect(status().isOk());

        withdraw(login(associationLogin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.joinStatus").value("withdrawn"));

        stores().andExpect(jsonPath("$.items[*].id").value(Matchers.not(Matchers.hasItem(String.valueOf(storeId)))));
        mvc.perform(get("/api/v1/stores/{id}/available-slots", storeId).param("date", WEDNESDAY))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/owner/store").session(login(ownerLogin))).andExpect(status().isForbidden());
        assertThat(couponStatus(downloaded)).isEqualTo("apply_canceled");
        assertThat(couponStatus(used)).isEqualTo("used");
        // 30일 제한 해제: 이 시각 전 다운로드는 제한 계산에서 빠진다(CouponLimitRepository)
        assertThat(jdbc.queryForObject("SELECT business_status_changed_at FROM store WHERE id = ?", LocalDateTime.class, storeId)
                .toInstant(ZoneOffset.UTC)).isBetween(NOW, NOW.plusSeconds(60));
        // 방문 이력은 집계용으로 남는다
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM referral_fee WHERE receiving_store_id = ?", Integer.class, storeId))
                .isEqualTo(1);
    }

    @Test
    void 상태가_맞지_않으면_409_다른_권역은_404_상인회만_처리한다() throws Exception {
        withdraw(login(associationLogin)).andExpect(status().isConflict()); // 신청 전
        requestWithdrawal(login(ownerLogin)).andExpect(status().isOk());
        requestWithdrawal(login(ownerLogin)).andExpect(status().isConflict()); // 이미 신청함

        withdraw(login(otherAssociationLogin)).andExpect(status().isNotFound());
        withdraw(login(ownerLogin)).andExpect(status().isForbidden());
        requestWithdrawal(login(customerLogin)).andExpect(status().isForbidden());
        assertThat(joinStatus()).isEqualTo("withdraw_requested");
    }

    @Test
    void 로그인_안_하면_401_CSRF_없으면_403() throws Exception {
        mvc.perform(post("/api/v1/owner/store/withdrawal").with(TestCsrf.csrf(mvc))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/owner/store/withdrawal").session(login(ownerLogin))).andExpect(status().isForbidden());
        assertThat(joinStatus()).isEqualTo("approved");
    }

    private long store(String joinStatus) {
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, closed_days)
                VALUES (?, '탈퇴 가게', 'cafe', 'center', ?, '10:00', '22:00', '')
                """, regionId, joinStatus);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 그 달 15일에 방문 처리된 소개 예약과 수수료 1,500원 */
    private void referralFee(String month) {
        long reservationId = reservation("visited", month + "-15T03:00:00Z");
        jdbc.update("UPDATE reservation SET visited_at = start_at, settlement_month = ? WHERE id = ?", month, reservationId);
        jdbc.update("""
                INSERT INTO referral_fee (reservation_id, receiving_store_id, sender_store_id, visit_amount, fee_base, fee_rate,
                                          fee_amount, settlement_month)
                VALUES (?, ?, ?, 30000, 30000, 0.0500, 1500, ?)
                """, reservationId, storeId, senderStoreId, month);
    }

    private long reservation(String status, String startAt) {
        Instant start = Instant.parse(startAt);
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, ?)
                """, "W" + System.nanoTime() % 1_000_000_000L, storeId, customerId, utc(start), status,
                utc(start.minusSeconds(86_400)));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long coupon(String status) {
        // 가게당 진행 중인 행사는 하나(uk_coupon_policy_active)라 있으면 그 행사를 쓴다
        List<Long> policies = jdbc.queryForList("SELECT id FROM coupon_policy WHERE store_id = ?", Long.class, storeId);
        if (policies.isEmpty()) {
            jdbc.update("""
                    INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, total_quantity, confirmed_at)
                    VALUES (?, 'fixed_discount', 1000, 10, ?)
                    """, storeId, utc(NOW));
        }
        long policyId = jdbc.queryForObject("SELECT id FROM coupon_policy WHERE store_id = ?", Long.class, storeId);
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status)
                VALUES (?, ?, ?, ?, ?, ?)
                """, customerId, policyId, storeId, utc(NOW.minusSeconds(3600)), utc(NOW.plusSeconds(86_400)), status);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private String couponStatus(long id) {
        return jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, id);
    }

    private String joinStatus() {
        return jdbc.queryForObject("SELECT join_status FROM store WHERE id = ?", String.class, storeId);
    }

    private ResultActions stores() throws Exception {
        return mvc.perform(get("/api/v1/stores").param("regionId", String.valueOf(regionId))).andExpect(status().isOk());
    }

    private ResultActions slots() throws Exception {
        return mvc.perform(get("/api/v1/stores/{id}/available-slots", storeId).param("date", WEDNESDAY));
    }

    private ResultActions requestWithdrawal(MockHttpSession session) throws Exception {
        return mvc.perform(post("/api/v1/owner/store/withdrawal").session(session).with(TestCsrf.csrf(mvc)));
    }

    private ResultActions withdraw(MockHttpSession session) throws Exception {
        return mvc.perform(post("/api/v1/store-joins/{id}/withdraw", storeId).session(session).with(TestCsrf.csrf(mvc)));
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private static LocalDateTime utc(Instant t) {
        return LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}

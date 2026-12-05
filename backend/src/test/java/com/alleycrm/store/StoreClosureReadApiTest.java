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
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.util.Map;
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
import java.time.Instant;

/**
 * C26 #490 읽기 쪽: 가게 응답(실제 상태 · closure · reservable), 날짜 접수 공통 판단(슬롯 · 신청), 휴업 GET · preview
 * (12-04 최종 계약 1-1 ~ 1-3 · 1-5 · 1-6 · 4장).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class StoreClosureReadApiTest {

    static final String PASSWORD = "password1";
    /** 계약 예시의 오늘: 2026-12-04(금) 10:00 KST */
    static final Instant NOW = Instant.parse("2026-12-04T01:00:00Z");

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AccountService accountService;
    @Autowired
    AppClock clock;
    @Autowired
    WalletService wallets;

    long regionId;
    long storeId;
    String ownerLogin;
    long guest;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        jdbc.update("INSERT INTO region (name) VALUES ('휴업 조회 테스트 권역')");
        regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        storeId = store("approved", "open", null, null);
        ownerLogin = "co" + System.nanoTime();
        accountService.createOwner(storeId, ownerLogin, PASSWORD);
        jdbc.update("INSERT INTO customer (type, name, phone) VALUES ('guest', '김민수', '01055556666')");
        guest = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @AfterEach
    void clean() {
        clock.reset();
        for (String t : new String[] {"notification", "share_consent", "referral_fee", "coupon_application", "coupon", "coupon_policy", "wallet_tx",
                "association_coupon_event_store", "association_coupon_event", "wallet", "reservation", "customer", "account", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void 가게_목록은_계약_1_2처럼_실제_상태_closure_reservable을_준다() throws Exception {
        long scheduled = store("approved", "open", "2026-12-10", "2026-12-14");
        jdbc.update("UPDATE store SET closure_notice = '내부 공사로 쉬어요' WHERE id = ?", scheduled);
        long activeFinite = store("approved", "open", "2026-12-02", "2026-12-05");
        long indefinite = store("approved", "paused", "2026-12-02", null);
        long overdue = store("approved", "open", "2026-11-28", "2026-12-03");
        long closed = store("approved", "closed", null, null);
        long notTaking = store("approved", "open", null, null);
        jdbc.update("UPDATE store SET reservation_enabled = FALSE WHERE id = ?", notTaking);
        long withdrawing = store("withdraw_requested", "open", null, null);

        ResultActions list = mvc.perform(get("/api/v1/stores").param("regionId", String.valueOf(regionId))).andExpect(status().isOk());
        expectStore(list, storeId, "open", true, null);
        expectStore(list, scheduled, "open", true, "scheduled")
                .andExpect(jsonPath(item(scheduled) + ".closure.startDate").value(Matchers.contains("2026-12-10")))
                .andExpect(jsonPath(item(scheduled) + ".closure.expectedEndDate").value(Matchers.contains("2026-12-14")))
                .andExpect(jsonPath(item(scheduled) + ".closure.notice").value(Matchers.contains("내부 공사로 쉬어요")));
        expectStore(list, activeFinite, "paused", true, "active"); // 12/06 ~ 10이 남아 reservable
        expectStore(list, indefinite, "paused", false, "active")
                .andExpect(jsonPath(item(indefinite) + ".closure.expectedEndDate").value(Matchers.contains(Matchers.nullValue())));
        expectStore(list, overdue, "paused", false, "overdue");
        expectStore(list, closed, "closed", false, null);
        expectStore(list, notTaking, "open", false, null)
                .andExpect(jsonPath(item(notTaking) + ".reservationEnabled").value(Matchers.contains(false)));
        expectStore(list, withdrawing, "open", false, null);
    }

    @Test
    void 사장님_내_가게도_같은_계산이고_closure가_없으면_null로_나온다() throws Exception {
        mvc.perform(get("/api/v1/owner/store").session(login(ownerLogin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closure").value(Matchers.nullValue()))
                .andExpect(jsonPath("$", Matchers.hasKey("closure")))
                .andExpect(jsonPath("$.reservable").value(true));
        jdbc.update("UPDATE store SET closure_start_date = '2026-12-04' WHERE id = ?", storeId);
        mvc.perform(get("/api/v1/owner/store").session(login(ownerLogin)))
                .andExpect(jsonPath("$.businessStatus").value("paused"))
                .andExpect(jsonPath("$.closure.phase").value("active"))
                .andExpect(jsonPath("$.reservable").value(false));
    }

    @Test
    void 슬롯과_예약_신청은_휴업_시작일부터_막고_전날과_종료_다음_날은_받는다() throws Exception {
        jdbc.update("UPDATE store SET closure_start_date = '2026-12-06', closure_expected_end_date = '2026-12-07' WHERE id = ?", storeId);

        slots("2026-12-05").andExpect(jsonPath("$.acceptingReservations").value(true));
        slots("2026-12-06").andExpect(jsonPath("$.acceptingReservations").value(false))
                .andExpect(jsonPath("$.slots[*].available").value(Matchers.everyItem(Matchers.is(false))));
        slots("2026-12-07").andExpect(jsonPath("$.acceptingReservations").value(false));
        slots("2026-12-08").andExpect(jsonPath("$.acceptingReservations").value(true));
        slots("2026-12-11").andExpect(jsonPath("$.acceptingReservations").value(false)); // 기간 밖(오늘 포함 7일 = 12/10까지)

        reserve("2026-12-06T03:00:00Z").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("slot_unavailable"));
        reserve("2026-12-08T03:00:00Z").andExpect(status().isCreated());
    }

    @Test
    void GET은_일정_실제_상태_대상_버전_남은_확정_예약을_준다() throws Exception {
        MockHttpSession owner = login(ownerLogin);
        mvc.perform(get("/api/v1/owner/store/closure").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closure").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.businessStatus").value("open"))
                .andExpect(jsonPath("$.targetsVersion").isString())
                .andExpect(jsonPath("$.conflicts").isEmpty());

        long inside = reservation("2026-12-11T03:00:00Z", 20_000);
        reservation("2026-12-15T03:00:00Z", 0); // 기간 밖
        jdbc.update("UPDATE store SET closure_start_date = '2026-12-10', closure_expected_end_date = '2026-12-14' WHERE id = ?", storeId);
        mvc.perform(get("/api/v1/owner/store/closure").session(owner))
                .andExpect(jsonPath("$.closure.phase").value("scheduled"))
                .andExpect(jsonPath("$.businessStatus").value("open"))
                .andExpect(jsonPath("$.conflicts.length()").value(1))
                .andExpect(jsonPath("$.conflicts[0].reservationId").value(String.valueOf(inside)))
                .andExpect(jsonPath("$.conflicts[0].startAt").value("2026-12-11T03:00:00Z"))
                .andExpect(jsonPath("$.conflicts[0].partySize").value(2))
                .andExpect(jsonPath("$.conflicts[0].maskedName").value("김*수"))
                .andExpect(jsonPath("$.conflicts[0].status").value("confirmed"));
    }

    @Test
    void preview는_예약_가능_기간보다_먼_장기_예약까지_보여_주고_아무것도_바꾸지_않는다() throws Exception {
        long near = reservation("2026-12-11T03:00:00Z", 20_000);
        long far = reservation("2026-12-30T03:00:00Z", 10_000); // 예전 30일 설정으로 받은 장기 예약
        reservation("2026-12-09T03:00:00Z", 0); // 시작일 전
        Integer versionBefore = jdbc.queryForObject("SELECT closure_version FROM store WHERE id = ?", Integer.class, storeId);

        preview(login(ownerLogin), Map.of("startDate", "2026-12-10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.targetCount").value(2))
                .andExpect(jsonPath("$.totalRefund").value(30_000))
                .andExpect(jsonPath("$.targets[0].reservationId").value(String.valueOf(near)))
                .andExpect(jsonPath("$.targets[0].depositAmount").value(20_000))
                .andExpect(jsonPath("$.targets[0].refundAmount").value(20_000))
                .andExpect(jsonPath("$.targets[1].reservationId").value(String.valueOf(far)))
                .andExpect(jsonPath("$.targetsVersion").isString());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservation WHERE store_id = ? AND status = 'confirmed'", Integer.class, storeId))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT closure_version FROM store WHERE id = ?", Integer.class, storeId)).isEqualTo(versionBefore);
        assertThat(jdbc.queryForObject("SELECT closure_start_date IS NULL FROM store WHERE id = ?", Boolean.class, storeId)).isTrue();
    }

    @Test
    void preview_대상이_없으면_0건이고_같은_입력이면_같은_버전() throws Exception {
        MockHttpSession owner = login(ownerLogin);
        String version = json(preview(owner, Map.of("startDate", "2026-12-10", "expectedEndDate", "2026-12-14"))
                .andExpect(jsonPath("$.targets").isEmpty())
                .andExpect(jsonPath("$.targetCount").value(0))
                .andExpect(jsonPath("$.totalRefund").value(0)), "targetsVersion");
        assertThat(json(preview(owner, Map.of("startDate", "2026-12-10", "expectedEndDate", "2026-12-14")), "targetsVersion"))
                .isEqualTo(version);
        reservation("2026-12-12T03:00:00Z", 0);
        assertThat(json(preview(owner, Map.of("startDate", "2026-12-10", "expectedEndDate", "2026-12-14")), "targetsVersion"))
                .isNotEqualTo(version);
    }

    @Test
    void preview_날짜_오류는_400_시작한_휴업의_시작일_변경과_운영_중단은_409() throws Exception {
        MockHttpSession owner = login(ownerLogin);
        preview(owner, Map.of("startDate", "2026-12-03")).andExpect(status().isBadRequest()); // 과거 시작일
        preview(owner, Map.of("startDate", "2026-12-04")).andExpect(status().isOk()); // 오늘은 허용
        preview(owner, Map.of("startDate", "2026/12/10")).andExpect(status().isBadRequest());
        preview(owner, Map.of("startDate", "2026-02-30")).andExpect(status().isBadRequest());
        preview(owner, Map.of()).andExpect(status().isBadRequest());
        preview(owner, Map.of("startDate", "2026-12-10", "expectedEndDate", "2026-12-09")).andExpect(status().isBadRequest());

        jdbc.update("UPDATE store SET closure_start_date = '2026-12-02', closure_expected_end_date = '2026-12-05' WHERE id = ?", storeId);
        preview(owner, Map.of("startDate", "2026-12-03", "expectedEndDate", "2026-12-08")).andExpect(status().isConflict());
        preview(owner, Map.of("startDate", "2026-12-02", "expectedEndDate", "2026-12-08")).andExpect(status().isOk()); // 과거 시작일 그대로 연장
        preview(owner, Map.of("startDate", "2026-12-02", "expectedEndDate", "2026-12-03")).andExpect(status().isBadRequest());

        jdbc.update("UPDATE store SET business_status = 'closed', closure_start_date = NULL, closure_expected_end_date = NULL WHERE id = ?", storeId);
        preview(owner, Map.of("startDate", "2026-12-10")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
    }

    @Test
    void 사장님이_아니면_403_로그인_안_하면_401_CSRF_없으면_403() throws Exception {
        String customer = "cc" + System.nanoTime();
        accountService.signupCustomer(customer, PASSWORD, "손님", null, null);
        MockHttpSession session = login(customer);
        mvc.perform(get("/api/v1/owner/store/closure").session(session)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        preview(session, Map.of("startDate", "2026-12-10")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/owner/store/closure")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/owner/store/closure/preview").session(login(ownerLogin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"startDate\":\"2026-12-10\"}")).andExpect(status().isForbidden());
        jdbc.update("DELETE FROM customer WHERE account_id IN (SELECT id FROM account WHERE login_id = ?)", customer);
        jdbc.update("DELETE FROM account WHERE login_id = ?", customer);
    }

    private ResultActions expectStore(ResultActions list, long id, String businessStatus, boolean reservable, String phase)
            throws Exception {
        list.andExpect(jsonPath(item(id) + ".businessStatus").value(Matchers.contains(businessStatus)))
                .andExpect(jsonPath(item(id) + ".reservable").value(Matchers.contains(reservable)));
        if (phase == null) {
            list.andExpect(jsonPath(item(id) + ".closure").value(Matchers.contains(Matchers.nullValue())));
        } else {
            list.andExpect(jsonPath(item(id) + ".closure.phase").value(Matchers.contains(phase)));
        }
        return list;
    }

    private static String item(long id) {
        return "$.items[?(@.id == '" + id + "')]";
    }

    private long store(String joinStatus, String businessStatus, String start, String end) {
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, business_status, open_time, close_time, closed_days,
                                   capacity_per_slot, closure_start_date, closure_expected_end_date)
                VALUES (?, '휴업 조회 가게', 'cafe', 'center', ?, ?, '00:00', '23:59', '', 10, ?, ?)
                """, regionId, joinStatus, businessStatus, start, end);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long reservation(String startUtc, int deposit) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, confirmed_at, deposit_amount)
                VALUES (?, ?, ?, ?, 2, 'confirmed', '2026-12-01 00:00:00', '2026-12-01 00:00:00', ?)
                """, java.util.UUID.randomUUID().toString().substring(0, 8), storeId, guest,
                startUtc.replace("T", " ").replace("Z", ""), deposit);
        long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        if (deposit > 0) {
            wallets.recordGuest("01055556666", WalletTxType.DEPOSIT_PAID, -deposit, id);
        }
        return id;
    }

    private ResultActions slots(String date) throws Exception {
        return mvc.perform(get("/api/v1/stores/{id}/available-slots", storeId).param("date", date)).andExpect(status().isOk());
    }

    private ResultActions reserve(String startUtc) throws Exception {
        return mvc.perform(post("/api/v1/reservations").with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"storeId":"%d","startAt":"%s","partySize":2,"shareConsent":true,"guest":{"name":"이손님","phone":"01077778888"}}
                        """.formatted(storeId, startUtc)));
    }

    private ResultActions preview(MockHttpSession session, Map<String, String> body) throws Exception {
        return mvc.perform(post("/api/v1/owner/store/closure/preview").session(session).with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON).content(new tools.jackson.databind.ObjectMapper().writeValueAsString(body)));
    }

    private static String json(ResultActions result, String field) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$." + field);
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }
}

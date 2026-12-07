package com.alleycrm.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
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
import tools.jackson.databind.ObjectMapper;

/**
 * C26 #490 휴업 쓰기: PUT · DELETE · resume, 상태 API 연동, D30 · E28 · E32 통합(휴업 취소 · 전액 환불 · 쿠폰 되돌림)
 * (12-04 최종 계약 1-5 ~ 1-7 · 4장 · 12장 「휴업 API」 · 「공지」 · 「취소 · 환불」).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class StoreClosureWriteApiTest {

    static final String PASSWORD = "password1";
    /** 2026-12-04(금) 10:00 KST */
    static final Instant NOW = Instant.parse("2026-12-04T01:00:00Z");

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AccountService accountService;
    @Autowired
    AppClock clock;
    @Autowired
    WalletService wallets;
    @Autowired
    ReservationStateService states;

    long regionId;
    long storeId;
    String ownerLogin;
    MockHttpSession owner;
    long member;
    long guest;
    long policy;

    @BeforeEach
    void seed() throws Exception {
        clock.setTo(NOW);
        regionId = insert("INSERT INTO region (name) VALUES ('휴업 쓰기 테스트 권역')");
        storeId = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, closed_days, capacity_per_slot)"
                + " VALUES (" + regionId + ", '휴업 쓰기 가게', 'cafe', 'center', 'approved', '00:00', '23:59', '', 10)");
        ownerLogin = "cw" + System.nanoTime();
        accountService.createOwner(storeId, ownerLogin, PASSWORD);
        owner = login(ownerLogin);
        long account = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('cw-member-" + System.nanoTime() + "', 'x', 'customer')");
        member = insert("INSERT INTO customer (type, account_id, name) VALUES ('member', " + account + ", '김회원')");
        guest = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '이손님', '01011112222')");
        wallets.post(WalletOwner.customer(member), WalletTxType.CHARGE, 100_000, null);
        policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, issued_count, confirmed_at)"
                + " VALUES (" + storeId + ", 'fixed_discount', 3000, 7, 10, 1, UTC_TIMESTAMP(6))");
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
    void 최초_휴업은_장기_예약까지_휴업_취소_전액_환불_쿠폰_되돌림을_한_트랜잭션으로_하고_실제_처리값을_준다() throws Exception {
        long near = confirmed(member, "2026-12-11T03:00:00Z", 20_000);
        long coupon = appliedCoupon(near, "2026-12-20 00:00:00");
        long far = confirmed(guest, "2026-12-30T03:00:00Z", 10_000); // 예약 가능 기간(7일)보다 먼 장기 예약
        long before = confirmed(guest, "2026-12-09T03:00:00Z", 0);
        String version = previewVersion("2026-12-10", null);
        int closureVersion = closureVersion();

        saveClosure("2026-12-10", null, "재정비 후 다시 열어요", version)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closure.phase").value("scheduled"))
                .andExpect(jsonPath("$.closure.startDate").value("2026-12-10"))
                .andExpect(jsonPath("$.closure.expectedEndDate").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.closure.notice").value("재정비 후 다시 열어요"))
                .andExpect(jsonPath("$.businessStatus").value("open"))
                .andExpect(jsonPath("$.canceledCount").value(2))
                .andExpect(jsonPath("$.totalRefund").value(30_000))
                .andExpect(jsonPath("$.targetsVersion").isString());

        for (long id : List.of(near, far)) {
            assertThat(reservation(id)).containsEntry("status", "canceled").containsEntry("cancel_reason", "store_rejected")
                    .containsEntry("cancel_detail", "closure");
        }
        assertThat(reservation(near).get("refund_amount")).isEqualTo(20_000);
        assertThat(reservation(far).get("refund_amount")).isEqualTo(10_000);
        assertThat(reservation(before).get("status")).isEqualTo("confirmed");
        assertThat(refunds()).isEqualTo(2);
        // 커밋 뒤 손님 취소 알림이 예약마다 한 번(휴업 취소는 사유 칸이 비어 cancelNote null — 예전에는 여기서 NPE로 알림이 빠졌다)
        assertThat(jdbc.queryForList("""
                SELECT CONCAT(recipient_type, ':', JSON_EXTRACT(payload, '$.reservationId'), ':', JSON_TYPE(JSON_EXTRACT(payload, '$.cancelNote')))
                FROM notification WHERE type = 'reservation_canceled' ORDER BY id
                """, String.class)).containsExactlyInAnyOrder("account:\"" + near + "\":NULL", "guest_reservation:\"" + far + "\":NULL");
        // #586: 휴업 취소 알림은 cancelDetail "closure"와 가게 ID · 이름을 함께 준다(화면이 휴업 문구로 구분)
        assertThat(jdbc.queryForList("""
                SELECT CONCAT(JSON_UNQUOTE(JSON_EXTRACT(n.payload, '$.cancelDetail')), ':',
                              JSON_UNQUOTE(JSON_EXTRACT(n.payload, '$.storeId')) = CAST(s.id AS CHAR), ':',
                              JSON_UNQUOTE(JSON_EXTRACT(n.payload, '$.storeName')) = s.name)
                FROM notification n JOIN reservation r ON r.id = JSON_UNQUOTE(JSON_EXTRACT(n.payload, '$.reservationId'))
                JOIN store s ON s.id = r.store_id
                WHERE n.type = 'reservation_canceled'
                """, String.class)).containsExactly("closure:1:1", "closure:1:1");
        // E28 · E32: 기한 안의 쿠폰은 같은 쿠폰으로 되돌아오고 적용 이력은 남는다(#541 연결 그대로, 한 번만)
        assertThat(jdbc.queryForMap("SELECT status, reservation_id FROM coupon WHERE id = ?", coupon))
                .containsEntry("status", "downloaded").containsEntry("reservation_id", null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM coupon_application WHERE coupon_id = ? AND release_reason = 'restored'",
                Integer.class, coupon)).isEqualTo(1);
        assertThat(closureVersion()).isEqualTo(closureVersion + 1);
        // 비영업 구간: 휴업 시작일 KST 00:00부터 열린 구간(재개 전까지 끝 없음)
        assertThat(jdbc.queryForList("SELECT type, start_at, end_at FROM store_closure_period WHERE store_id = ?", storeId))
                .singleElement().satisfies(p -> {
                    assertThat(p.get("type")).isEqualTo("paused");
                    assertThat(((LocalDateTime) p.get("start_at")).toInstant(ZoneOffset.UTC)).isEqualTo(Instant.parse("2026-12-09T15:00:00Z"));
                    assertThat(p.get("end_at")).isNull();
                });
        mvc.perform(get("/api/v1/owner/store/closure").session(owner)).andExpect(jsonPath("$.conflicts").isEmpty());
    }

    @Test
    void 같은_요청을_다시_보내면_버전과_상관없이_200이고_추가_처리는_0건() throws Exception {
        confirmed(guest, "2026-12-11T03:00:00Z", 10_000);
        String version = previewVersion("2026-12-10", "2026-12-14");
        saveClosure("2026-12-10", "2026-12-14", " 공사 ", version).andExpect(jsonPath("$.canceledCount").value(1));
        int closureVersion = closureVersion();

        saveClosure("2026-12-10", "2026-12-14", "공사", version)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canceledCount").value(0))
                .andExpect(jsonPath("$.totalRefund").value(0))
                .andExpect(jsonPath("$.closure.notice").value("공사"));
        assertThat(closureVersion()).isEqualTo(closureVersion);
        assertThat(refunds()).isEqualTo(1);
    }

    @Test
    void 오래된_대상_버전이면_409이고_아무것도_바뀌지_않는다() throws Exception {
        String version = previewVersion("2026-12-10", "2026-12-14");
        long late = confirmed(guest, "2026-12-12T03:00:00Z", 10_000); // 미리보기 뒤 새 예약

        saveClosure("2026-12-10", "2026-12-14", null, version).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        saveClosure("2026-12-10", "2026-12-14", null, null).andExpect(status().isConflict());

        assertThat(reservation(late).get("status")).isEqualTo("confirmed");
        assertThat(jdbc.queryForObject("SELECT closure_start_date IS NULL FROM store WHERE id = ?", Boolean.class, storeId)).isTrue();
        assertThat(refunds()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM store_closure_period WHERE store_id = ?", Integer.class, storeId)).isZero();
    }

    @Test
    void 날짜를_그대로_두고_공지만_바꾸면_GET_버전으로_저장되고_공지는_정규화된다() throws Exception {
        saveClosure("2026-12-10", "2026-12-14", null, previewVersion("2026-12-10", "2026-12-14")).andExpect(status().isOk());

        saveClosure("2026-12-10", "2026-12-14", "  내부 공사\n<b>안내</b>  ", getVersion())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canceledCount").value(0))
                .andExpect(jsonPath("$.closure.notice").value("내부 공사\n<b>안내</b>"));
        saveClosure("2026-12-10", "2026-12-14", " " + "가".repeat(500) + " ", getVersion()).andExpect(status().isOk());
        saveClosure("2026-12-10", "2026-12-14", "가".repeat(499) + "😀", getVersion()).andExpect(status().isBadRequest());
        assertThat(notice()).hasSize(500);
        saveClosure("2026-12-10", "2026-12-14", "　 ﻿", getVersion()).andExpect(status().isOk())
                .andExpect(jsonPath("$.closure.notice").value(Matchers.nullValue()));
        assertThat(notice()).isNull();
    }

    @Test
    void 시작_전에_앞뒤로_넓히면_두_조각만_취소하고_이전_상태에서_남은_예약은_그대로_둔다() throws Exception {
        jdbc.update("UPDATE store SET closure_start_date = '2026-12-10', closure_expected_end_date = '2026-12-14' WHERE id = ?", storeId);
        long front = confirmed(guest, "2026-12-08T03:00:00Z", 10_000);
        long leftover = confirmed(guest, "2026-12-12T03:00:00Z", 0); // 이 기능 전에 남은 겹치는 예약(conflicts)
        long back = confirmed(member, "2026-12-16T03:00:00Z", 20_000);

        mvc.perform(post("/api/v1/owner/store/closure/preview").session(owner).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"startDate\":\"2026-12-08\",\"expectedEndDate\":\"2026-12-16\"}"))
                .andExpect(jsonPath("$.targets[*].reservationId").value(Matchers.contains(String.valueOf(front), String.valueOf(back))));
        saveClosure("2026-12-08", "2026-12-16", null, previewVersion("2026-12-08", "2026-12-16"))
                .andExpect(jsonPath("$.canceledCount").value(2))
                .andExpect(jsonPath("$.totalRefund").value(30_000));

        assertThat(reservation(leftover).get("status")).isEqualTo("confirmed");
        mvc.perform(get("/api/v1/owner/store/closure").session(owner))
                .andExpect(jsonPath("$.conflicts[*].reservationId").value(Matchers.contains(String.valueOf(leftover))));
    }

    @Test
    void 시작한_휴업은_시작일_변경_409_저장된_과거_시작일로_연장_단축_종료일을_과거로는_400() throws Exception {
        jdbc.update("UPDATE store SET closure_start_date = '2026-12-02', closure_expected_end_date = '2026-12-05' WHERE id = ?", storeId);
        long extended = confirmed(guest, "2026-12-07T03:00:00Z", 10_000);

        saveClosure("2026-12-03", "2026-12-08", null, getVersion()).andExpect(status().isConflict());
        saveClosure("2026-12-02", "2026-12-03", null, getVersion()).andExpect(status().isBadRequest());
        saveClosure("2026-12-02", "2026-12-08", null, previewVersion("2026-12-02", "2026-12-08"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closure.phase").value("active"))
                .andExpect(jsonPath("$.businessStatus").value("paused"))
                .andExpect(jsonPath("$.canceledCount").value(1));
        assertThat(reservation(extended).get("cancel_detail")).isEqualTo("closure");
        saveClosure("2026-12-02", "2026-12-04", "오늘까지", previewVersion("2026-12-02", "2026-12-04")).andExpect(status().isOk()) // 단축
                .andExpect(jsonPath("$.canceledCount").value(0));
        assertThat(reservation(extended).get("status")).isEqualTo("canceled"); // 줄여도 되살리지 않는다
    }

    @Test
    void DELETE는_시작_전만_되고_일정과_미래_구간을_지운다_시작_뒤는_409_일정이_없으면_200() throws Exception {
        saveClosure("2026-12-10", "2026-12-14", "공지", previewVersion("2026-12-10", "2026-12-14")).andExpect(status().isOk());

        mvc.perform(delete("/api/v1/owner/store/closure").session(owner).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closure").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.businessStatus").value("open"))
                .andExpect(jsonPath("$.targetsVersion").isString());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM store_closure_period WHERE store_id = ?", Integer.class, storeId)).isZero();
        assertThat(notice()).isNull();
        mvc.perform(delete("/api/v1/owner/store/closure").session(owner).with(TestCsrf.csrf(mvc))).andExpect(status().isOk());

        saveClosure("2026-12-04", "2026-12-06", null, previewVersion("2026-12-04", "2026-12-06")).andExpect(status().isOk());
        mvc.perform(delete("/api/v1/owner/store/closure").session(owner).with(TestCsrf.csrf(mvc))).andExpect(status().isConflict());
    }

    @Test
    void 직접_재개는_일정을_비우고_구간을_닫고_예약_받기는_그대로_취소된_예약은_되살리지_않는다() throws Exception {
        long canceled = confirmed(guest, "2026-12-05T03:00:00Z", 10_000);
        saveClosure("2026-12-04", null, null, previewVersion("2026-12-04", null)).andExpect(jsonPath("$.businessStatus").value("paused"));
        changeStatus("paused", false).andExpect(status().isOk()); // 휴업 중 예약 받기만 끔(같은 상태)
        assertThat(jdbc.queryForObject("SELECT closure_start_date IS NOT NULL FROM store WHERE id = ?", Boolean.class, storeId)).isTrue();
        clock.setTo(NOW.plusSeconds(3600));

        mvc.perform(post("/api/v1/owner/store/closure/resume").session(owner).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closure").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.businessStatus").value("open"));

        assertThat(jdbc.queryForObject("SELECT reservation_enabled FROM store WHERE id = ?", Boolean.class, storeId)).isFalse();
        assertThat(reservation(canceled).get("status")).isEqualTo("canceled");
        assertThat(jdbc.queryForObject("SELECT end_at FROM store_closure_period WHERE store_id = ?", LocalDateTime.class, storeId)
                .toInstant(ZoneOffset.UTC)).isBetween(NOW.plusSeconds(3600), NOW.plusSeconds(3660)); // AppClock은 정한 시각부터 흐른다
        mvc.perform(post("/api/v1/owner/store/closure/resume").session(owner).with(TestCsrf.csrf(mvc))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/owner/store").session(owner)).andExpect(jsonPath("$.businessStatus").value("open"))
                .andExpect(jsonPath("$.closure").value(Matchers.nullValue()));
    }

    @Test
    void 재개_지연도_직접_재개로_돌아오고_예정_휴업은_재개로_지워지지_않는다() throws Exception {
        jdbc.update("UPDATE store SET closure_start_date = '2026-11-28', closure_expected_end_date = '2026-12-03' WHERE id = ?", storeId);
        mvc.perform(get("/api/v1/owner/store/closure").session(owner)).andExpect(jsonPath("$.closure.phase").value("overdue"));
        mvc.perform(post("/api/v1/owner/store/closure/resume").session(owner).with(TestCsrf.csrf(mvc)))
                .andExpect(jsonPath("$.businessStatus").value("open"));

        saveClosure("2026-12-10", "2026-12-12", null, previewVersion("2026-12-10", "2026-12-12")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/owner/store/closure/resume").session(owner).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closure.phase").value("scheduled"));
    }

    @Test
    void 운영_중단이면_미리보기_저장_재개는_409_DELETE는_200() throws Exception {
        changeStatus("closed", true).andExpect(status().isOk());
        saveClosure("2026-12-10", null, null, "x").andExpect(status().isConflict());
        mvc.perform(post("/api/v1/owner/store/closure/resume").session(owner).with(TestCsrf.csrf(mvc))).andExpect(status().isConflict());
        mvc.perform(delete("/api/v1/owner/store/closure").session(owner).with(TestCsrf.csrf(mvc))).andExpect(status().isOk())
                .andExpect(jsonPath("$.businessStatus").value("closed"));
    }

    @Test
    void 상태_API는_새_휴업과_실제_휴업의_영업_전환을_409로_막고_운영_중단_전환은_그대로() throws Exception {
        changeStatus("paused", true).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("conflict"));

        saveClosure("2026-12-10", "2026-12-12", "예정", previewVersion("2026-12-10", "2026-12-12")).andExpect(status().isOk());
        changeStatus("open", false).andExpect(status().isOk()) // 휴업 예정 가게의 예약 받기만 변경: 일정 · 공지 그대로
                .andExpect(jsonPath("$.closure.phase").value("scheduled"));
        assertThat(notice()).isEqualTo("예정");

        clock.setTo(Instant.parse("2026-12-10T01:00:00Z")); // 휴업 시작: 저장값은 open, 실제는 paused
        changeStatus("open", true).andExpect(status().isConflict());
        changeStatus("closed", true).andExpect(status().isOk())
                .andExpect(jsonPath("$.businessStatus").value("closed"))
                .andExpect(jsonPath("$.closure").value(Matchers.nullValue()));
        assertThat(jdbc.queryForList("SELECT type, end_at IS NULL AS open_now FROM store_closure_period WHERE store_id = ? ORDER BY start_at",
                storeId)).extracting(p -> p.get("type")).containsExactly("paused", "closed");
        changeStatus("paused", true).andExpect(status().isConflict()); // 운영 중단 → 휴업도 새 휴업
        changeStatus("open", true).andExpect(status().isOk()).andExpect(jsonPath("$.businessStatus").value("open"));
    }

    @Test
    void 쓰기는_사장님만_로그인_CSRF_필요() throws Exception {
        String customer = "cwc" + System.nanoTime();
        accountService.signupCustomer(customer, PASSWORD, "손님", null, null);
        MockHttpSession session = login(customer);
        mvc.perform(put("/api/v1/owner/store/closure").session(session).with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"startDate\":\"2026-12-10\"}")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/owner/store/closure").session(session).with(TestCsrf.csrf(mvc))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/owner/store/closure/resume").session(session).with(TestCsrf.csrf(mvc))).andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/owner/store/closure").with(TestCsrf.csrf(mvc))).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/v1/owner/store/closure").session(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"startDate\":\"2026-12-10\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/owner/store/closure/resume").session(owner)).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT closure_start_date IS NULL FROM store WHERE id = ?", Boolean.class, storeId)).isTrue();
    }

    @Test
    void 휴업_일정으로_시작된_휴업_중_남은_예약의_자동_취소는_휴업_취소로_전액_환불한다() throws Exception {
        saveClosure("2026-12-05", "2026-12-06", null, previewVersion("2026-12-05", "2026-12-06")).andExpect(status().isOk());
        long leftover = confirmed(guest, "2026-12-05T03:00:00Z", 10_000); // 저장 뒤 남은 예약(이전 상태에서 넘어온 경우 흉내)
        long afterResume = confirmed(guest, "2026-12-07T03:00:00Z", 0);
        clock.setTo(Instant.parse("2026-12-06T00:00:00Z"));
        mvc.perform(post("/api/v1/owner/store/closure/resume").session(owner).with(TestCsrf.csrf(mvc))).andExpect(status().isOk());
        clock.setTo(Instant.parse("2026-12-09T00:00:00Z"));

        states.autoCancelDue();

        assertThat(reservation(leftover)).containsEntry("cancel_reason", "store_rejected").containsEntry("cancel_detail", "closure");
        assertThat(reservation(leftover).get("refund_amount")).isEqualTo(10_000);
        assertThat(reservation(afterResume)).containsEntry("cancel_reason", "auto_canceled"); // 재개 뒤는 일반 미방문
    }

    private ResultActions saveClosure(String start, String end, String notice, String version) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("startDate", start);
        body.put("expectedEndDate", end);
        body.put("notice", notice);
        body.put("expectedTargetsVersion", version);
        return mvc.perform(put("/api/v1/owner/store/closure").session(owner).with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions changeStatus(String businessStatus, boolean reservationEnabled) throws Exception {
        return mvc.perform(put("/api/v1/owner/store/status").session(owner).with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessStatus\":\"" + businessStatus + "\",\"reservationEnabled\":" + reservationEnabled + "}"));
    }

    private String previewVersion(String start, String end) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("startDate", start);
        body.put("expectedEndDate", end);
        String response = mvc.perform(post("/api/v1/owner/store/closure/preview").session(owner).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.targetsVersion");
    }

    private String getVersion() throws Exception {
        return JsonPath.read(mvc.perform(get("/api/v1/owner/store/closure").session(owner)).andReturn().getResponse().getContentAsString(),
                "$.targetsVersion");
    }

    private int closureVersion() {
        return jdbc.queryForObject("SELECT closure_version FROM store WHERE id = ?", Integer.class, storeId);
    }

    private String notice() {
        return jdbc.queryForObject("SELECT closure_notice FROM store WHERE id = ?", String.class, storeId);
    }

    private long confirmed(long customerId, String startUtc, int deposit) {
        long id = insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, confirmed_at,"
                + " deposit_amount) VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + storeId + ", " + customerId
                + ", '" + startUtc.replace("T", " ").replace("Z", "") + "', 2, 'confirmed', '2026-12-01 00:00:00', '2026-12-01 00:00:00', "
                + deposit + ")");
        if (deposit > 0) {
            if (customerId == member) {
                wallets.post(WalletOwner.customer(member), WalletTxType.DEPOSIT_PAID, -deposit, id);
            } else {
                wallets.recordGuest("01011112222", WalletTxType.DEPOSIT_PAID, -deposit, id);
            }
        }
        return id;
    }

    /** 예약에 적용된 가게 쿠폰 + 적용 이력(E32) */
    private long appliedCoupon(long reservation, String expiresAtUtc) {
        long coupon = insert("INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status, reservation_id)"
                + " VALUES (" + member + ", " + policy + ", " + storeId + ", '2026-11-30 00:00:00', '" + expiresAtUtc + "', 'applied', "
                + reservation + ")");
        jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at) VALUES (?, ?, '2026-12-01 00:00:00')",
                coupon, reservation);
        return coupon;
    }

    private Map<String, Object> reservation(long id) {
        return jdbc.queryForMap("SELECT status, cancel_reason, cancel_detail, refund_amount FROM reservation WHERE id = ?", id);
    }

    private long refunds() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM wallet_tx t JOIN reservation r ON r.id = t.reservation_id"
                + " WHERE t.type = 'deposit_refunded' AND r.store_id = ?", Long.class, storeId);
    }

    private long insert(String sql) {
        jdbc.update(sql);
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

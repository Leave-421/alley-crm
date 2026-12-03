package com.alleycrm.visitreport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.scheduler.ScheduledJobRunner;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** C23 방문 신고: 회원 신고 → 상인회 확인 요청 → 사장님 답변 → 상인회 결과 기록 (FR-STL-08). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class VisitReportApiTest {

    static final String PASSWORD = "password1";
    /** 2026-12-02 10:00 KST */
    static final Instant NOW = Instant.parse("2026-12-02T01:00:00Z");
    /** 2026-11-20 19:00 KST — 11월 예약 */
    static final String REASON = "사장님 카드 승인 내역과 신고 내용을 비교했습니다.";
    static final Instant NOVEMBER_VISIT = Instant.parse("2026-11-20T10:00:00Z");
    /** 2026-11-30 23:00 Asia/Seoul: 시작은 11월, 2시간 뒤 방문 처리하면 12월 */
    static final Instant MONTH_BOUNDARY = Instant.parse("2026-11-30T14:00:00Z");
    static final String MEMBER_NAME = "신고회원이름";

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
    VisitReportService service;
    @Autowired
    TransactionTemplate tx;

    @Autowired
    ScheduledJobRunner jobs;

    long regionId;
    long otherRegionId;
    long storeId;
    long otherStoreId;
    long customerId;
    long ownerAccountId;
    String memberLogin;
    String otherMemberLogin;
    String ownerLogin;
    String otherOwnerLogin;
    String associationLogin;
    String otherAssociationLogin;
    long visited;
    long autoCanceled;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        regionId = region("신고 권역");
        otherRegionId = region("신고 다른 권역");
        storeId = store(regionId, "신고 가게");
        otherStoreId = store(regionId, "신고 다른 가게");
        String suffix = String.valueOf(System.nanoTime());
        memberLogin = "vrmember" + suffix;
        long memberAccount = accountService.signupCustomer(memberLogin, PASSWORD, MEMBER_NAME, null, null).id();
        customerId = jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, memberAccount);
        otherMemberLogin = "vrother" + suffix;
        accountService.signupCustomer(otherMemberLogin, PASSWORD, "다른 회원", null, null);
        ownerLogin = "vrowner" + suffix;
        ownerAccountId = accountService.createOwner(storeId, ownerLogin, PASSWORD).id();
        otherOwnerLogin = "vrowner2" + suffix;
        accountService.createOwner(otherStoreId, otherOwnerLogin, PASSWORD);
        associationLogin = "vrassoc" + suffix;
        accountService.createAssociation(regionId, associationLogin, PASSWORD);
        otherAssociationLogin = "vrassoc2" + suffix;
        accountService.createAssociation(otherRegionId, otherAssociationLogin, PASSWORD);

        visited = reservation("visited", null, 30000);
        autoCanceled = reservation("canceled", "auto_canceled", null);
    }

    @AfterEach
    void clean() {
        clock.reset();
        jdbc.update("DELETE FROM notification WHERE type IN ('visit_report_check_requested', 'visit_report_updated')");
        jdbc.update("DELETE FROM visit_amount_correction WHERE reservation_id IN (SELECT id FROM reservation WHERE store_id IN (?, ?))",
                storeId, otherStoreId);
        jdbc.update("DELETE FROM visit_report WHERE reservation_id IN (SELECT id FROM reservation WHERE store_id IN (?, ?))",
                storeId, otherStoreId);
        jdbc.update("DELETE FROM reservation WHERE store_id IN (?, ?)", storeId, otherStoreId);
        jdbc.update("DELETE FROM settlement WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM customer WHERE account_id IN (SELECT id FROM account WHERE login_id LIKE 'vr%')");
        jdbc.update("DELETE FROM account WHERE login_id LIKE 'vr%'");
        jdbc.update("DELETE FROM store WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM region WHERE id IN (?, ?)", regionId, otherRegionId);
    }

    @Test
    void FR_STL_08_1_방문_처리된_예약에_금액_신고하면_접수되고_상인회_목록에_나온다() throws Exception {
        // 손님은 금액을 적지 않는다(11-29). 예전 화면이 claimedAmount를 보내도 읽지 않는다
        report(login(memberLogin), visited, Map.of("type", "amount", "claimedAmount", 25000))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("amount"))
                .andExpect(jsonPath("$.status").value("received"))
                .andExpect(jsonPath("$.claimedAmount").doesNotExist())
                .andExpect(jsonPath("$.acceptedAmount").isEmpty())
                .andExpect(jsonPath("$.monthConfirmed").value(false))
                .andExpect(jsonPath("$.reservationId").value(String.valueOf(visited)));
        assertThat(jdbc.queryForObject("SELECT claimed_amount FROM visit_report WHERE reservation_id = ?", Integer.class,
                visited)).isNull();

        mvc.perform(get("/api/v1/association/visit-reports").session(login(associationLogin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].status").value("received"))
                .andExpect(jsonPath("$.items[0].month").value("2026-11"));
        // 처리되지 않은 신고가 있으면 그 달 정산을 확정할 수 없다(FR-STL-05)
        mvc.perform(post("/api/v1/association/settlements/2026-11/confirm").session(login(associationLogin))
                .with(TestCsrf.csrf(mvc))).andExpect(status().isConflict());
    }

    @Test
    void FR_STL_08_2_그_달_정산이_확정되면_금액_미처리_신고_모두_거절() throws Exception {
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', ?)",
                regionId, utc(NOW));
        MockHttpSession member = login(memberLogin);

        report(member, visited, Map.of("type", "amount")).andExpect(status().isConflict());
        report(member, autoCanceled, Map.of("type", "not_processed")).andExpect(status().isConflict());
        assertThat(count()).isZero();
    }

    @Test
    void FR_STL_08_3_방문했어요는_자동_취소된_예약만() throws Exception {
        long confirmed = reservation("confirmed", null, null);
        long customerCanceled = reservation("canceled", "customer_canceled", null);
        MockHttpSession member = login(memberLogin);

        for (long id : new long[] {confirmed, visited, customerCanceled}) {
            report(member, id, Map.of("type", "not_processed")).andExpect(status().isConflict());
        }
        report(member, autoCanceled, Map.of("type", "amount")).andExpect(status().isConflict());
        report(member, autoCanceled, Map.of("type", "not_processed"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.claimedAmount").doesNotExist());
    }

    @Test
    void FR_STL_08_4_확인_요청_뒤_불인정하면_판정으로_끝나고_예약은_그대로() throws Exception {
        long reportId = reportId(report(login(memberLogin), visited, Map.of("type", "amount")));
        MockHttpSession association = login(associationLogin);

        // 확인 요청 전에는 결과를 기록할 수 없다
        result(association, reportId, "invalid").andExpect(status().isConflict());
        // 사장님은 확인 요청 전 신고를 보지 못한다
        mvc.perform(get("/api/v1/owner/visit-reports").session(login(ownerLogin))).andExpect(jsonPath("$.totalElements").value(0));

        mvc.perform(post("/api/v1/association/visit-reports/{id}/owner-check", reportId).session(association)
                        .with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("owner_check_requested"));
        String payload = jdbc.queryForObject("""
                SELECT payload FROM notification WHERE recipient_type = 'account' AND recipient_id = ?
                  AND type = 'visit_report_check_requested'""", String.class, ownerAccountId);
        assertThat(json.readValue(payload, Map.class))
                .isEqualTo(Map.of("visitReportId", String.valueOf(reportId), "reservationId", String.valueOf(visited)));

        MockHttpSession owner = login(ownerLogin);
        mvc.perform(get("/api/v1/owner/visit-reports").session(owner))
                .andExpect(jsonPath("$.items[*].id").value(Matchers.contains(String.valueOf(reportId))));
        reply(owner, reportId, "  영수증 확인 결과 30,000원이 맞습니다.  ", "  카드 승인 내역 30,000원  ")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownerReply").value("영수증 확인 결과 30,000원이 맞습니다."))
                .andExpect(jsonPath("$.ownerEvidence").value("카드 승인 내역 30,000원"))
                .andExpect(jsonPath("$.ownerRepliedAt").isNotEmpty());
        // 다시 내면 둘 다 고쳐 쓴다. 근거는 생략할 수 있다
        reply(owner, reportId, "영수증 확인 결과 30,000원이 맞습니다.", null)
                .andExpect(jsonPath("$.ownerEvidence").isEmpty());

        result(association, reportId, "invalid")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("done"))
                .andExpect(jsonPath("$.result").value("invalid"))
                .andExpect(jsonPath("$.handledAt").value(Matchers.startsWith("2026-12-02T01:00")))
                .andExpect(jsonPath("$.acceptedAmount").isEmpty())
                .andExpect(jsonPath("$.actionCompletedAt").isEmpty());
        result(association, reportId, "valid", 25000).andExpect(status().isConflict()); // 한 번 판정하면 끝
        reply(owner, reportId, "다시", null).andExpect(status().isConflict());

        // 금액 · 예약은 그대로, '맞음'이 아니므로 정정 · 늦은 방문 처리 대상이 아니다
        assertThat(jdbc.queryForMap("SELECT status, visit_amount FROM reservation WHERE id = ?", visited))
                .containsEntry("status", "visited").containsEntry("visit_amount", 30000);
        // 불인정은 조치 대기(action_pending)가 되지 않아 D25 대리 처리 대상이 아니다(위 status done · result invalid)
        mvc.perform(get("/api/v1/visit-reports/mine").session(login(memberLogin)))
                .andExpect(jsonPath("$.items[0].result").value("invalid"))
                .andExpect(jsonPath("$.items[0].acceptedAmount").isEmpty())
                .andExpect(jsonPath("$.items[0].ownerReply").doesNotExist())
                .andExpect(jsonPath("$.items[0].ownerEvidence").doesNotExist());
        // 판정 결과는 신고한 회원에게 알림(④)
        assertThat(updatedPayloads()).containsExactly(Map.of("visitReportId", String.valueOf(reportId),
                "reservationId", String.valueOf(visited), "status", "done", "result", "invalid"));

        // 그 달 정산이 확정되면 회원 · 상인회 · 사장님 모두 읽기 전용(⑥)
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', ?)",
                regionId, utc(NOW));
        mvc.perform(get("/api/v1/visit-reports/mine").session(login(memberLogin)))
                .andExpect(jsonPath("$.items[0].monthConfirmed").value(true));
        mvc.perform(get("/api/v1/association/visit-reports").session(association))
                .andExpect(jsonPath("$.items[0].monthConfirmed").value(true));
        mvc.perform(get("/api/v1/owner/visit-reports").session(owner))
                .andExpect(jsonPath("$.items[0].monthConfirmed").value(true));
    }

    @Test
    void 인정하면_조치_대기이고_상인회_대리_처리가_끝내야_완료된다() throws Exception {
        long reportId = reportId(report(login(memberLogin), autoCanceled, Map.of("type", "not_processed")));
        MockHttpSession association = login(associationLogin);
        ownerCheck(association, reportId);

        // 인정하면 인정 금액 필수, 불인정이면 넣지 않는다
        result(association, reportId, "valid", null).andExpect(status().isBadRequest());
        result(association, reportId, "invalid", 30000).andExpect(status().isBadRequest());
        result(association, reportId, "valid", 10_000_001).andExpect(status().isBadRequest());

        result(association, reportId, "valid", 28000)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("action_pending"))
                .andExpect(jsonPath("$.result").value("valid"))
                .andExpect(jsonPath("$.acceptedAmount").value(28000))
                .andExpect(jsonPath("$.actionCompletedAt").isEmpty());
        mvc.perform(get("/api/v1/visit-reports/mine").session(login(memberLogin)))
                .andExpect(jsonPath("$.items[0].status").value("action_pending"))
                .andExpect(jsonPath("$.items[0].acceptedAmount").value(28000));
        mvc.perform(get("/api/v1/association/visit-reports").param("status", "action_pending").session(association))
                .andExpect(jsonPath("$.totalElements").value(1));
        // 조치 전 신고는 그 달 정산 확정을 막는다
        mvc.perform(post("/api/v1/association/settlements/2026-11/confirm").session(association)
                .with(TestCsrf.csrf(mvc))).andExpect(status().isConflict());

        // D25 대리 처리가 같은 트랜잭션에서 찾고 끝낸다. 다시 끝내면 false(한 번만 반영)
        VisitReportService.Actionable actionable = tx.execute(t -> service.findActionable(reportId).orElseThrow());
        assertThat(actionable).isEqualTo(new VisitReportService.Actionable(autoCanceled, "not_processed", 28000));
        assertThat(tx.<Boolean>execute(t -> service.completeAction(reportId))).isTrue();
        assertThat(tx.<Boolean>execute(t -> service.completeAction(reportId))).isFalse();
        assertThat(tx.<java.util.Optional<VisitReportService.Actionable>>execute(t -> service.findActionable(reportId))).isEmpty();

        mvc.perform(get("/api/v1/visit-reports/mine").session(login(memberLogin)))
                .andExpect(jsonPath("$.items[0].status").value("done"))
                .andExpect(jsonPath("$.items[0].actionCompletedAt").isNotEmpty());
        // 판정 때 한 번, 조치 완료 때 한 번
        assertThat(updatedPayloads()).extracting(m -> m.get("status")).containsExactly("action_pending", "done");
    }

    @Test
    void 금액_신고의_인정_금액이_지금_방문_금액과_같으면_바로_끝난다() throws Exception {
        long reportId = reportId(report(login(memberLogin), visited, Map.of("type", "amount")));
        MockHttpSession association = login(associationLogin);
        ownerCheck(association, reportId);

        result(association, reportId, "valid", 30000)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("done"))
                .andExpect(jsonPath("$.result").value("valid"))
                .andExpect(jsonPath("$.acceptedAmount").value(30000))
                .andExpect(jsonPath("$.actionCompletedAt").isNotEmpty());
        assertThat(tx.<java.util.Optional<VisitReportService.Actionable>>execute(t -> service.findActionable(reportId))).isEmpty(); // 대리 처리할 것이 없다
        assertThat(jdbc.queryForObject("SELECT visit_amount FROM reservation WHERE id = ?", Integer.class, visited))
                .isEqualTo(30000);
    }

    @Test
    void 정정된_예약은_정정_뒤_금액이_지금_방문_금액이다() throws Exception {
        long reportId = reportId(report(login(memberLogin), visited, Map.of("type", "amount")));
        jdbc.update("""
                INSERT INTO visit_amount_correction (reservation_id, report_id, original_amount, corrected_amount,
                                                     fee_difference, settlement_month, created_at)
                VALUES (?, ?, 30000, 18000, 0, '2026-11', NOW(6))
                """, visited, reportId);
        MockHttpSession association = login(associationLogin);
        mvc.perform(get("/api/v1/association/visit-reports").session(association))
                .andExpect(jsonPath("$.items[0].visitAmount").value(18000));
        ownerCheck(association, reportId);

        // 인정 금액이 정정 뒤 금액과 같으면 고칠 것이 없어 바로 끝난다
        result(association, reportId, "valid", 18000)
                .andExpect(jsonPath("$.status").value("done"))
                .andExpect(jsonPath("$.visitAmount").value(18000));
        assertThat(jdbc.queryForObject("SELECT visit_amount FROM reservation WHERE id = ?", Integer.class, visited))
                .isEqualTo(30000);
    }

    @Test
    void D25_메서드는_트랜잭션_밖에서_부를_수_없다() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.completeAction(1L))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    @Test
    void FR_STL_08_5_상인회는_예약_정보만_보고_손님_이름_연락처는_없다() throws Exception {
        long reportId = reportId(report(login(memberLogin), visited, Map.of("type", "amount")));

        String body = mvc.perform(get("/api/v1/association/visit-reports").session(login(associationLogin)))
                .andExpect(jsonPath("$.items[0].id").value(String.valueOf(reportId)))
                .andExpect(jsonPath("$.items[0].storeName").value("신고 가게"))
                .andExpect(jsonPath("$.items[0].reservationNo").isNotEmpty())
                .andExpect(jsonPath("$.items[0].startAt").value(Matchers.startsWith("2026-11-20T10:00:00")))
                .andExpect(jsonPath("$.items[0].visitAmount").value(30000))
                .andExpect(jsonPath("$.items[0].monthConfirmed").value(false))
                .andExpect(jsonPath("$.items[0].ownerReply").isEmpty())
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(body).get("items").get(0).propertyNames())
                .containsExactlyInAnyOrder("id", "type", "status", "result", "storeId", "storeName", "reservationId",
                        "reservationNo", "startAt", "month", "monthConfirmed", "visitAmount", "acceptedAmount", "ownerReply",
                        "ownerEvidence", "ownerRepliedAt", "createdAt", "handledAt", "actionCompletedAt", "associationReason");
        assertThat(body).doesNotContain(MEMBER_NAME);
    }

    @Test
    void FR_STL_08_12_판단_근거는_필수이고_상인회만_본다() throws Exception {
        long reportId = reportId(report(login(memberLogin), visited, Map.of("type", "amount")));
        MockHttpSession association = login(associationLogin);
        // 판정 전에는 null(확인 요청 응답에도 칸은 있다)
        mvc.perform(post("/api/v1/association/visit-reports/{id}/owner-check", reportId).session(association)
                        .with(TestCsrf.csrf(mvc)))
                .andExpect(jsonPath("$.associationReason").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.associationReason").hasJsonPath());

        // 없음 · 공백만(전각 공백 포함) · 1,001자는 400, 판정은 저장되지 않는다
        for (String bad : new String[] {null, "   ", "\u3000\u3000", "가".repeat(1001)}) {
            result(association, reportId, "invalid", null, bad)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("invalid"));
        }
        assertThat(jdbc.queryForMap("SELECT status, result, association_reason FROM visit_report WHERE id = ?", reportId))
                .containsEntry("status", "owner_check_requested").containsEntry("result", null)
                .containsEntry("association_reason", null);

        // 앞뒤 공백을 뺀 1,000자는 받는다
        String thousand = "가".repeat(1000);
        result(association, reportId, "valid", 28000, "  " + thousand + "\u3000")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.associationReason").value(thousand));
        mvc.perform(get("/api/v1/association/visit-reports").session(association))
                .andExpect(jsonPath("$.items[0].associationReason").value(thousand));

        // 사장님 · 회원 응답에는 칸 자체가 없다
        mvc.perform(get("/api/v1/owner/visit-reports").session(login(ownerLogin)))
                .andExpect(jsonPath("$.items[0].id").value(String.valueOf(reportId)))
                .andExpect(jsonPath("$.items[0].associationReason").doesNotExist());
        mvc.perform(get("/api/v1/visit-reports/mine").session(login(memberLogin)))
                .andExpect(jsonPath("$.items[0].associationReason").doesNotExist());
    }

    @Test
    void FR_STL_08_15_근거_칸이_생기기_전_판정은_근거가_비어_있고_다른_칸은_그대로() throws Exception {
        long reportId = reportId(report(login(memberLogin), visited, Map.of("type", "amount")));
        jdbc.update("""
                UPDATE visit_report SET status = 'done', result = 'invalid', handled_at = ?, association_reason = NULL
                WHERE id = ?""", utc(NOW), reportId);

        mvc.perform(get("/api/v1/association/visit-reports").session(login(associationLogin)))
                .andExpect(jsonPath("$.items[0].status").value("done"))
                .andExpect(jsonPath("$.items[0].result").value("invalid"))
                .andExpect(jsonPath("$.items[0].handledAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].associationReason").value(Matchers.nullValue()));
    }

    @Test
    void 남의_예약_다른_권역_다른_가게는_404_같은_종류_다시_신고는_409() throws Exception {
        report(login(otherMemberLogin), visited, Map.of("type", "amount")).andExpect(status().isNotFound());
        long reportId = reportId(report(login(memberLogin), visited, Map.of("type", "amount")));
        report(login(memberLogin), visited, Map.of("type", "amount")).andExpect(status().isConflict());

        MockHttpSession otherAssociation = login(otherAssociationLogin);
        mvc.perform(get("/api/v1/association/visit-reports").session(otherAssociation))
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(post("/api/v1/association/visit-reports/{id}/owner-check", reportId).session(otherAssociation)
                .with(TestCsrf.csrf(mvc))).andExpect(status().isNotFound());

        mvc.perform(post("/api/v1/association/visit-reports/{id}/owner-check", reportId).session(login(associationLogin))
                .with(TestCsrf.csrf(mvc))).andExpect(status().isOk());
        reply(login(otherOwnerLogin), reportId, "남의 신고", null).andExpect(status().isNotFound());
    }

    @Test
    void FR_STL_05_14_월_경계_일반_방문은_방문_처리_달로_신고를_받고_그_달_확정을_막는다() throws Exception {
        // 11-30 23:00 시작 · 12-01 01:00 방문 처리(Asia/Seoul) → 귀속 월 12월(방문 처리 때 저장, D #427)
        long boundary = reservation("visited", null, 30000, MONTH_BOUNDARY);
        jdbc.update("UPDATE reservation SET visited_at = ?, settlement_month = '2026-12' WHERE id = ?",
                utc(MONTH_BOUNDARY.plusSeconds(7200)), boundary);
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', ?)",
                regionId, utc(NOW));

        // 11월이 확정됐어도 12월이 열려 있으면 받는다
        report(login(memberLogin), boundary, Map.of("type", "amount")).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/association/visit-reports").session(login(associationLogin)))
                .andExpect(jsonPath("$.items[0].reservationId").value(String.valueOf(boundary)))
                .andExpect(jsonPath("$.items[0].month").value("2026-12"))
                .andExpect(jsonPath("$.items[0].monthConfirmed").value(false));
        // 끝나지 않은 신고는 11월이 아니라 12월 확정을 막는다(정산 확정 쪽 계산, D)
        mvc.perform(get("/api/v1/association/settlements/2026-12").session(login(associationLogin)))
                .andExpect(jsonPath("$.unprocessedReportCount").value(1));

        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-12', 'confirmed', ?)",
                regionId, utc(NOW));
        mvc.perform(get("/api/v1/visit-reports/mine").session(login(memberLogin)))
                .andExpect(jsonPath("$.items[0].monthConfirmed").value(true));
    }

    @Test
    void FR_STL_05_16_월_경계_미방문_자동_취소는_예약_시작_달로_신고를_받는다() throws Exception {
        // 11-30 23:00 시작, 방문 처리 없이 자동 취소 → 귀속 월 11월(예약 시작 달)
        long first = reservation("canceled", "auto_canceled", null, MONTH_BOUNDARY);
        long second = reservation("canceled", "auto_canceled", null, MONTH_BOUNDARY);

        report(login(memberLogin), first, Map.of("type", "not_processed")).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/association/visit-reports").session(login(associationLogin)))
                .andExpect(jsonPath("$.items[0].reservationId").value(String.valueOf(first)))
                .andExpect(jsonPath("$.items[0].month").value("2026-11"));

        // 11월이 확정되면 12월이 열려 있어도 받지 않는다
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', ?)",
                regionId, utc(NOW));
        report(login(memberLogin), second, Map.of("type", "not_processed")).andExpect(status().isConflict());
    }

    @Test
    void FR_STL_09_15_휴업_자동_취소_가게_측_취소_예약은_미처리_신고를_받지_않는다() throws Exception {
        // 휴업 중 자동 취소는 가게 측 취소(store_rejected, D #423)로 남고 예약금을 전액 돌려준다
        long closed = reservation("canceled", "store_rejected", null);
        report(login(memberLogin), closed, Map.of("type", "not_processed")).andExpect(status().isConflict());
        assertThat(count()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, closed))
                .isEqualTo("canceled");
    }

    @Test
    void 역할_로그인_입력_검사() throws Exception {
        mvc.perform(post("/api/v1/reservations/{id}/visit-reports", visited).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"amount\"}"))
                .andExpect(status().isUnauthorized());
        report(login(ownerLogin), visited, Map.of("type", "amount")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/association/visit-reports").session(login(memberLogin))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/owner/visit-reports").session(login(associationLogin))).andExpect(status().isForbidden());

        MockHttpSession member = login(memberLogin);
        report(member, visited, Map.of("type", "wrong")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/association/visit-reports").param("status", "wrong").session(login(associationLogin)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/reservations/{id}/visit-reports", visited).session(member)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"amount\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("csrf_invalid"));
        assertThat(count()).isZero();
    }

    @Test
    void FR_STL_05_10_previousMonthPendingAllowsNextMonthReport() throws Exception {
        MockHttpSession member = login(memberLogin);
        MockHttpSession association = login(associationLogin);
        report(member, visited, Map.of("type", "amount")).andExpect(status().isCreated());
        long december = reservation("visited", null, 28000, NOW.minusSeconds(3600));
        jdbc.update("UPDATE reservation SET settlement_month = '2026-12' WHERE id = ?", december);

        report(member, december, Map.of("type", "amount")).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT settlement_month FROM reservation WHERE id = ?", String.class, december))
                .isEqualTo("2026-12");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visit_report WHERE reservation_id = ?", Integer.class, december))
                .isEqualTo(1);
        for (String month : List.of("2026-11", "2026-12")) {
            mvc.perform(get("/api/v1/association/settlements/{month}", month).session(association))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.unprocessedReportCount").value(1));
        }
        assertThat(settlementCount()).isZero();
    }

    @Test
    void FR_STL_05_11_gracePeriodAcceptsPreviousMonthReports() throws Exception {
        clock.setTo(Instant.parse("2026-12-04T15:00:00Z")); // December 5, KST.
        MockHttpSession member = login(memberLogin);
        report(member, visited, Map.of("type", "amount")).andExpect(status().isCreated());
        report(member, autoCanceled, Map.of("type", "not_processed")).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/association/visit-reports").session(login(associationLogin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[*].month").value(Matchers.everyItem(Matchers.is("2026-11"))))
                .andExpect(jsonPath("$.items[*].monthConfirmed").value(Matchers.everyItem(Matchers.is(false))));
        assertThat(count()).isEqualTo(2);
        assertThat(settlementCount()).isZero();
    }

    @Test
    void FR_STL_05_12_confirmedHistoryIsReadableAndMutationsAreRejected() throws Exception {
        MockHttpSession member = login(memberLogin);
        MockHttpSession association = login(associationLogin);
        MockHttpSession owner = login(ownerLogin);
        long unreported = reservation("visited", null, 28000);
        long id = reportId(report(member, visited, Map.of("type", "amount")));
        ownerCheck(association, id);
        reply(owner, id, "승인 금액 확인", "카드 승인 내역").andExpect(status().isOk());
        result(association, id, "invalid").andExpect(status().isOk());
        clock.setTo(Instant.parse("2026-12-07T15:00:00Z"));
        confirm(association).andExpect(status().isOk());
        Map<String, Object> before = jdbc.queryForMap("SELECT * FROM visit_report WHERE id = ?", id);
        int notificationsBefore = updatedPayloads().size();
        int allNotificationsBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE type IN ('visit_report_check_requested', 'visit_report_updated')",
                Integer.class);

        for (var view : List.of(Map.entry("/api/v1/visit-reports/mine", member),
                Map.entry("/api/v1/association/visit-reports", association),
                Map.entry("/api/v1/owner/visit-reports", owner))) {
            mvc.perform(get(view.getKey()).session(view.getValue())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].id").value(String.valueOf(id)))
                    .andExpect(jsonPath("$.items[0].monthConfirmed").value(true))
                    .andExpect(jsonPath("$.items[0].result").value("invalid"));
        }
        mvc.perform(post("/api/v1/association/visit-reports/{id}/owner-check", id).session(association)
                .with(TestCsrf.csrf(mvc))).andExpect(status().isConflict());
        result(association, id, "valid", 25000).andExpect(status().isConflict());
        reply(owner, id, "확정 후 답변 변경", "새 근거").andExpect(status().isConflict());
        report(member, unreported, Map.of("type", "amount")).andExpect(status().isConflict());
        assertThat(count()).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT * FROM visit_report WHERE id = ?", id)).isEqualTo(before);
        assertThat(updatedPayloads()).hasSize(notificationsBefore);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE type IN ('visit_report_check_requested', 'visit_report_updated')",
                Integer.class)).isEqualTo(allNotificationsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visit_amount_correction WHERE report_id = ?", Integer.class, id))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT visit_amount FROM reservation WHERE id = ?", Integer.class, visited))
                .isEqualTo(30000);
    }

    @Test
    void FR_STL_08_7_elapsedTimeAndScheduledJobsNeverAcceptUnansweredReports() throws Exception {
        MockHttpSession member = login(memberLogin);
        MockHttpSession association = login(associationLogin);
        long amount = reportId(report(member, visited, Map.of("type", "amount")));
        long missing = reportId(report(member, autoCanceled, Map.of("type", "not_processed")));
        ownerCheck(association, amount);
        ownerCheck(association, missing);
        List<Map<String, Object>> reservationsBefore = jdbc.queryForList(
                "SELECT id, status, visit_amount, visited_at, settlement_month FROM reservation WHERE store_id = ? ORDER BY id", storeId);
        int feesBefore = jdbc.queryForObject("SELECT COUNT(*) FROM referral_fee WHERE reservation_id IN (?, ?)",
                Integer.class, visited, autoCanceled);
        int correctionsBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM visit_amount_correction WHERE reservation_id IN (?, ?)",
                Integer.class, visited, autoCanceled);
        int settlementsBefore = settlementCount();
        List<Map<String, Object>> walletsBefore = jdbc.queryForList(
                "SELECT * FROM wallet WHERE (owner_type = 'store' AND owner_id = ?) OR (owner_type = 'fund' AND owner_id = ?) ORDER BY id", storeId, regionId);
        List<Map<String, Object>> walletTransactionsBefore = jdbc.queryForList("""
                SELECT t.* FROM wallet_tx t JOIN wallet w ON w.id = t.wallet_id
                WHERE (w.owner_type = 'store' AND w.owner_id = ?) OR (w.owner_type = 'fund' AND w.owner_id = ?) ORDER BY t.id
                """, storeId, regionId);
        for (String time : List.of("2026-12-08T01:00:00Z", "2027-01-08T01:00:00Z")) {
            clock.setTo(Instant.parse(time));
            assertThat(jobs.runAll()).isNotEmpty().doesNotContainValue(-1);
            for (long id : List.of(amount, missing)) {
                assertThat(jdbc.queryForMap("""
                        SELECT status, result, accepted_amount, owner_reply, owner_evidence,
                               owner_replied_at, handled_at, action_completed_at FROM visit_report WHERE id = ?
                        """, id)).containsEntry("status", "owner_check_requested")
                        .containsEntry("result", null).containsEntry("accepted_amount", null)
                        .containsEntry("owner_reply", null).containsEntry("owner_evidence", null)
                        .containsEntry("owner_replied_at", null).containsEntry("handled_at", null)
                        .containsEntry("action_completed_at", null);
            }
            assertThat(jdbc.queryForList(
                    "SELECT id, status, visit_amount, visited_at, settlement_month FROM reservation WHERE store_id = ? ORDER BY id", storeId))
                    .isEqualTo(reservationsBefore);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM referral_fee WHERE reservation_id IN (?, ?)",
                    Integer.class, visited, autoCanceled)).isEqualTo(feesBefore);
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM visit_amount_correction WHERE reservation_id IN (?, ?)",
                    Integer.class, visited, autoCanceled)).isEqualTo(correctionsBefore);
            assertThat(settlementCount()).isEqualTo(settlementsBefore);
            assertThat(jdbc.queryForList("SELECT * FROM wallet WHERE (owner_type = 'store' AND owner_id = ?) OR (owner_type = 'fund' AND owner_id = ?) ORDER BY id", storeId, regionId))
                    .isEqualTo(walletsBefore);
            assertThat(jdbc.queryForList("""
                    SELECT t.* FROM wallet_tx t JOIN wallet w ON w.id = t.wallet_id
                    WHERE (w.owner_type = 'store' AND w.owner_id = ?) OR (w.owner_type = 'fund' AND w.owner_id = ?) ORDER BY t.id
                    """, storeId, regionId)).isEqualTo(walletTransactionsBefore);
            confirm(association).andExpect(status().isConflict());
            assertThat(updatedPayloads()).isEmpty();
        }
        // 시간이 지나도 판정 주체는 상인회이며, 명시적 판정 때만 상태와 알림이 바뀐다.
        result(association, amount, "invalid").andExpect(status().isOk());
        assertThat(updatedPayloads()).hasSize(1);
    }

    private ResultActions confirm(MockHttpSession association) throws Exception {
        return mvc.perform(post("/api/v1/association/settlements/2026-11/confirm").session(association)
                .with(TestCsrf.csrf(mvc)));
    }

    private int settlementCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM settlement WHERE region_id = ?", Integer.class, regionId);
    }

    private long region(String name) {
        jdbc.update("INSERT INTO region (name) VALUES (?)", name);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long store(long region, String name) {
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, closed_days)
                VALUES (?, ?, 'cafe', 'center', 'approved', '10:00', '22:00', '')
                """, region, name);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long reservation(String status, String cancelReason, Integer visitAmount) {
        return reservation(status, cancelReason, visitAmount, NOVEMBER_VISIT);
    }

    private long reservation(String status, String cancelReason, Integer visitAmount, Instant startAt) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, cancel_reason,
                                         requested_at, visit_amount)
                VALUES (?, ?, ?, ?, 2, ?, ?, ?, ?)
                """, "V" + System.nanoTime() % 1_000_000_000L, storeId, customerId, utc(startAt), status, cancelReason,
                utc(startAt.minusSeconds(86_400)), visitAmount);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private int count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM visit_report WHERE reservation_id IN (SELECT id FROM reservation WHERE store_id = ?)",
                Integer.class, storeId);
    }

    private ResultActions report(MockHttpSession session, long reservationId, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/reservations/{id}/visit-reports", reservationId).session(session)
                .with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions result(MockHttpSession session, long reportId, String result) throws Exception {
        return result(session, reportId, result, null);
    }

    private ResultActions result(MockHttpSession session, long reportId, String result, Integer acceptedAmount)
            throws Exception {
        return result(session, reportId, result, acceptedAmount, REASON);
    }

    private ResultActions result(MockHttpSession session, long reportId, String result, Integer acceptedAmount,
                                 String reason) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("result", result);
        body.put("acceptedAmount", acceptedAmount);
        body.put("reason", reason);
        return mvc.perform(post("/api/v1/association/visit-reports/{id}/result", reportId).session(session)
                .with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private ResultActions reply(MockHttpSession session, long reportId, String reply, String evidence) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("reply", reply);
        body.put("evidence", evidence);
        return mvc.perform(post("/api/v1/owner/visit-reports/{id}/reply", reportId).session(session)
                .with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private void ownerCheck(MockHttpSession association, long reportId) throws Exception {
        mvc.perform(post("/api/v1/association/visit-reports/{id}/owner-check", reportId).session(association)
                .with(TestCsrf.csrf(mvc))).andExpect(status().isOk());
    }

    /** 신고한 회원에게 간 visit_report_updated 알림 payload, 오래된 것부터 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> updatedPayloads() {
        return jdbc.queryForList("""
                SELECT n.payload FROM notification n JOIN customer c ON c.account_id = n.recipient_id
                WHERE n.recipient_type = 'account' AND c.id = ? AND n.type = 'visit_report_updated' ORDER BY n.id
                """, String.class, customerId).stream().map(p -> (Map<String, Object>) json.readValue(p, Map.class)).toList();
    }

    private long reportId(ResultActions created) throws Exception {
        return Long.parseLong(json.readTree(created.andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString()).get("id").asString());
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

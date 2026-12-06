package com.alleycrm.recommend.referral;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.reservation.ReservationStateService;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 소개 판정 끝까지 확인(E15 #80, FR-STL-01, 05-policy 「소개 판정」). 손님은 실제 API로 기준 예약 → 정식 코스 제안(3.1) →
 * '다음 코스로 예약하기'(D12)를 하고, 사장님 방문 처리(D11)가 소개 확정 · 수수료(D15)로 이어지는지 본다.
 * 판정은 D12 단계 40(마감 · 소개 후보)과 D15(예약 건당 한 번 확정)가 하고, E15는 새 저장을 두지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, ReferralJudgementTest.FixedClockConfiguration.class})
@Transactional
class ReferralJudgementTest {

    private static final String PASSWORD = "password1";
    /** 2026-11-25 10:00 Asia/Seoul */
    private static final Instant NOW = Instant.parse("2026-11-25T01:00:00Z");
    /** 기준 예약: 2026-11-25 18:00 Asia/Seoul */
    private static final String BASE_START = "2026-11-25T09:00:00Z";
    /** 2026-11-25 23:59:59 Asia/Seoul — 마감 직전 */
    private static final Instant JUST_BEFORE_DEADLINE = Instant.parse("2026-11-25T14:59:59Z");
    /** 2026-11-26 00:00 Asia/Seoul — 마감 */
    private static final Instant DEADLINE = Instant.parse("2026-11-25T15:00:00Z");
    /** B 방문일: 2026-11-28 12:00 Asia/Seoul (기준 예약일보다 뒤) */
    private static final String B_START = "2026-11-28T03:00:00Z";
    /** 기준 예약을 옮긴 날: 2026-11-27 18:00 Asia/Seoul */
    private static final Instant CHANGED_BASE_START = Instant.parse("2026-11-27T09:00:00Z");
    /** 2026-11-26 12:00 Asia/Seoul — 원래 마감(11-25 끝)은 지났고 바뀐 마감(11-27 끝) 전 */
    private static final Instant AFTER_ORIGINAL_DEADLINE = Instant.parse("2026-11-26T03:00:00Z");

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        @Primary
        AppClock referralTestClock() {
            return new AppClock(Clock.fixed(NOW, ZoneOffset.UTC));
        }
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    @Autowired
    AppClock clock;

    @Autowired
    AccountService accounts;

    @Autowired
    ReservationStateService reservationStates;

    @Autowired
    EntityManager entityManager;

    long region;
    long storeA;
    long storeB;
    long customer;
    MockHttpSession member;
    long base;

    @BeforeEach
    void seed() throws Exception {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('소개 판정 권역')");
        storeA = store("A 카페", "cafe");
        storeB = store("B 디저트", "dessert");
        String loginId = "s" + System.nanoTime();
        long accountId = accounts.signupCustomer(loginId, PASSWORD, "회원", null, null).id();
        customer = jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, accountId);
        member = login(loginId);
        base = id(request(storeA, BASE_START, null, null, null).andExpect(status().isCreated()));
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void 마감_전에_다음_코스로_신청하면_소개_후보_제안_ID_기준_예약이_연결된다_FR_STL_01_1() throws Exception {
        long proposal = proposeB();
        clock.setTo(JUST_BEFORE_DEADLINE);

        long b = id(request(storeB, B_START, base, proposal, null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.fromRecommendation").value(true))
                .andExpect(jsonPath("$.senderStoreId").doesNotExist()));

        Map<String, Object> row = reservation(b);
        assertThat(row.get("course_proposal_id")).isEqualTo(proposal);
        assertThat(row.get("course_root_id")).isEqualTo(base);
        assertThat(row.get("sender_store_id")).isEqualTo(storeA);
    }

    @Test
    void 방문_완료_기준의_정식_카드와_탐색은_분리되고_같은_제안의_두_방문은_수수료_두_건과_수락_한_건() throws Exception {
        long storeC = store("C 주점", "pub");
        long storeD = store("D 서점", "bookstore");
        String associationId = "a" + System.nanoTime();
        accounts.createAssociation(region, associationId, PASSWORD);
        MockHttpSession association = login(associationId);
        MockHttpSession ownerA = owner(storeA);
        MockHttpSession ownerB = owner(storeB);
        clock.setTo(Instant.parse(BASE_START));
        recordVisit(ownerA, base).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("visited"))
                .andExpect(jsonPath("$.referralConfirmed").value(false));
        entityManager.flush();

        // 탐색에 B를 한 번 표시하고 실제 클릭한다. 정식 제안은 아직 0건이다.
        postJson("/api/v1/recommendation-exposures", member, Map.of("displayId", UUID.randomUUID().toString(),
                "baseStoreId", String.valueOf(storeA), "page", 0, "storeIds", List.of(String.valueOf(storeB))))
                .andExpect(status().isOk());
        postJson("/api/v1/store-clicks", member, Map.of("storeId", String.valueOf(storeB)))
                .andExpect(status().isNoContent());
        metrics(association, 0, 0, 0).andExpect(jsonPath("$.acceptance.rate").doesNotExist());

        clock.setTo(JUST_BEFORE_DEADLINE);
        mvc.perform(get("/api/v1/course-proposals").session(member).param("baseReservationId", String.valueOf(base)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baseStoreId").value(String.valueOf(storeA)))
                .andExpect(jsonPath("$.applyDeadline").value(DEADLINE.toString()))
                .andExpect(jsonPath("$.items[*].store.id").value(org.hamcrest.Matchers.containsInAnyOrder(
                        String.valueOf(storeB), String.valueOf(storeC), String.valueOf(storeD))));
        metrics(association, 0, 0, 0);

        List<String> shown = List.of(String.valueOf(storeC), String.valueOf(storeB), String.valueOf(storeD));
        var displayed = postJson("/api/v1/course-proposals", member,
                Map.of("baseReservationId", String.valueOf(base), "storeIds", shown))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].storeId").value(org.hamcrest.Matchers.contains(shown.toArray(String[]::new))))
                .andReturn();
        long proposal = json.readTree(displayed.getResponse().getContentAsString()).get("items").get(1)
                .get("courseProposalId").asLong();
        assertThat(jdbc.queryForObject("SELECT recommended_store_id FROM course_proposal WHERE id = ?", Long.class, proposal))
                .isEqualTo(storeB);
        metrics(association, 3, 0, 0);

        long first = id(request(storeB, B_START, base, proposal, null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.fromRecommendation").value(true)));
        long second = id(request(storeB, "2026-12-01T03:00:00Z", base, proposal, null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.fromRecommendation").value(true)));
        assertThat(reservation(first)).containsEntry("sender_store_id", storeA).containsEntry("course_proposal_id", proposal);
        assertThat(reservation(second)).containsEntry("sender_store_id", storeA).containsEntry("course_proposal_id", proposal);
        assertThat(feeCount(first)).isZero();
        assertThat(feeCount(second)).isZero();
        metrics(association, 3, 0, 0);

        clock.setTo(Instant.parse(B_START));
        recordVisit(ownerB, first).andExpect(status().isOk())
                .andExpect(jsonPath("$.referralConfirmed").value(true)).andExpect(jsonPath("$.referralFee").value(1200));
        entityManager.flush();
        metrics(association, 3, 1, 1200).andExpect(jsonPath("$.acceptance.rate").value(0.3333));

        assertThat(proposeB()).isEqualTo(proposal); // 기존 경로는 마감 뒤에도 표시할 수 있다.
        metrics(association, 3, 1, 1200);
        clock.setTo(Instant.parse("2026-12-01T03:00:00Z"));
        recordVisit(ownerB, second).andExpect(status().isOk()).andExpect(jsonPath("$.referralFee").value(1200));
        entityManager.flush();
        assertThat(feeCount(first)).isEqualTo(1);
        assertThat(feeCount(second)).isEqualTo(1);
        metrics(association, 3, 1, 1200).andExpect(jsonPath("$.acceptance.rate").value(0.3333));
        mvc.perform(get("/api/v1/association/settlements/2026-12").session(association))
                .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.totalFee").value(1200));
        mvc.perform(get("/api/v1/association/extra-metrics").session(association))
                .andExpect(status().isOk()).andExpect(jsonPath("$.funnel.exposures").value(1))
                .andExpect(jsonPath("$.funnel.clicks").value(1)).andExpect(jsonPath("$.funnel.visits").value(3))
                .andExpect(jsonPath("$.recommendationConversion.exposedPairs").value(1))
                .andExpect(jsonPath("$.recommendationConversion.convertedPairs").value(1));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1})
    void 방문_완료_기준은_마감_정각과_이후에도_제안_기록이_가능하고_예약은_일반_코스로_연결(long secondsAfterDeadline)
            throws Exception {
        clock.setTo(Instant.parse(BASE_START));
        recordVisit(owner(storeA), base).andExpect(status().isOk());
        entityManager.flush();
        clock.setTo(DEADLINE.plusSeconds(secondsAfterDeadline));
        long proposal = proposeB();

        long b = id(request(storeB, B_START, base, proposal, null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.courseRootId").value(String.valueOf(base)))
                .andExpect(jsonPath("$.fromRecommendation").value(false)));
        assertThat(reservation(b)).containsEntry("course_proposal_id", null).containsEntry("sender_store_id", null);
        assertThat(feeCount(b)).isZero();
    }

    @Test
    void 기준_예약일_당일이_지나_신청하면_소개가_아니다_FR_STL_01_2() throws Exception {
        long proposal = proposeB();
        clock.setTo(DEADLINE);

        long b = id(request(storeB, B_START, base, proposal, null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.fromRecommendation").value(false)));

        Map<String, Object> row = reservation(b);
        assertThat(row.get("course_proposal_id")).isNull();
        assertThat(row.get("sender_store_id")).isNull();
        confirmAndVisit(b);
        assertThat(feeCount(b)).isZero();
    }

    @Test
    void 쿠폰을_적용한_일반_예약은_쿠폰만_적용되고_소개가_아니다_FR_STL_01_3() throws Exception {
        proposeB(); // B를 정식 제안으로도 봤지만 '다음 코스로 예약하기'를 쓰지 않음
        long event = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + storeB + ", 'fixed_discount', 3000, 7, 10, 1, '2026-11-24 01:00:00')");
        LocalDateTime downloadedAt = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).minusHours(1);
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status)
                VALUES (?, ?, ?, ?, ?, 'downloaded')
                """, customer, event, storeB, downloadedAt, downloadedAt.plusDays(7));
        long coupon = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);

        long b = id(request(storeB, B_START, null, null, coupon).andExpect(status().isCreated())
                .andExpect(jsonPath("$.coupon.couponId").value(String.valueOf(coupon)))
                .andExpect(jsonPath("$.fromRecommendation").value(false)));
        confirmAndVisit(b);

        assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon)).isEqualTo("applied");
        assertThat(reservation(b).get("sender_store_id")).isNull();
        assertThat(feeCount(b)).isZero();
    }

    @Test
    void 기한_안에_신청하면_B_방문일이_기준_예약일보다_뒤여도_방문_처리로_확정_FR_STL_01_4() throws Exception {
        long b = courseReservationBeforeDeadline();

        visit(b);

        Map<String, Object> fee = jdbc.queryForMap("SELECT * FROM referral_fee WHERE reservation_id = ?", b);
        assertThat(fee.get("receiving_store_id")).isEqualTo(storeB);
        assertThat(fee.get("sender_store_id")).isEqualTo(storeA);
    }

    @Test
    void A_예약이_취소돼도_B가_방문하면_확정_B가_수수료를_내고_A_보낸_실적이_는다_FR_STL_01_5() throws Exception {
        long b = courseReservationBeforeDeadline();
        // A 예약이 가게 측 취소됨(예약 시각이 지나 사장님 취소 API는 못 쓰므로 상태만 바꾼다)
        jdbc.update("UPDATE reservation SET status = 'canceled', cancel_reason = 'store_rejected' WHERE id = ?", base);

        visit(b);

        assertThat(feeCount(b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM referral_fee WHERE reservation_id = ?", Integer.class, b))
                .isPositive();
        mvc.perform(get("/api/v1/owner/referral-stats").param("month", "2026-11").session(owner(storeA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sentCount").value(1))
                .andExpect(jsonPath("$.receivedCount").value(0));
        mvc.perform(get("/api/v1/owner/referral-stats").param("month", "2026-11").session(owner(storeB)))
                .andExpect(jsonPath("$.sentCount").value(0))
                .andExpect(jsonPath("$.receivedCount").value(1));
    }

    @Test
    void B_예약이_취소되면_소개가_아니다_FR_STL_01_6() throws Exception {
        long b = courseRequestBeforeDeadline();

        reservationStates.cancelByOwner(storeB, b, "가게 사정"); // 사장님 확정 취소(D28)

        assertThatThrownBy(() -> reservationStates.visit(storeB, b, 30000)).isInstanceOf(ApiException.class);
        assertThat(feeCount(b)).isZero();
    }

    @Test
    void 기준_예약일을_바꾸면_이미_신청한_B는_그대로이고_새_신청은_바뀐_날_당일까지_소개_후보_FR_STL_01_7() throws Exception {
        long storeC = store("C 주점", "pub");
        long b = courseRequestAt(storeB, B_START, NOW); // 11-25(원래 기준 예약일)에 B 신청

        // A 예약을 11-27로 변경, 바로 반영(FR-RSV-07, D28). 예약 2시간 전까지 바꿀 수 있는 가게
        jdbc.update("UPDATE store SET cancel_deadline_hours = 2 WHERE id = ?", storeA);
        reservationStates.change(customer, base, CHANGED_BASE_START, null);
        entityManager.flush(); // 실제로는 요청마다 커밋된다. 아래 JDBC 조회 · 추천 계산이 바뀐 날을 보게 한다
        assertThat(jdbc.queryForObject("SELECT DATE_FORMAT(start_at, '%Y-%m-%dT%H:%i:%sZ') FROM reservation WHERE id = ?",
                String.class, base)).isEqualTo(CHANGED_BASE_START.toString());

        // B는 신청 때(11-25 기준) 판정한 그대로
        Map<String, Object> rowB = reservation(b);
        assertThat(rowB.get("course_proposal_id")).isNotNull();
        assertThat(rowB.get("sender_store_id")).isEqualTo(storeA);
        confirmAndVisit(b);
        assertThat(feeCount(b)).isEqualTo(1);

        // 원래 마감이 지난 11-26에도 바뀐 기준 예약일(11-27) 당일까지는 소개 후보
        clock.setTo(AFTER_ORIGINAL_DEADLINE);
        mvc.perform(get("/api/v1/course-proposals").param("baseReservationId", String.valueOf(base)).session(member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applyDeadline").value("2026-11-27T15:00:00Z"));
        long c = courseRequestAt(storeC, "2026-11-28T06:00:00Z", AFTER_ORIGINAL_DEADLINE);
        Map<String, Object> rowC = reservation(c);
        assertThat(rowC.get("course_proposal_id")).isNotNull();
        assertThat(rowC.get("course_root_id")).isEqualTo(base);
        assertThat(rowC.get("sender_store_id")).isEqualTo(storeA);
    }

    @Test
    void 방문_처리를_두_번_시도해도_소개_수수료는_한_번_FR_STL_01_8() throws Exception {
        long b = courseReservationBeforeDeadline();
        visit(b);

        assertThatThrownBy(() -> reservationStates.visit(storeB, b, 30000)).isInstanceOf(ApiException.class);

        assertThat(feeCount(b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet_tx WHERE reservation_id = ?", Integer.class, b))
                .isEqualTo(2); // 가게 → 기금 한 번
    }

    // ---- 준비 ----

    /** 기준 예약의 정식 코스 제안을 조회하고 B를 그렸다고 기록(3.1). B의 제안 ID. */
    private long proposeB() throws Exception {
        return propose(storeB);
    }

    /** 기준 예약의 정식 코스 제안을 조회하고 그 가게를 그렸다고 기록(3.1). 그 가게의 제안 ID. */
    private long propose(long store) throws Exception {
        mvc.perform(get("/api/v1/course-proposals").param("baseReservationId", String.valueOf(base)).session(member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].store.id").value(org.hamcrest.Matchers.hasItem(String.valueOf(store))));
        String body = mvc.perform(post("/api/v1/course-proposals").session(member).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseReservationId\":\"" + base + "\",\"storeIds\":[\"" + store + "\"]}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(json.readTree(body).get("items").get(0).get("courseProposalId").asString());
    }

    /** 그 시각에 정식 제안을 보고 '다음 코스로 예약하기'로 신청한(바로 확정) 예약. */
    private long courseRequestAt(long store, String startAt, Instant at) throws Exception {
        clock.setTo(at);
        long proposal = propose(store);
        return id(request(store, startAt, base, proposal, null).andExpect(status().isCreated()));
    }

    /** FR-STL-01 #1처럼 마감 직전에 '다음 코스로 예약하기'로 신청한(바로 확정) 예약. */
    private long courseRequestBeforeDeadline() throws Exception {
        long proposal = proposeB();
        clock.setTo(JUST_BEFORE_DEADLINE);
        return id(request(storeB, B_START, base, proposal, null).andExpect(status().isCreated()));
    }

    /** 위 예약(신청과 함께 바로 확정, D28). */
    private long courseReservationBeforeDeadline() throws Exception {
        return courseRequestBeforeDeadline();
    }

    /** B 사장님 방문 처리(D11, 확정된 예약). 방문 처리 시각 제한은 없다. */
    private void visit(long reservationB) {
        reservationStates.visit(storeB, reservationB, 30000);
    }

    /** 확정 예약(D28)을 B 사장님이 방문 처리. */
    private void confirmAndVisit(long reservationB) {
        visit(reservationB);
    }

    private ResultActions request(long store, String startAt, Long rootId, Long proposalId, Long couponId)
            throws Exception {
        Map<String, Object> b = new HashMap<>();
        b.put("storeId", String.valueOf(store));
        b.put("startAt", startAt);
        b.put("partySize", 2);
        b.put("shareConsent", true);
        b.put("courseRootId", rootId == null ? null : String.valueOf(rootId));
        b.put("courseProposalId", proposalId == null ? null : String.valueOf(proposalId));
        b.put("couponId", couponId == null ? null : String.valueOf(couponId));
        return mvc.perform(post("/api/v1/reservations").session(member).with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(b)));
    }

    private Map<String, Object> reservation(long id) {
        return jdbc.queryForMap("SELECT course_proposal_id, course_root_id, sender_store_id FROM reservation WHERE id = ?", id);
    }

    private int feeCount(long reservation) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM referral_fee WHERE reservation_id = ?", Integer.class, reservation);
    }

    private long id(ResultActions result) throws Exception {
        return Long.parseLong(json.readTree(result.andReturn().getResponse().getContentAsString()).get("id").asString());
    }

    private ResultActions postJson(String path, MockHttpSession session, Object body) throws Exception {
        return mvc.perform(post(path).session(session).with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions recordVisit(MockHttpSession session, long reservation) throws Exception {
        return postJson("/api/v1/owner/reservations/" + reservation + "/visit", session, Map.of("visitAmount", 30000));
    }

    private ResultActions metrics(MockHttpSession association, int shown, int accepted, int novemberFee) throws Exception {
        return mvc.perform(get("/api/v1/association/success-metrics").session(association).param("month", "2026-11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.acceptance.shownProposals").value(shown))
                .andExpect(jsonPath("$.acceptance.acceptedProposals").value(accepted))
                .andExpect(jsonPath("$.referralFee.amount").value(novemberFee));
    }

    private long store(String name, String category) {
        return insert("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time,
                                   capacity_per_slot, booking_window_days)
                VALUES (%d, '%s', '%s', 'center', 'approved', '10:00', '22:00', 5, 7)
                """.formatted(region, name, category));
    }

    private MockHttpSession owner(long store) throws Exception {
        String loginId = "o" + System.nanoTime();
        accounts.createOwner(store, loginId, PASSWORD);
        return login(loginId);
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

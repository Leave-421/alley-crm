package com.alleycrm.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.coupon.service.CouponVisitService;
import java.time.Instant;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * F11 회귀(E28 #492, 12-04 최종 계약 6장 · 12장 「F11」). 방문 처리됐지만 사용 확인 전인 {@code applied} 쿠폰의 할인은 가게가
 * 휴업 · 운영 중단 · 최종 탈퇴해도 남아야 한다(FR-CPN-07, 05-policy 「가게 상태와 쿠폰」). 그래야 나중의 금액 정정이 같은
 * 할인으로 수수료를 다시 계산한다: 방문 12,000원 · 쿠폰 3,000원 → 수수료 (12,000 − 3,000) × 4% = 360원, 13,000원으로 정정하면
 * (13,000 − 3,000) × 4% = 400원이라 차액 40원. 할인이 사라지면 13,000 × 4% − 360 = 160원이 된다.
 *
 * <p>모든 단계는 실제 API(방문 처리 · 영업 상태 변경 · 탈퇴 · 상인회 대리 처리)로 부르고 각 요청은 따로 커밋된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class StoreStatusVisitDiscountTest {

    /** 2026-11-30 20:00 Asia/Seoul. 예약은 같은 날 19:00(10:00Z)이라 방문 처리할 수 있다. */
    static final Instant NOW = Instant.parse("2026-11-30T11:00:00Z");
    static final String PASSWORD = "password1";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    CouponVisitService couponVisit;
    @Autowired
    PasswordEncoder passwordEncoder;

    long region;
    long storeA;
    long storeB;
    long customer;
    MockHttpSession owner;
    MockHttpSession association;

    @BeforeEach
    void seed() throws Exception {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('권역')");
        storeA = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", 'A', 'cafe', 'center', 'approved')");
        storeB = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", 'B', 'pub', 'center', 'approved')");
        jdbc.update("INSERT INTO account (login_id, password_hash, role, store_id) VALUES ('ownerB', ?, 'owner', ?)", passwordEncoder.encode(PASSWORD), storeB);
        jdbc.update("INSERT INTO account (login_id, password_hash, role, region_id) VALUES ('assoc', ?, 'association', ?)", passwordEncoder.encode(PASSWORD), region);
        long acc = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('m1', 'x', 'customer')");
        customer = insert("INSERT INTO customer (type, account_id) VALUES ('member', " + acc + ")");
        owner = login("ownerB");
        association = login("assoc");
    }

    @AfterEach
    void clean() {
        clock.reset();
        jdbc.update("UPDATE reservation SET course_proposal_id = NULL");
        for (String t : new String[] {"visit_amount_correction", "visit_report", "notification", "referral_fee", "wallet_tx", "wallet",
                "coupon", "coupon_policy", "course_proposal", "settlement", "reservation", "setting", "customer", "account", "store",
                "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void 기준_가게_상태가_그대로면_12000원에서_13000원_정정_차액은_40원() throws Exception {
        long r = visitedWithCoupon("applied");

        correctTo(r, 13000).andExpect(status().isOk()).andExpect(jsonPath("$.feeDifference").value(40));
    }

    @Test
    void F11_방문_뒤_사용_확인_전_적용됨_쿠폰은_휴업해도_남고_정정_차액은_40원() throws Exception {
        long r = visitedWithCoupon("applied");
        long coupon = couponOf(r);

        pauseFromToday(); // 휴업은 휴업 일정으로만 정한다(C26, 상태 API의 새 휴업은 409). 오늘 시작한 일정 = 실제 휴업

        correctTo(r, 13000).andExpect(status().isOk()).andExpect(jsonPath("$.feeDifference").value(40));
        assertKeptWithDiscount(coupon, "applied");
    }

    @Test
    void F11_방문_뒤_사용_확인_전_적용됨_쿠폰은_운영_중단해도_남고_정정_차액은_40원() throws Exception {
        long r = visitedWithCoupon("applied");
        long coupon = couponOf(r);

        changeStatus("closed").andExpect(status().isOk());

        correctTo(r, 13000).andExpect(status().isOk()).andExpect(jsonPath("$.feeDifference").value(40));
        assertKeptWithDiscount(coupon, "applied");
    }

    /**
     * 최종 탈퇴는 예약이 있는 달의 정산이 확정돼야 해서(#401) 탈퇴 뒤 그 달 정정은 막힌다(D25). 그래서 정정 대신 같은 계산이 읽는
     * 할인(쿠폰 상태 · {@code discountFor})이 남는지 본다.
     */
    @Test
    void F11_방문_뒤_사용_확인_전_적용됨_쿠폰은_최종_탈퇴해도_남고_정정_계산이_같은_할인을_읽는다() throws Exception {
        long r = visitedWithCoupon("applied");
        long coupon = couponOf(r);
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', NOW(6))", region);

        mvc.perform(post("/api/v1/owner/store/withdrawal").with(TestCsrf.csrf(mvc)).session(owner))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/store-joins/{id}/withdraw", storeB).with(TestCsrf.csrf(mvc)).session(association))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.joinStatus").value("withdrawn"));

        assertKeptWithDiscount(coupon, "applied");
        assertThat(couponVisit.discountFor(r, 13000)).hasValueSatisfying(d -> assertThat(d.discountAmount()).isEqualTo(3000));
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM referral_fee WHERE reservation_id = ?", Integer.class, r)).isEqualTo(360);
    }

    @Test
    void 방문_전_확정_예약의_적용됨_쿠폰은_운영_중단_뒤_방문_처리해도_할인이_들어간다_FR_CPN_07_8() throws Exception {
        long r = referral("confirmed", null);
        long coupon = coupon(r, "applied");

        changeStatus("closed").andExpect(status().isOk());
        assertThat(statusOf(coupon)).isEqualTo("applied");

        mvc.perform(post("/api/v1/owner/reservations/" + r + "/visit").with(TestCsrf.csrf(mvc)).session(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"visitAmount\": 12000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.couponDiscountAmount").value(3000));
        assertKeptWithDiscount(coupon, "applied");
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM referral_fee WHERE reservation_id = ?", Integer.class, r)).isEqualTo(360);
    }

    @Test
    void 사용_완료_쿠폰은_운영_중단_뒤에도_정정_차액이_40원() throws Exception {
        long r = visitedWithCoupon("used");
        long coupon = couponOf(r);

        changeStatus("closed").andExpect(status().isOk());

        correctTo(r, 13000).andExpect(status().isOk()).andExpect(jsonPath("$.feeDifference").value(40));
        assertKeptWithDiscount(coupon, "used");
    }

    @Test
    void 늦은_방문으로_복원된_쿠폰도_운영_중단_뒤_정정_차액이_40원() throws Exception {
        long r = referral("canceled", "auto_canceled");
        long coupon = coupon(r, "apply_canceled");
        report(r, "not_processed");
        act(r, "not_processed", 12000).andExpect(status().isOk());
        assertThat(statusOf(coupon)).isEqualTo("applied");
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM referral_fee WHERE reservation_id = ?", Integer.class, r)).isEqualTo(360);
        report(r, "amount");

        changeStatus("closed").andExpect(status().isOk());

        correctTo(r, 13000).andExpect(status().isOk()).andExpect(jsonPath("$.feeDifference").value(40));
        assertKeptWithDiscount(coupon, "applied");
    }

    @Test
    void 운영_중단_뒤에도_일반_미방문_쿠폰은_늦은_방문으로_복원되고_할인이_들어간다() throws Exception {
        long r = referral("canceled", "auto_canceled");
        long coupon = coupon(r, "apply_canceled");
        changeStatus("closed").andExpect(status().isOk());
        assertThat(statusOf(coupon)).isEqualTo("apply_canceled");
        report(r, "not_processed");

        act(r, "not_processed", 12000).andExpect(status().isOk());

        assertKeptWithDiscount(coupon, "applied");
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM referral_fee WHERE reservation_id = ?", Integer.class, r)).isEqualTo(360);
    }

    // ---- 준비 ----

    /** 소개 예약(A → B)에 3,000원 가게 쿠폰을 적용하고 12,000원으로 방문 처리한다. 쿠폰은 status로 둔다(applied · used). */
    private long visitedWithCoupon(String couponStatus) throws Exception {
        long r = referral("confirmed", null);
        long coupon = coupon(r, "applied");
        mvc.perform(post("/api/v1/owner/reservations/" + r + "/visit").with(TestCsrf.csrf(mvc)).session(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"visitAmount\": 12000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.couponDiscountAmount").value(3000));
        if ("used".equals(couponStatus)) {
            mvc.perform(post("/api/v1/owner/reservations/" + r + "/coupon-use").with(TestCsrf.csrf(mvc)).session(owner))
                    .andExpect(status().isOk());
        }
        assertKeptWithDiscount(coupon, couponStatus);
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM referral_fee WHERE reservation_id = ?", Integer.class, r)).isEqualTo(360);
        report(r, "amount");
        return r;
    }

    private void assertKeptWithDiscount(long coupon, String expectedStatus) {
        assertThat(statusOf(coupon)).isEqualTo(expectedStatus);
        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(3000);
    }

    /** 오늘(KST) 시작한 휴업 일정: 저장값은 open이고 실제 상태는 휴업(C26) */
    private void pauseFromToday() {
        jdbc.update("UPDATE store SET closure_start_date = ? WHERE id = ?",
                java.time.LocalDate.ofInstant(NOW, java.time.ZoneId.of("Asia/Seoul")), storeB);
    }

    private ResultActions changeStatus(String businessStatus) throws Exception {
        return mvc.perform(put("/api/v1/owner/store/status").with(TestCsrf.csrf(mvc)).session(owner)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessStatus\":\"" + businessStatus + "\",\"reservationEnabled\":true}"));
    }

    private ResultActions correctTo(long r, int amount) throws Exception {
        return act(r, "amount", amount);
    }

    /** 상인회 대리 처리(D25). 그 예약 · 종류의 조치 대기 신고에 인정 금액을 넣고 처리한다. */
    private ResultActions act(long reservation, String type, int acceptedAmount) throws Exception {
        List<Long> ids = jdbc.queryForList("""
                SELECT id FROM visit_report WHERE reservation_id = ? AND type = ? AND status = 'action_pending'
                ORDER BY id DESC LIMIT 1
                """, Long.class, reservation, type);
        long reportId = ids.get(0);
        jdbc.update("UPDATE visit_report SET accepted_amount = ? WHERE id = ?", acceptedAmount, reportId);
        return mvc.perform(post("/api/v1/association/visit-reports/" + reportId + "/action").with(TestCsrf.csrf(mvc))
                .session(association));
    }

    /** 손님 신고를 '맞음'(조치 대기)으로 둔다. */
    private void report(long reservation, String type) {
        jdbc.update("""
                INSERT INTO visit_report (reservation_id, customer_id, type, status, result, handled_at, created_at)
                VALUES (?, ?, ?, 'action_pending', 'valid', NOW(6), NOW(6))
                """, reservation, customer, type);
    }

    private long referral(String status, String cancelReason) {
        long base = reservation(null, null, "confirmed", null, storeA);
        long proposal = insert("INSERT INTO course_proposal (base_reservation_id, recommended_store_id, first_shown_at) VALUES ("
                + base + ", " + storeB + ", NOW(6))");
        return reservation(proposal, storeA, status, cancelReason, storeB);
    }

    private long reservation(Long proposal, Long sender, String status, String cancelReason, long store) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, cancel_reason,"
                + " requested_at, course_proposal_id, sender_store_id) VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8)
                + "', " + store + ", " + customer + ", '2026-11-30 10:00:00', 2, '" + status + "', "
                + (cancelReason == null ? "NULL" : "'" + cancelReason + "'") + ", '2026-11-29 00:00:00', " + proposal + ", " + sender + ")");
    }

    /** 가게 B의 정액 3,000원 쿠폰(받은 지 하루, 기간 7일)을 그 예약에 status로 연결한다. */
    private long coupon(long reservation, String status) {
        long policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, total_quantity, issued_count, confirmed_at)"
                + " VALUES (" + storeB + ", 'fixed_discount', 3000, 10, 1, '2026-11-01 00:00:00')");
        return insert("INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status, reservation_id)"
                + " VALUES (" + customer + ", " + policy + ", " + storeB + ", '2026-11-29 00:00:00', '2026-12-06 00:00:00', '" + status
                + "', " + reservation + ")");
    }

    private long couponOf(long reservation) {
        return jdbc.queryForObject("SELECT id FROM coupon WHERE reservation_id = ?", Long.class, reservation);
    }

    private String statusOf(long coupon) {
        return jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon);
    }

    /** 실제 로그인 세션(영업 상태 · 탈퇴 · 사용 확인 API는 세션의 계정 정보를 읽는다). */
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

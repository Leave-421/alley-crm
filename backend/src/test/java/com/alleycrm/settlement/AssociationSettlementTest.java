package com.alleycrm.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** D17 월 정산 · 확정(FR-STL-05 #1 ~ #5). 수수료 행은 D15가 만드는 모양 그대로 넣는다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AssociationSettlementTest {

    static final Instant NOW = Instant.parse("2026-12-07T15:00:00Z"); // 2026-12-08 00:00 Asia/Seoul: 11월 유예기간이 막 끝남

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;

    @Autowired
    com.alleycrm.visitreport.VisitReportService reports;
    @Autowired
    SettlementService settlements;
    @Autowired
    org.springframework.transaction.PlatformTransactionManager txManager;

    long region;
    long other;
    long storeA;
    long storeB;
    long customer;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('권역')");
        other = insert("INSERT INTO region (name) VALUES ('다른 권역')");
        storeA = store(region, "A");
        storeB = store(region, "B");
        long otherStore = store(other, "X");
        jdbc.update("INSERT INTO account (login_id, password_hash, role, region_id) VALUES ('assoc1', 'x', 'association', ?)", region);
        jdbc.update("INSERT INTO account (login_id, password_hash, role, store_id) VALUES ('ownerB', 'x', 'owner', ?)", storeB);
        customer = insert("INSERT INTO customer (type, account_id) VALUES ('member', NULL)");
        // B가 11월에 낸 소개 수수료 2건(계산 금액 25,000 · 30,000), 11-30 방문 건 포함
        fee(storeB, storeA, "2026-11", 25000, 1000);
        fee(storeB, storeA, "2026-11", 30000, 1200);
        fee(storeB, storeA, "2026-12", 10000, 400);
        fee(otherStore, otherStore, "2026-11", 99000, 3960);
    }

    @AfterEach
    void clean() {
        clock.reset();
        jdbc.update("DELETE FROM notification");
        jdbc.update("DELETE FROM wallet_tx");
        for (String t : new String[] {"visit_report", "referral_fee", "settlement", "reservation", "customer", "account", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void FR_STL_05_1_3_방문_처리된_달로_집계하고_가게별_평균_방문_금액() throws Exception {
        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("assoc1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("aggregated"))
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.totalFee").value(2200))
                .andExpect(jsonPath("$.stores.length()").value(1)) // 다른 권역 제외
                .andExpect(jsonPath("$.stores[0].storeName").value("B"))
                .andExpect(jsonPath("$.stores[0].avgVisitAmount").value(27500))
                .andExpect(jsonPath("$.confirmableAt").value("2026-12-07T15:00:00Z"))
                .andExpect(jsonPath("$.canConfirm").value(true));
    }

    @Test
    void 다음_달_1일부터_7일까지는_신고_유예기간이라_확정할_수_없다() throws Exception {
        clock.setTo(Instant.parse("2026-12-07T14:59:59Z")); // 12-07 23:59:59 서울
        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("assoc1")))
                .andExpect(jsonPath("$.canConfirm").value(false))
                .andExpect(jsonPath("$.confirmableAt").value("2026-12-07T15:00:00Z"));
        mvc.perform(post("/api/v1/association/settlements/2026-11/confirm").with(TestCsrf.csrf(mvc)).with(user("assoc1")))
                .andExpect(status().isConflict());
    }

    @Test
    void FR_STL_05_2_방문_전에_취소된_소개_예약은_수수료가_없어_빠진다() throws Exception {
        insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, cancel_reason, requested_at)"
                + " VALUES ('CANCEL01', " + storeB + ", " + customer + ", '2026-11-20 09:00:00', 2, 'canceled', 'customer_canceled', '2026-11-19 00:00:00')");
        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("assoc1")))
                .andExpect(jsonPath("$.count").value(2));
    }

    @Test
    void FR_STL_05_4_확정하면_상태와_시각이_남고_잔액은_그대로() throws Exception {
        mvc.perform(post("/api/v1/association/settlements/2026-11/confirm").with(TestCsrf.csrf(mvc)).with(user("assoc1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("confirmed"))
                .andExpect(jsonPath("$.confirmedAt").value(org.hamcrest.Matchers.startsWith("2026-12-07T15:00:00")))
                .andExpect(jsonPath("$.canConfirm").value(false));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM referral_fee WHERE settlement_month = '2026-11' AND settlement_id IS NOT NULL"
                + " AND receiving_store_id = " + storeB, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet_tx", Integer.class)).isZero();

        // 두 번 확정하면 conflict
        mvc.perform(post("/api/v1/association/settlements/2026-11/confirm").with(TestCsrf.csrf(mvc)).with(user("assoc1")))
                .andExpect(status().isConflict());
    }

    @Test
    void FR_STL_05_5_처리되지_않은_신고가_있으면_확정_거절() throws Exception {
        long r = insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)"
                + " VALUES ('REPORT01', " + storeB + ", " + customer + ", '2026-11-15 09:00:00', 2, 'visited', '2026-11-14 00:00:00')");
        jdbc.update("INSERT INTO visit_report (reservation_id, customer_id, type, status, created_at) VALUES (?, ?, 'amount', 'received', NOW(6))", r, customer);

        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("assoc1")))
                .andExpect(jsonPath("$.unprocessedReportCount").value(1))
                .andExpect(jsonPath("$.canConfirm").value(false));
        mvc.perform(post("/api/v1/association/settlements/2026-11/confirm").with(TestCsrf.csrf(mvc)).with(user("assoc1")))
                .andExpect(status().isConflict());
    }

    @Test
    void 신고의_달은_수수료가_있으면_수수료의_정산_달이다() throws Exception {
        // 11월 30일 밤(서울) 예약을 12월에 방문 처리 → 수수료 · 귀속 월은 12월. 이 예약의 신고는 11월이 아니라 12월 확정을 막는다
        long r = insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, visit_amount, settlement_month)"
                + " VALUES ('REPORT02', " + storeB + ", " + customer + ", '2026-11-30 14:00:00', 2, 'visited', '2026-11-29 00:00:00', 10000, '2026-12')");
        jdbc.update("""
                INSERT INTO referral_fee (reservation_id, receiving_store_id, sender_store_id, visit_amount, coupon_discount,
                                          fee_base, fee_rate, fee_amount, coupon_cost, settlement_month)
                VALUES (?, ?, ?, 10000, 0, 10000, 0.04, 400, 0, '2026-12')
                """, r, storeB, storeA);
        jdbc.update("INSERT INTO visit_report (reservation_id, customer_id, type, status, created_at) VALUES (?, ?, 'amount', 'received', NOW(6))", r, customer);

        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("assoc1")))
                .andExpect(jsonPath("$.unprocessedReportCount").value(0));
        mvc.perform(get("/api/v1/association/settlements/2026-12").with(user("assoc1")))
                .andExpect(jsonPath("$.unprocessedReportCount").value(1));
    }

    @Test
    void 수수료가_없으면_신고의_달은_방문_처리한_달이고_방문_전이면_예약_시작_달이다() throws Exception {
        // 일반 예약: 11월 30일 밤 예약을 12월에 방문 처리 → 귀속 월 12월(12-01)
        long visited = insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, visit_amount, settlement_month)"
                + " VALUES ('REPORT03', " + storeB + ", " + customer + ", '2026-11-30 14:00:00', 2, 'visited', '2026-11-29 00:00:00', 10000, '2026-12')");
        // 미방문 자동 취소: 귀속 월 없음 → 예약 시작 달 11월
        long canceled = insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, cancel_reason, requested_at)"
                + " VALUES ('REPORT04', " + storeB + ", " + customer + ", '2026-11-30 14:00:00', 2, 'canceled', 'auto_canceled', '2026-11-29 00:00:00')");
        jdbc.update("INSERT INTO visit_report (reservation_id, customer_id, type, status, created_at) VALUES (?, ?, 'amount', 'received', NOW(6))", visited, customer);
        jdbc.update("INSERT INTO visit_report (reservation_id, customer_id, type, status, created_at) VALUES (?, ?, 'not_processed', 'received', NOW(6))", canceled, customer);

        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("assoc1")))
                .andExpect(jsonPath("$.unprocessedReportCount").value(1));
        mvc.perform(get("/api/v1/association/settlements/2026-12").with(user("assoc1")))
                .andExpect(jsonPath("$.unprocessedReportCount").value(1));
    }

    @Test
    void 끝나지_않은_달은_확정할_수_없고_사장님은_볼_수_없다() throws Exception {
        mvc.perform(post("/api/v1/association/settlements/2026-12/confirm").with(TestCsrf.csrf(mvc)).with(user("assoc1")))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("ownerB")))
                .andExpect(status().isForbidden());
    }

    @Test
    void FR_STL_05_13_신고가_먼저_권역을_잠가_저장하면_기다린_정산_확정은_미처리_신고로_거절() throws Exception {
        long account = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('m1', 'x', 'customer')");
        long member = insert("INSERT INTO customer (type, account_id) VALUES ('member', " + account + ")");
        long r = visitedNovember(member);
        com.alleycrm.account.AccountPrincipal me = new com.alleycrm.account.AccountPrincipal(account, "m1", "customer", null, null);

        // 신고 쪽: 실제 접수 경로(권역 잠금 → 예약 잠금 → 저장)를 탄 뒤 커밋 전에 잠시 버틴다
        java.util.concurrent.CountDownLatch saved = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CompletableFuture<Void> report = java.util.concurrent.CompletableFuture.runAsync(() ->
                new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(t -> {
                    reports.create(me, r, "amount");
                    saved.countDown();
                    sleep(800);
                }));
        assertThat(saved.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        // 확정: 권역 잠금을 기다렸다가, 커밋된 신고를 다시 읽고 거절해야 한다
        mvc.perform(post("/api/v1/association/settlements/2026-11/confirm").with(TestCsrf.csrf(mvc)).with(user("assoc1")))
                .andExpect(status().isConflict());
        report.get(5, java.util.concurrent.TimeUnit.SECONDS);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visit_report WHERE reservation_id = ?", Integer.class, r)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM settlement WHERE region_id = ? AND month = '2026-11' AND status = 'confirmed'",
                Integer.class, region)).isZero();
    }

    @Test
    void FR_STL_05_13_정산_확정이_먼저_잡고_커밋_전이면_신고는_기다렸다가_확정된_달로_거절() throws Exception {
        long account = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('m1', 'x', 'customer')");
        long member = insert("INSERT INTO customer (type, account_id) VALUES ('member', " + account + ")");
        long r = visitedNovember(member);

        // 확정 쪽: 실제 확정 경로(권역 잠금 → 미처리 신고 다시 조회 → 확정)를 탄 뒤 커밋 전에 잠시 버틴다
        org.springframework.transaction.support.TransactionTemplate readCommitted = new org.springframework.transaction.support.TransactionTemplate(txManager);
        readCommitted.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        java.util.concurrent.CountDownLatch confirmed = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CompletableFuture<Void> confirm = java.util.concurrent.CompletableFuture.runAsync(() ->
                readCommitted.executeWithoutResult(t -> {
                    settlements.confirm(region, "2026-11");
                    confirmed.countDown();
                    sleep(800);
                }));
        assertThat(confirmed.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        // 신고: 확정 커밋을 기다렸다가 확정된 달로 거절해야 한다. 이 순서는 권역 잠금과 확정 여부 잠금 읽기(SettlementLock.isConfirmed의
        // FOR UPDATE)가 함께 지킨다. 권역 잠금만 빼서는 실패하지 않으므로, 권역 잠금 자체는 신고 선점 테스트가 검증한다
        mvc.perform(post("/api/v1/reservations/" + r + "/visit-reports").with(TestCsrf.csrf(mvc)).with(customer(account))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"type\": \"amount\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.message").value("그 달 정산이 확정돼 신고를 받을 수 없습니다."));
        confirm.get(5, java.util.concurrent.TimeUnit.SECONDS);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visit_report WHERE reservation_id = ?", Integer.class, r)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM settlement WHERE region_id = ? AND month = '2026-11' AND status = 'confirmed'",
                Integer.class, region)).isEqualTo(1);
    }

    @Test
    void FR_STL_05_10_11월_정산_확정_전이고_미처리_신고가_있어도_12월_예약_방문_처리는_막히지_않는다() throws Exception {
        // 11월: 끝나지 않은 신고가 있어 확정할 수 없는 상태
        long novemberVisit = visitedNovember(customer);
        jdbc.update("INSERT INTO visit_report (reservation_id, customer_id, type, status, created_at) VALUES (?, ?, 'amount', 'received', NOW(6))",
                novemberVisit, customer);
        // 12월 7일 10:00(Asia/Seoul) 시작한 B 가게 확정 예약
        long december = insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, confirmed_at)"
                + " VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + storeB + ", " + customer
                + ", '2026-12-07 01:00:00', 2, 'confirmed', '2026-12-01 00:00:00', '2026-12-01 00:00:00')");

        mvc.perform(post("/api/v1/owner/reservations/" + december + "/visit").with(TestCsrf.csrf(mvc)).with(user("ownerB"))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"visitAmount\": 20000}"))
                .andExpect(status().isOk());

        java.util.Map<String, Object> row = jdbc.queryForMap("SELECT status, visit_amount, settlement_month FROM reservation WHERE id = ?", december);
        assertThat(row.get("status")).isEqualTo("visited");
        assertThat(((Number) row.get("visit_amount")).intValue()).isEqualTo(20000);
        assertThat(row.get("settlement_month")).isEqualTo("2026-12");
        // 11월은 여전히 확정 전이고 신고도 그대로
        mvc.perform(post("/api/v1/association/settlements/2026-11/confirm").with(TestCsrf.csrf(mvc)).with(user("assoc1")))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT status FROM visit_report WHERE reservation_id = ?", String.class, novemberVisit)).isEqualTo("received");
    }

    /** 회원의 11월 방문 예약(가게 B, 방문 금액 30,000) */
    private long visitedNovember(long member) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, visited_at,"
                + " visit_amount, settlement_month) VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + storeB + ", "
                + member + ", '2026-11-20 09:00:00', 2, 'visited', '2026-11-19 00:00:00', '2026-11-20 10:00:00', 30000, '2026-11')");
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor customer(long account) {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        new com.alleycrm.account.AccountPrincipal(account, "m1", "customer", null, null), null,
                        java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_customer"))));
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private long store(long r, String name) {
        return insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + r + ", '" + name + "', 'cafe', 'center', 'approved')");
    }

    private void fee(long receiving, long sender, String month, int base, int fee) {
        long r = insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, visited_at, visit_amount)"
                + " VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + receiving + ", " + customer
                + ", '" + month + "-10 09:00:00', 2, 'visited', '" + month + "-09 00:00:00', '" + month + "-10 10:00:00', " + base + ")");
        jdbc.update("""
                INSERT INTO referral_fee (reservation_id, receiving_store_id, sender_store_id, visit_amount, coupon_discount,
                                          fee_base, fee_rate, fee_amount, coupon_cost, settlement_month)
                VALUES (?, ?, ?, ?, 0, ?, 0.04, ?, 0, ?)
                """, r, receiving, sender, base, base, fee, month);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** D22 금액 정정 · D23 늦은 방문 처리(FR-STL-09 #1 ~ #5, FR-RSV-02 #4, 11-25 (5) · 11-27 (2)). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CorrectionAndLateVisitTest {

    /** 2026-11-30 20:00 Asia/Seoul */
    static final Instant NOW = Instant.parse("2026-11-30T11:00:00Z");
    /** 2026-12-03 12:00 Asia/Seoul: 11월 정산 확정 전 */
    static final Instant DEC_3 = Instant.parse("2026-12-03T03:00:00Z");

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    VisitAmountCorrectionService corrections;
    @Autowired
    com.alleycrm.reservation.ReservationStateService states;
    @Autowired
    com.alleycrm.wallet.FundBudgetService budgets;
    @Autowired
    org.springframework.transaction.PlatformTransactionManager txManager;

    long region;
    long storeA;
    long storeB;
    long customer;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('권역')");
        storeA = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", 'A', 'cafe', 'center', 'approved')");
        storeB = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", 'B', 'pub', 'center', 'approved')");
        jdbc.update("INSERT INTO account (login_id, password_hash, role, store_id) VALUES ('ownerB', 'x', 'owner', ?)", storeB);
        jdbc.update("INSERT INTO account (login_id, password_hash, role, region_id) VALUES ('assoc', 'x', 'association', ?)", region);
        long acc = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('m1', 'x', 'customer')");
        customer = insert("INSERT INTO customer (type, account_id) VALUES ('member', " + acc + ")");
    }

    @AfterEach
    void clean() {
        clock.reset();
        jdbc.update("UPDATE reservation SET course_proposal_id = NULL");
        for (String t : new String[] {"visit_amount_correction", "visit_report", "notification", "referral_fee", "wallet_tx", "wallet",
                "coupon_application", "coupon", "coupon_policy", "association_coupon_event", "course_proposal", "settlement", "reservation", "setting", "customer", "account", "store",
                "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void FR_STL_09_1_정정하면_원래_기록은_그대로_차액_400원이_가게에서_기금으로() throws Exception {
        long r = referral("confirmed", null);
        visit(r, 30000).andExpect(status().isOk());
        report(r, "amount", "valid");
        clock.setTo(DEC_3);

        correct(r, 40000).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("done"))
                .andExpect(jsonPath("$.type").value("amount"))
                .andExpect(jsonPath("$.beforeAmount").value(30000))
                .andExpect(jsonPath("$.afterAmount").value(40000))
                .andExpect(jsonPath("$.feeDifference").value(400))
                .andExpect(jsonPath("$.settlementMonth").value("2026-11"));

        assertThat(jdbc.queryForObject("SELECT visit_amount FROM reservation WHERE id = ?", Integer.class, r)).isEqualTo(30000);
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM referral_fee WHERE reservation_id = ?", Integer.class, r)).isEqualTo(1200);
        // 원래 기록은 그대로지만, 손님 내 예약의 '지금 방문 금액'은 정정 뒤 금액이다(신고 목록은 VisitReportApiTest)
        mvc.perform(get("/api/v1/reservations/mine").with(user("m1")))
                .andExpect(jsonPath("$..reservations[?(@.id == '" + r + "')].visitAmount").value(org.hamcrest.Matchers.contains(40000)));
        assertThat(balance("store", storeB)).isEqualTo(-1600);
        assertThat(balance("fund", region)).isEqualTo(1600);
        assertThat(count("SELECT COUNT(*) FROM wallet_tx WHERE type IN ('fee_difference_charged', 'fee_difference_deposited')")).isEqualTo(2);
        Long txId = jdbc.queryForObject("SELECT wallet_tx_id FROM visit_amount_correction WHERE reservation_id = ?", Long.class, r);
        assertThat(jdbc.queryForObject("SELECT type FROM wallet_tx WHERE id = ?", String.class, txId)).isEqualTo("fee_difference_charged");

        // #3: 차액은 원래 달(11월) 정산에 들어간다
        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("assoc")))
                .andExpect(jsonPath("$.totalFee").value(1600))
                .andExpect(jsonPath("$.stores[0].feeDifference").value(400));
        mvc.perform(get("/api/v1/owner/referral-fees").param("month", "2026-11").with(user("ownerB")))
                .andExpect(jsonPath("$.totalFee").value(1600))
                .andExpect(jsonPath("$.items[0].feeAmount").value(1200))
                .andExpect(jsonPath("$.items[0].feeDifference").value(400));

        // A-07: 기금 거래에 수수료를 낸 가게가 붙는다. 가게 지갑 응답에는 칸이 없다
        mvc.perform(get("/api/v1/wallets/me/transactions").with(user("assoc")))
                .andExpect(jsonPath("$.items[0].type").value("fee_difference_deposited"))
                .andExpect(jsonPath("$.items[0].storeId").value(String.valueOf(storeB)))
                .andExpect(jsonPath("$.items[0].storeName").value("B"))
                .andExpect(jsonPath("$.items[1].type").value("fund_deposited"))
                .andExpect(jsonPath("$.items[1].storeName").value("B"));
        mvc.perform(get("/api/v1/wallets/me/transactions").with(user("ownerB")))
                .andExpect(jsonPath("$.items[0].storeId").doesNotExist())
                .andExpect(jsonPath("$.items[0].storeName").doesNotExist());
    }

    @Test
    void 정정_금액이_줄면_차액을_기금에서_가게로_돌려준다() throws Exception {
        long r = referral("confirmed", null);
        visit(r, 30000).andExpect(status().isOk());
        report(r, "amount", "valid");

        correct(r, 20000).andExpect(status().isOk()).andExpect(jsonPath("$.feeDifference").value(-400));

        assertThat(balance("store", storeB)).isEqualTo(-800);
        assertThat(balance("fund", region)).isEqualTo(800);
        Long txId = jdbc.queryForObject("SELECT wallet_tx_id FROM visit_amount_correction WHERE reservation_id = ?", Long.class, r);
        assertThat(jdbc.queryForObject("SELECT type FROM wallet_tx WHERE id = ?", String.class, txId)).isEqualTo("fee_difference_refunded");
    }

    @Test
    void 기금이_모자라면_줄어든_정정은_거절되고_아무것도_남지_않는다() throws Exception {
        long r = referral("confirmed", null);
        visit(r, 30000).andExpect(status().isOk());
        report(r, "amount", "valid");
        jdbc.update("UPDATE wallet SET balance = 100 WHERE owner_type = 'fund' AND owner_id = ?", region);

        int txBefore = count("SELECT COUNT(*) FROM wallet_tx");
        correct(r, 20000).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("insufficient_balance"))
                .andExpect(jsonPath("$.error.message").value("상인회 기금이 부족하여 금액 정정을 진행할 수 없습니다.")); // D31: 손님 예약금 문구가 아니다

        assertThat(count("SELECT COUNT(*) FROM visit_amount_correction")).isZero();
        assertThat(balance("store", storeB)).isEqualTo(-1200);
        assertThat(balance("fund", region)).isEqualTo(100);
        assertThat(count("SELECT COUNT(*) FROM wallet_tx")).isEqualTo(txBefore);
        assertThat(jdbc.queryForObject("SELECT visit_amount FROM reservation WHERE id = ?", Integer.class, r)).isEqualTo(30000);
        assertThat(jdbc.queryForObject("SELECT status FROM visit_report WHERE reservation_id = ?", String.class, r)).isEqualTo("action_pending");
    }

    @Test
    void FR_STL_09_4_맞음_신고가_없거나_이미_쓴_신고면_정정_거절() throws Exception {
        long r = referral("confirmed", null);
        visit(r, 30000).andExpect(status().isOk());
        correct(r, 40000).andExpect(status().isNotFound());           // 신고 없음
        report(r, "amount", "invalid");
        correct(r, 40000).andExpect(status().isConflict());           // '아님'
        report(r, "not_processed", "valid");
        correct(r, 40000).andExpect(status().isConflict());           // 다른 종류
        report(r, "amount", "valid");
        correct(r, 40000).andExpect(status().isOk());
        correct(r, 50000).andExpect(status().isConflict());           // 신고 한 건에 정정 한 번
        assertThat(count("SELECT COUNT(*) FROM visit_amount_correction")).isEqualTo(1);
    }

    @Test
    void 소개가_아닌_예약은_정정_기록만_남고_돈은_움직이지_않는다() throws Exception {
        long r = reservation(null, null, "confirmed", null);
        visit(r, 30000).andExpect(status().isOk());
        report(r, "amount", "valid");

        correct(r, 40000).andExpect(status().isOk()).andExpect(jsonPath("$.feeDifference").value(0))
                .andExpect(jsonPath("$.settlementMonth").value("2026-11"));
        assertThat(count("SELECT COUNT(*) FROM wallet_tx")).isZero();
    }

    @Test
    void FR_STL_09_2_3_5_늦은_방문_처리는_자동_취소에서_방문으로_수수료는_원래_달_쿠폰은_적용됨으로() throws Exception {
        long r = referral("canceled", "auto_canceled");
        long coupon = applyCoupon(r, "apply_canceled");
        report(r, "not_processed", "valid");
        clock.setTo(DEC_3);

        lateVisit(r, 30000).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("done"))
                .andExpect(jsonPath("$.type").value("not_processed"))
                .andExpect(jsonPath("$.beforeAmount").doesNotExist())
                .andExpect(jsonPath("$.afterAmount").value(30000))
                .andExpect(jsonPath("$.actionCompletedAt").exists());

        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, r)).isEqualTo("visited");
        assertThat(jdbc.queryForObject("SELECT cancel_reason FROM reservation WHERE id = ?", String.class, r)).isNull();
        // 정액 5,000원 쿠폰: 25,000 × 4%
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM referral_fee WHERE reservation_id = ?", Integer.class, r))
                .isEqualTo(1000);
        assertThat(jdbc.queryForObject("SELECT status FROM visit_report WHERE reservation_id = ?", String.class, r))
                .isEqualTo("done");

        assertThat(jdbc.queryForObject("SELECT settlement_month FROM referral_fee WHERE reservation_id = ?", String.class, r))
                .isEqualTo("2026-11");
        // 예약의 귀속 월도 원래 예약 달(12월에 처리해도 11월, 12-01)
        assertThat(jdbc.queryForObject("SELECT settlement_month FROM reservation WHERE id = ?", String.class, r))
                .isEqualTo("2026-11");
        assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon)).isEqualTo("applied");
        assertThat(balance("store", storeB)).isEqualTo(-1000);
    }

    @Test
    void FR_RSV_02_4_맞음_미처리_신고가_없거나_자동_취소가_아니면_늦은_방문_처리_거절() throws Exception {
        long noReport = referral("canceled", "auto_canceled");
        lateVisit(noReport, 30000).andExpect(status().isNotFound());
        report(noReport, "not_processed", "invalid");
        lateVisit(noReport, 30000).andExpect(status().isConflict());

        long customerCanceled = referral("canceled", "customer_canceled");
        report(customerCanceled, "not_processed", "valid");
        lateVisit(customerCanceled, 30000).andExpect(status().isConflict());

        long confirmed = referral("confirmed", null);
        report(confirmed, "not_processed", "valid");
        lateVisit(confirmed, 30000).andExpect(status().isConflict());

        assertThat(count("SELECT COUNT(*) FROM referral_fee")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, noReport)).isEqualTo("canceled");
    }

    @Test
    void D25_인정됐지만_정정_늦은_방문이_안_된_신고가_있으면_정산_확정_불가_처리하면_가능() throws Exception {
        long visited = referral("confirmed", null);
        visit(visited, 30000).andExpect(status().isOk());
        report(visited, "amount", "valid");
        long canceled = referral("canceled", "auto_canceled");
        report(canceled, "not_processed", "valid");
        clock.setTo(Instant.parse("2026-12-07T15:00:00Z")); // 12-08 00:00 서울

        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("assoc")))
                .andExpect(jsonPath("$.unprocessedReportCount").value(2))
                .andExpect(jsonPath("$.canConfirm").value(false));
        correct(visited, 40000).andExpect(status().isOk());
        lateVisit(canceled, 30000).andExpect(status().isOk());
        mvc.perform(get("/api/v1/association/settlements/2026-11").with(user("assoc")))
                .andExpect(jsonPath("$.unprocessedReportCount").value(0))
                .andExpect(jsonPath("$.canConfirm").value(true));
    }

    @Test
    void D25_확정된_달은_정정_늦은_방문_처리를_막는다() throws Exception {
        long visited = referral("confirmed", null);
        visit(visited, 30000).andExpect(status().isOk());
        long canceled = referral("canceled", "auto_canceled");
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', NOW(6))", region);
        report(visited, "amount", "valid");
        report(canceled, "not_processed", "valid");

        correct(visited, 40000).andExpect(status().isConflict());
        lateVisit(canceled, 30000).andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM visit_amount_correction")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, canceled)).isEqualTo("canceled");
    }

    @Test
    void 예산이_반환된_상인회_쿠폰이_늦은_방문으로_복원되면_할인액만큼_기금에서_다시_잡는다() throws Exception {
        long r = referral("canceled", "auto_canceled");
        long coupon = associationCoupon(r);
        jdbc.update("INSERT INTO wallet (owner_type, owner_id, balance) VALUES ('fund', ?, 5000)", region);
        report(r, "not_processed", "valid");

        lateVisit(r, 30000).andExpect(status().isOk());

        assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon)).isEqualTo("applied");
        assertThat(jdbc.queryForObject("SELECT amount FROM wallet_tx WHERE type = 'fund_budget_reserved' AND reservation_id = ?",
                Long.class, r)).isEqualTo(-3000L);
        // 5,000 − 다시 잡은 3,000 + 소개 수수료 (30,000 − 3,000) × 4% = 1,080
        assertThat(balance("fund", region)).isEqualTo(3080);
    }

    @Test
    void 다시_잡을_기금이_모자라면_늦은_방문_처리_전체를_되돌린다() throws Exception {
        long r = referral("canceled", "auto_canceled");
        long coupon = associationCoupon(r);
        jdbc.update("INSERT INTO wallet (owner_type, owner_id, balance) VALUES ('fund', ?, 1000)", region);
        report(r, "not_processed", "valid");

        lateVisit(r, 30000).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("insufficient_balance"))
                .andExpect(jsonPath("$.error.message").value("상인회 기금이 부족하여 늦은 방문 처리를 진행할 수 없습니다."));

        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, r)).isEqualTo("canceled");
        assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon)).isEqualTo("apply_canceled");
        assertThat(count("SELECT COUNT(*) FROM referral_fee")).isZero();
        assertThat(balance("fund", region)).isEqualTo(1000);
    }

    @Test
    void D27_상인회_쿠폰_예약을_예산_반환_전에_정정하면_할인_기록과_수수료만_바뀌고_기금_예산_거래는_없다() throws Exception {
        long r = referral("confirmed", null);
        long coupon = appliedAssociationCoupon(r, false);
        visit(r, 30000).andExpect(status().isOk()); // 할인 3,000 · 수수료 (30,000 − 3,000) × 4% = 1,080
        report(r, "amount", "valid");

        correct(r, 2000).andExpect(status().isOk()).andExpect(jsonPath("$.feeDifference").value(-1080)); // 할인 2,000 → 수수료 0

        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(2000);
        Map<String, Object> h = jdbc.queryForMap("SELECT discount_before, discount_after, budget_wallet_tx_id FROM visit_amount_correction WHERE reservation_id = ?", r);
        assertThat(h.get("discount_before")).isEqualTo(3000);
        assertThat(h.get("discount_after")).isEqualTo(2000);
        assertThat(h.get("budget_wallet_tx_id")).isNull();
        assertThat(count("SELECT COUNT(*) FROM wallet_tx WHERE type IN ('fund_budget_released', 'fund_budget_reserved')")).isZero();
    }

    @Test
    void D27_예산_반환_뒤_정정으로_할인이_줄면_차이를_기금에_넣고_센_금액을_바꾼다() throws Exception {
        long r = referral("confirmed", null);
        long coupon = appliedAssociationCoupon(r, true);
        visit(r, 30000).andExpect(status().isOk());
        report(r, "amount", "valid");
        long fundBefore = balance("fund", region);

        correct(r, 2000).andExpect(status().isOk());

        // 수수료 차액 −1,080(기금 → 가게) + 할인 차액 +1,000(반환 때 3,000으로 셌는데 이제 2,000)
        assertThat(balance("fund", region)).isEqualTo(fundBefore - 1080 + 1000);
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(2000);
        Long budgetTx = jdbc.queryForObject("SELECT budget_wallet_tx_id FROM visit_amount_correction WHERE reservation_id = ?", Long.class, r);
        Map<String, Object> tx = jdbc.queryForMap("SELECT type, amount, reservation_id FROM wallet_tx WHERE id = ?", budgetTx);
        assertThat(tx.get("type")).isEqualTo("fund_budget_released");
        assertThat(((Number) tx.get("amount")).longValue()).isEqualTo(1000);
        assertThat(((Number) tx.get("reservation_id")).longValue()).isEqualTo(r);
    }

    @Test
    void D27_예산_반환_뒤_정정으로_할인이_늘면_기금에서_다시_잡고_모자라면_전부_되돌린다() throws Exception {
        long r = reservation(null, null, "confirmed", null); // 소개가 아닌 예약: 수수료 없이 할인 차액만
        long coupon = appliedAssociationCoupon(r, true);
        visit(r, 2000).andExpect(status().isOk()); // 할인 2,000
        jdbc.update("UPDATE coupon SET budget_counted_amount = 2000 WHERE id = ?", coupon); // 반환 때 2,000으로 셌다고 둔다
        report(r, "amount", "valid");
        jdbc.update("UPDATE wallet SET balance = 500 WHERE owner_type = 'fund' AND owner_id = ?", region);

        // 30,000으로 정정 → 할인 3,000. 기금에서 1,000을 다시 잡아야 하는데 500뿐
        int txBefore = count("SELECT COUNT(*) FROM wallet_tx");
        correct(r, 30000).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("insufficient_balance"))
                .andExpect(jsonPath("$.error.message").value("상인회 기금이 부족하여 금액 정정을 진행할 수 없습니다.")); // D31
        assertThat(count("SELECT COUNT(*) FROM wallet_tx")).isEqualTo(txBefore);
        assertThat(jdbc.queryForObject("SELECT visit_amount FROM reservation WHERE id = ?", Integer.class, r)).isEqualTo(2000);
        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(2000);
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(2000);
        assertThat(count("SELECT COUNT(*) FROM visit_amount_correction")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM visit_report WHERE reservation_id = ?", String.class, r)).isEqualTo("action_pending");
        assertThat(balance("fund", region)).isEqualTo(500);

        jdbc.update("UPDATE wallet SET balance = 5000 WHERE owner_type = 'fund' AND owner_id = ?", region);
        correct(r, 30000).andExpect(status().isOk()).andExpect(jsonPath("$.feeDifference").value(0));
        assertThat(balance("fund", region)).isEqualTo(4000);
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(3000);
    }

    @Test
    void FR_CPN_14_6_정정이_쿠폰_행사를_잠근_동안_예산_반환은_기다렸다가_정정된_할인액으로_센다() throws Exception {
        long r = referral("confirmed", null);
        long coupon = appliedAssociationCoupon(r, false); // 아직 반환 전, 예산 30,000
        visit(r, 30000).andExpect(status().isOk());       // 할인 3,000 · 수수료 1,080
        report(r, "amount", "valid");
        long reportId = jdbc.queryForObject("SELECT id FROM visit_report WHERE reservation_id = ?", Long.class, r);
        clock.setTo(DEC_3); // 행사 유효기간이 지났다

        // 정정: 쿠폰 → 행사 → 지갑을 잠근 채 잠시 버틴다. 그 사이 예산 반환이 시작된다
        java.util.concurrent.CountDownLatch locked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CompletableFuture<Void> correction = java.util.concurrent.CompletableFuture.runAsync(() ->
                new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(t -> {
                    corrections.correct(storeB, r, 2000, reportId); // 할인 2,000 · 수수료 0
                    locked.countDown();
                    try {
                        Thread.sleep(800);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
        assertThat(locked.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        java.util.concurrent.CompletableFuture<Integer> release = java.util.concurrent.CompletableFuture.supplyAsync(budgets::releaseDue);

        correction.get(10, java.util.concurrent.TimeUnit.SECONDS); // 교착 없이 끝난다
        assertThat(release.get(10, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(1);
        // 반환은 정정된 할인액(2,000)으로 센다: 30,000 − 2,000 = 28,000 반환. 옛 값(3,000)으로 세면 27,000
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(2000);
        assertThat(jdbc.queryForObject("SELECT amount FROM wallet_tx WHERE type = 'fund_budget_released' AND reservation_id IS NULL",
                Long.class)).isEqualTo(28_000L);
        // 정정은 반환 전에 커밋됐으므로 할인 차액 기금 거래는 없다
        assertThat(jdbc.queryForObject("SELECT budget_wallet_tx_id FROM visit_amount_correction WHERE reservation_id = ?", Long.class, r)).isNull();
    }

    @Test
    void 반환이_먼저_커밋된_뒤_정정이_이어져도_반환이_센_금액을_기준으로_차액을_한_번만() {
        long r = referral("confirmed", null);
        long coupon = appliedAssociationCoupon(r, false);
        recordVisit(r, 30000); // 할인 3,000
        long reportId = acceptedReport(r);
        clock.setTo(DEC_3);

        // 정정 트랜잭션이 먼저 시작해 읽기 기준 시점을 잡은 뒤, 예산 반환이 끝까지 커밋되고, 그다음 정정이 이어진다
        new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(t -> {
            jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon); // 반환 전 값(NULL)을 본 시점
            assertThat(budgets.releaseDue()).isEqualTo(1); // 다른 트랜잭션: 3,000으로 세고 27,000 반환
            corrections.correct(storeB, r, 2000, reportId);  // 할인 3,000 → 2,000
        });

        // 반환이 센 3,000을 기준으로 +1,000 한 번만. 옛 값(NULL)을 읽으면 2,000을 기금에서 다시 잡는다
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(2000);
        Long budgetTx = jdbc.queryForObject("SELECT budget_wallet_tx_id FROM visit_amount_correction WHERE reservation_id = ?", Long.class, r);
        assertThat(jdbc.queryForObject("SELECT amount FROM wallet_tx WHERE id = ?", Long.class, budgetTx)).isEqualTo(1000L);
        assertThat(count("SELECT COUNT(*) FROM wallet_tx WHERE type = 'fund_budget_reserved' AND reservation_id IS NOT NULL")).isZero();
    }

    @Test
    void 반환이_먼저_커밋된_뒤_할인액이_그대로인_정정이면_기금_거래가_없다() {
        long r = referral("confirmed", null);
        long coupon = appliedAssociationCoupon(r, false);
        recordVisit(r, 30000); // 할인 3,000(정액)
        long reportId = acceptedReport(r);
        clock.setTo(DEC_3);

        new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(t -> {
            jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon);
            assertThat(budgets.releaseDue()).isEqualTo(1);
            corrections.correct(storeB, r, 25000, reportId); // 할인은 그대로 3,000
        });

        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(3000);
        assertThat(jdbc.queryForObject("SELECT budget_wallet_tx_id FROM visit_amount_correction WHERE reservation_id = ?", Long.class, r)).isNull();
        assertThat(count("SELECT COUNT(*) FROM wallet_tx WHERE type IN ('fund_budget_reserved', 'fund_budget_released') AND reservation_id IS NOT NULL")).isZero();
    }

    @Test
    void 예산_반환_뒤_상인회_쿠폰_예약을_가게가_취소하면_반환_때_센_금액을_기금으로_돌려준다() throws Exception {
        long r = reservation(null, null, "confirmed", null); // 예약 시각 11-30 10:00 UTC, 지금 11-30 11:00 → 시각 전으로 옮긴다
        clock.setTo(Instant.parse("2026-11-29T00:00:00Z"));
        long coupon = appliedAssociationCoupon(r, true); // 반환 때 3,000으로 셌다 · 기금 10,000

        ownerPost(r, "cancel", "{\"reason\": \"재료 소진\"}").andExpect(status().isOk());

        assertThat(balance("fund", region)).isEqualTo(13_000);
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isNull();
        // 기금 거래 내역: 예산 조정 거래에는 가게 이름을 붙이지 않는다(수수료를 낸 가게처럼 보이지 않게)
        mvc.perform(get("/api/v1/wallets/me/transactions").with(user("assoc")))
                .andExpect(jsonPath("$.items[0].type").value("fund_budget_released"))
                .andExpect(jsonPath("$.items[0].storeName").doesNotExist());
    }

    @Test
    void 예산_반환_뒤_자동_취소되면_돌려주고_늦은_방문으로_복원되면_실제_할인액만큼_다시_잡는다() throws Exception {
        long r = referral("confirmed", null);
        long coupon = appliedAssociationCoupon(r, true); // 기금 10,000, 반환 때 3,000으로 셈
        clock.setTo(DEC_3); // 예약일(11-30) 다음 날이 끝남

        assertThat(states.autoCancelDue()).isEqualTo(2); // 소개한 쪽 기준 예약도 함께 자동 취소된다
        assertThat(balance("fund", region)).isEqualTo(13_000);
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isNull();

        report(r, "not_processed", "valid");
        lateVisit(r, 30000).andExpect(status().isOk());
        // 13,000 − 다시 잡은 3,000 + 소개 수수료 (30,000 − 3,000) × 4% = 1,080
        assertThat(balance("fund", region)).isEqualTo(11_080);
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(3000);
    }

    @Test
    void 정산_확정이_권역을_잠근_동안_기다린_대리_처리는_확정된_달을_보고_거절된다() throws Exception {
        long r = referral("confirmed", null);
        visit(r, 30000).andExpect(status().isOk());
        report(r, "amount", "valid");
        long reportId = jdbc.queryForObject("SELECT id FROM visit_report WHERE reservation_id = ?", Long.class, r);
        jdbc.update("UPDATE visit_report SET accepted_amount = 40000 WHERE id = ?", reportId);
        clock.setTo(DEC_3);

        // 확정 쪽: 권역을 잠그고 11월 확정 행을 넣은 채 잠시 버틴다
        java.util.concurrent.CountDownLatch locked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CompletableFuture<Void> confirm = java.util.concurrent.CompletableFuture.runAsync(() ->
                new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(t -> {
                    jdbc.queryForList("SELECT id FROM region WHERE id = ? FOR UPDATE", Long.class, region);
                    jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-11', 'confirmed', NOW(6))", region);
                    locked.countDown();
                    try {
                        Thread.sleep(800);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
        assertThat(locked.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        // 대리 처리: 잠그기 전에 조회부터 하고(읽기 기준 시점) 권역 잠금을 기다린다. 확정이 커밋된 뒤 그 확정을 봐야 한다
        mvc.perform(post("/api/v1/association/visit-reports/" + reportId + "/action").with(TestCsrf.csrf(mvc)).with(user("assoc")))
                .andExpect(status().isConflict());
        confirm.get(5, java.util.concurrent.TimeUnit.SECONDS);

        assertThat(count("SELECT COUNT(*) FROM visit_amount_correction")).isZero();
        assertThat(count("SELECT COUNT(*) FROM wallet_tx WHERE type LIKE 'fee_difference%'")).isZero();
    }

    @Test
    void FR_STL_09_7_다른_권역_상인회는_대리_처리할_수_없다_404() throws Exception {
        long r = referral("confirmed", null);
        visit(r, 30000).andExpect(status().isOk());
        long reportId = acceptedReport(r);
        jdbc.update("UPDATE visit_report SET accepted_amount = 40000 WHERE id = ?", reportId);
        long other = insert("INSERT INTO region (name) VALUES ('다른 권역')");
        jdbc.update("INSERT INTO account (login_id, password_hash, role, region_id) VALUES ('assoc2', 'x', 'association', ?)", other);
        clock.setTo(DEC_3);

        mvc.perform(post("/api/v1/association/visit-reports/" + reportId + "/action").with(TestCsrf.csrf(mvc)).with(user("assoc2")))
                .andExpect(status().isNotFound());
        assertThat(count("SELECT COUNT(*) FROM visit_amount_correction")).isZero();
        assertThat(count("SELECT COUNT(*) FROM wallet_tx WHERE type LIKE 'fee_difference%'")).isZero();
    }

    @Test
    void FR_STL_09_10_사장님은_정정_늦은_방문_대리_처리를_할_수_없다_403() throws Exception {
        long r = referral("canceled", "auto_canceled");
        report(r, "not_processed", "valid");
        long reportId = jdbc.queryForObject("SELECT id FROM visit_report WHERE reservation_id = ?", Long.class, r);
        jdbc.update("UPDATE visit_report SET accepted_amount = 30000 WHERE id = ?", reportId);
        clock.setTo(DEC_3);

        mvc.perform(post("/api/v1/association/visit-reports/" + reportId + "/action").with(TestCsrf.csrf(mvc)).with(user("ownerB")))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, r)).isEqualTo("canceled");
    }

    @Test
    void FR_STL_09_9_소개가_아닌_예약의_늦은_방문_처리는_방문으로만_바뀌고_수수료가_없다() throws Exception {
        long r = reservation(null, null, "canceled", "auto_canceled");
        report(r, "not_processed", "valid");
        clock.setTo(DEC_3);

        lateVisit(r, 30000).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("done"));
        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, r)).isEqualTo("visited");
        assertThat(count("SELECT COUNT(*) FROM referral_fee")).isZero();
        assertThat(count("SELECT COUNT(*) FROM wallet_tx")).isZero();
    }

    @Test
    void FR_STL_09_8_같은_대리_처리를_동시에_두_번_보내도_정정과_차액_거래는_한_번() throws Exception {
        long r = referral("confirmed", null);
        visit(r, 30000).andExpect(status().isOk());
        long reportId = acceptedReport(r);
        jdbc.update("UPDATE visit_report SET accepted_amount = 40000 WHERE id = ?", reportId);
        clock.setTo(DEC_3);

        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        java.util.function.Supplier<Integer> call = () -> {
            try {
                go.await();
                return mvc.perform(post("/api/v1/association/visit-reports/" + reportId + "/action").with(TestCsrf.csrf(mvc))
                        .with(user("assoc"))).andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        var a = java.util.concurrent.CompletableFuture.supplyAsync(call);
        var b = java.util.concurrent.CompletableFuture.supplyAsync(call);
        go.countDown();
        List<Integer> codes = List.of(a.get(10, java.util.concurrent.TimeUnit.SECONDS), b.get(10, java.util.concurrent.TimeUnit.SECONDS));

        assertThat(codes).contains(200);
        assertThat(codes.stream().filter(c -> c >= 500).count()).isZero();
        assertThat(count("SELECT COUNT(*) FROM visit_amount_correction")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM wallet_tx WHERE type IN ('fee_difference_charged', 'fee_difference_deposited')")).isEqualTo(2);
        assertThat(balance("store", storeB)).isEqualTo(-1600);
    }

    /** 방문 처리(API와 같은 서비스 경로, 커밋까지) */
    private void recordVisit(long r, int amount) {
        try {
            visit(r, amount).andExpect(status().isOk());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private long acceptedReport(long r) {
        report(r, "amount", "valid");
        return jdbc.queryForObject("SELECT id FROM visit_report WHERE reservation_id = ?", Long.class, r);
    }

    /** 정액 3,000원 상인회 쿠폰을 그 예약에 '적용됨'으로. released면 행사 예산을 이미 돌려줬고 반환 때 한 장 최대(3,000)로 셌다 */
    private long appliedAssociationCoupon(long reservation, boolean released) {
        long event = insert("INSERT INTO association_coupon_event (region_id, title, benefit_type, discount_amount, total_quantity, issued_count,"
                + " eligible_store_scope, issue_start_at, issue_end_at, valid_start_at, valid_end_at, reserved_budget, budget_released_at,"
                + " confirmed_at) VALUES (" + region + ", '행사', 'fixed_discount', 3000, 10, 1, 'all', '2026-11-01 00:00:00',"
                + " '2026-11-20 00:00:00', '2026-11-01 00:00:00', '2026-11-30 12:00:00', 30000, "
                + (released ? "'2026-11-30 12:00:00'" : "NULL") + ", '2026-11-01 00:00:00')");
        jdbc.update("INSERT INTO wallet (owner_type, owner_id, balance) VALUES ('fund', ?, 10000)", region);
        return insert("INSERT INTO coupon (customer_id, issuer_kind, association_event_id, downloaded_at, expires_at, status, reservation_id,"
                + " budget_counted_amount) VALUES (" + customer + ", 'association', " + event + ", '2026-11-10 00:00:00', '2026-11-30 12:00:00',"
                + " 'applied', " + reservation + ", " + (released ? "3000" : "NULL") + ")");
    }

    /** 정액 3,000원 상인회 쿠폰 행사(이미 끝나 예산 반환됨)의 쿠폰을 그 예약에 '적용 취소'로 */
    private long associationCoupon(long reservation) {
        long event = insert("INSERT INTO association_coupon_event (region_id, title, benefit_type, discount_amount, total_quantity, issued_count,"
                + " eligible_store_scope, issue_start_at, issue_end_at, valid_start_at, valid_end_at, reserved_budget, budget_released_at,"
                + " confirmed_at) VALUES (" + region + ", '행사', 'fixed_discount', 3000, 10, 1, 'all', '2026-11-01 00:00:00',"
                + " '2026-11-20 00:00:00', '2026-11-01 00:00:00', '2026-11-30 12:00:00', 30000, '2026-11-30 12:00:00', '2026-11-01 00:00:00')");
        return insert("INSERT INTO coupon (customer_id, issuer_kind, association_event_id, downloaded_at, expires_at, status, reservation_id)"
                + " VALUES (" + customer + ", 'association', " + event + ", '2026-11-10 00:00:00', '2026-11-30 12:00:00', 'apply_canceled', "
                + reservation + ")");
    }

    private long referral(String status, String cancelReason) {
        long base = reservation(null, null, "confirmed", null, storeA);
        long proposal = insert("INSERT INTO course_proposal (base_reservation_id, recommended_store_id, first_shown_at) VALUES ("
                + base + ", " + storeB + ", NOW(6))");
        return reservation(proposal, storeA, status, cancelReason);
    }

    private long reservation(Long proposal, Long sender, String status, String cancelReason) {
        return reservation(proposal, sender, status, cancelReason, storeB);
    }

    private long reservation(Long proposal, Long sender, String status, String cancelReason, long store) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, cancel_reason,"
                + " requested_at, course_proposal_id, sender_store_id) VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8)
                + "', " + store + ", " + customer + ", '2026-11-30 10:00:00', 2, '" + status + "', "
                + (cancelReason == null ? "NULL" : "'" + cancelReason + "'") + ", '2026-11-29 00:00:00', " + proposal + ", " + sender + ")");
    }

    private long applyCoupon(long reservation, String status) {
        long policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, total_quantity, issued_count, confirmed_at)"
                + " VALUES (" + storeB + ", 'fixed_discount', 5000, 10, 1, NOW(6))");
        return insert("INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status, reservation_id)"
                + " VALUES (" + customer + ", " + policy + ", " + storeB + ", NOW(6), NOW(6) + INTERVAL 30 DAY, '" + status + "', "
                + reservation + ")");
    }

    private void report(long reservation, String type, String result) {
        jdbc.update("""
                INSERT INTO visit_report (reservation_id, customer_id, type, status, result, handled_at, created_at)
                VALUES (?, ?, ?, ?, ?, NOW(6), NOW(6))
                """, reservation, customer, type, "valid".equals(result) ? "action_pending" : "done", result);
    }

    private ResultActions visit(long id, int amount) throws Exception {
        return ownerPost(id, "visit", "{\"visitAmount\": " + amount + "}");
    }

    private ResultActions lateVisit(long id, int amount) throws Exception {
        return act(id, "not_processed", amount);
    }

    private ResultActions correct(long id, int amount) throws Exception {
        return act(id, "amount", amount);
    }

    /** 상인회 대리 처리(D25). 그 예약 · 종류의 신고(조치 대기 우선)에 인정 금액을 넣고 처리한다. 신고가 없으면 없는 id(404) */
    private ResultActions act(long reservation, String type, int acceptedAmount) throws Exception {
        List<Long> ids = jdbc.queryForList("""
                SELECT id FROM visit_report WHERE reservation_id = ? AND type = ?
                ORDER BY status = 'action_pending' DESC, id DESC LIMIT 1
                """, Long.class, reservation, type);
        long reportId = ids.isEmpty() ? 0 : ids.get(0);
        jdbc.update("UPDATE visit_report SET accepted_amount = ? WHERE id = ? AND status = 'action_pending'", acceptedAmount, reportId);
        return mvc.perform(post("/api/v1/association/visit-reports/" + reportId + "/action").with(TestCsrf.csrf(mvc))
                .with(user("assoc")));
    }

    private ResultActions ownerPost(long id, String action, String body) throws Exception {
        return mvc.perform(post("/api/v1/owner/reservations/" + id + "/" + action).with(TestCsrf.csrf(mvc)).with(user("ownerB"))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private long balance(String type, long id) {
        Map<String, Object> row = jdbc.queryForList("SELECT balance FROM wallet WHERE owner_type = ? AND owner_id = ?", type, id)
                .stream().findFirst().orElse(Map.of("balance", 0L));
        return ((Number) row.get("balance")).longValue();
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

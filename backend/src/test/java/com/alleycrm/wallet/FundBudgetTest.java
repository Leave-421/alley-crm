package com.alleycrm.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.common.tx.TxToken;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** D20 공동 기금 예산 잡기 · 해제(FR-CPN-12, 기획 11-25 (5)): 기금은 마이너스가 될 수 없다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class FundBudgetTest {

    static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");

    @Autowired
    FundBudgetService budgets;
    @Autowired
    WalletService wallets;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    PlatformTransactionManager txManager;

    long region;
    WalletOwner fund;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('권역')");
        fund = WalletOwner.fund(region);
    }

    @AfterEach
    void clean() {
        clock.reset();
        for (String t : new String[] {"coupon", "wallet_tx", "wallet", "association_coupon_event", "reservation", "customer", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void 예산은_수량_곱하기_한_장_최대_할인액_만큼_기금에서_빠진다() {
        wallets.post(fund, WalletTxType.FUND_DEPOSITED, 100_000, null);
        long event = event("percent_discount", null, 20, 5000, 10);

        assertThat(budgets.reserve(event)).isEqualTo(50_000);

        assertThat(wallets.balance(fund)).isEqualTo(50_000);
        assertThat(jdbc.queryForObject("SELECT reserved_budget FROM association_coupon_event WHERE id = ?", Long.class, event)).isEqualTo(50_000);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet_tx WHERE type = 'fund_budget_reserved' AND association_event_id = ?",
                Integer.class, event)).isEqualTo(1);
    }

    @Test
    void 기금이_모자라면_거절하고_기금은_마이너스가_되지_않는다() {
        wallets.post(fund, WalletTxType.FUND_DEPOSITED, 30_000, null);
        long event = event("fixed_discount", 5000, null, null, 10);

        assertThatThrownBy(() -> budgets.reserve(event))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(ErrorCode.INSUFFICIENT_BALANCE);
        assertThat(wallets.balance(fund)).isEqualTo(30_000);
    }

    @Test
    void 가게만_마이너스가_될_수_있다() {
        assertThat(WalletOwner.store(1).mayGoNegative()).isTrue();
        assertThat(WalletOwner.fund(1).mayGoNegative()).isFalse();
        assertThat(WalletOwner.customer(1).mayGoNegative()).isFalse();
    }

    @Test
    void 유효기간이_끝나면_쓰지_않은_예산을_돌려주고_한_번만() {
        wallets.post(fund, WalletTxType.FUND_DEPOSITED, 100_000, null);
        long event = event("fixed_discount", 5000, null, null, 10);
        budgets.reserve(event); // 50,000
        long member = insert("INSERT INTO customer (type) VALUES ('member')");
        long member2 = insert("INSERT INTO customer (type) VALUES ('member')");
        long member3 = insert("INSERT INTO customer (type) VALUES ('member')");
        coupon(member, event, "used", 3000);      // 실제 3,000 깎음
        coupon(member2, event, "applied", null);  // 방문 전: 한 장 최대 5,000으로 잡아 둠
        coupon(member3, event, "expired", null);  // 안 씀

        assertThat(budgets.releaseDue()).isZero(); // 유효기간 전
        clock.setTo(Instant.parse("2026-12-10T00:00:00Z"));
        assertThat(budgets.releaseDue()).isEqualTo(1);

        assertThat(wallets.balance(fund)).isEqualTo(50_000 + 42_000);
        assertThat(budgets.releaseDue()).isZero();
    }

    @Test
    void 반환할_때_쿠폰마다_센_금액을_남긴다() {
        wallets.post(fund, WalletTxType.FUND_DEPOSITED, 100_000, null);
        long event = event("fixed_discount", 5000, null, null, 10);
        budgets.reserve(event);
        long used = coupon(member(), event, "used", 3000, null);
        long applied = coupon(member(), event, "applied", null, null);
        long expired = coupon(member(), event, "expired", null, null);

        clock.setTo(Instant.parse("2026-12-10T00:00:00Z"));
        budgets.releaseDue();

        assertThat(counted(used)).isEqualTo(3000);
        assertThat(counted(applied)).isEqualTo(5000); // 방문 전: 한 장 최대 할인액으로 셈
        assertThat(counted(expired)).isNull();
    }

    @Test
    void FR_CPN_14_5_한_행사_반환이_실패해도_다른_행사는_돌려주고_실패한_행사는_다음에_다시() {
        wallets.post(fund, WalletTxType.FUND_DEPOSITED, 100_000, null);
        long ok = event("fixed_discount", 5000, null, null, 4);
        budgets.reserve(ok); // 20,000
        // 정률인데 최대 할인액이 없는 행사 → 반환 계산이 실패한다. 실제로는 CHECK가 막으므로 이 테스트에서만 잠시 끈다
        jdbc.execute("ALTER TABLE association_coupon_event ALTER CHECK ck_acoupon_event_benefit NOT ENFORCED");
        long broken = 0;
        try {
            broken = event("percent_discount", null, 10, null, 1);
            jdbc.update("UPDATE association_coupon_event SET reserved_budget = 1000 WHERE id = ?", broken);
            coupon(member(), broken, "applied", null, null);

            clock.setTo(Instant.parse("2026-12-10T00:00:00Z"));
            assertThat(budgets.releaseDue()).isEqualTo(1);

            assertThat(released(ok)).isTrue();
            assertThat(released(broken)).isFalse();
            assertThat(wallets.balance(fund)).isEqualTo(100_000);
        } finally {
            jdbc.update("DELETE FROM coupon WHERE association_event_id = ?", broken);
            jdbc.update("DELETE FROM association_coupon_event WHERE id = ?", broken);
            jdbc.execute("ALTER TABLE association_coupon_event ALTER CHECK ck_acoupon_event_benefit ENFORCED");
        }
    }

    @Test
    void 반환_뒤_방문하면_센_금액과_실제_할인액의_차이만큼_돌려주고_한_번만() {
        wallets.post(fund, WalletTxType.FUND_DEPOSITED, 100_000, null);
        long event = event("fixed_discount", 5000, null, null, 10);
        budgets.reserve(event);
        long r = reservation();
        long c = coupon(member(), event, "applied", null, r);
        clock.setTo(Instant.parse("2026-12-10T00:00:00Z"));
        budgets.releaseDue(); // 50,000 − 5,000(최대 할인액으로 셈) = 45,000 반환 → 95,000

        jdbc.update("UPDATE coupon SET discount_applied = 2000 WHERE id = ?", c); // 방문: 실제 2,000 깎음
        assertThat(inTx(() -> budgets.syncCountedDiscount(r, WalletService.FUND_SHORT))).isEqualTo(3000);
        assertThat(inTx(() -> budgets.syncCountedDiscount(r, WalletService.FUND_SHORT))).isZero();

        assertThat(wallets.balance(fund)).isEqualTo(98_000);
        assertThat(counted(c)).isEqualTo(2000);
    }

    @Test
    void 반환_때_세지_않은_쿠폰이_늦은_방문으로_복원되면_실제_할인액만큼_다시_잡는다() {
        wallets.post(fund, WalletTxType.FUND_DEPOSITED, 100_000, null);
        long event = event("fixed_discount", 5000, null, null, 10);
        budgets.reserve(event);
        long r = reservation();
        long c = coupon(member(), event, "apply_canceled", null, r);
        clock.setTo(Instant.parse("2026-12-10T00:00:00Z"));
        budgets.releaseDue(); // 하나도 안 씀 → 50,000 반환 → 100,000

        jdbc.update("UPDATE coupon SET status = 'applied', discount_applied = 4000 WHERE id = ?", c); // 늦은 방문 복원
        assertThat(inTx(() -> budgets.syncCountedDiscount(r, WalletService.FUND_SHORT))).isEqualTo(-4000);

        assertThat(wallets.balance(fund)).isEqualTo(96_000);
    }

    @Test
    void 반환_전이면_방문해도_기금은_그대로() {
        wallets.post(fund, WalletTxType.FUND_DEPOSITED, 100_000, null);
        long event = event("fixed_discount", 5000, null, null, 10);
        budgets.reserve(event);
        long r = reservation();
        coupon(member(), event, "applied", 2000, r);

        assertThat(inTx(() -> budgets.syncCountedDiscount(r, WalletService.FUND_SHORT))).isZero();
        assertThat(wallets.balance(fund)).isEqualTo(50_000);
    }

    @Test
    void FR_CPN_14_6_반환이_쿠폰_잠금을_기다리는_동안_커밋된_할인액으로_센다() throws Exception {
        wallets.post(fund, WalletTxType.FUND_DEPOSITED, 100_000, null);
        long event = event("fixed_discount", 5000, null, null, 10);
        budgets.reserve(event);
        long r = reservation();
        long c = coupon(member(), event, "apply_canceled", null, r);
        clock.setTo(Instant.parse("2026-12-10T00:00:00Z"));

        // 늦은 방문: 쿠폰 → 행사를 잠근 채 쿠폰을 복원하고 잠시 버틴다. 그 사이 반환이 시작된다
        CountDownLatch locked = new CountDownLatch(1);
        CompletableFuture<Void> lateVisit = CompletableFuture.runAsync(() -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
            budgets.lockForReservation(r);
            jdbc.update("UPDATE coupon SET status = 'applied', discount_applied = 4000 WHERE id = ?", c);
            locked.countDown();
            sleep(800);
            budgets.syncCountedDiscount(r, WalletService.FUND_SHORT); // 아직 반환 전 → 기금 그대로
        }));
        assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Integer> release = CompletableFuture.supplyAsync(budgets::releaseDue);

        lateVisit.get(10, TimeUnit.SECONDS);
        assertThat(release.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        // 반환이 복원된 쿠폰(4,000)을 보고 46,000만 돌려준다. 예전처럼 옛 값을 읽으면 50,000을 돌려줘 기금이 4,000 부풀었다
        assertThat(wallets.balance(fund)).isEqualTo(96_000);
        assertThat(counted(c)).isEqualTo(4000);
    }

    @Test
    void 잠금은_트랜잭션_안에서만_쓰고_결과에_지금_트랜잭션_토큰이_담긴다() {
        long event = event("fixed_discount", 5000, null, null, 1);
        assertThatThrownBy(() -> budgets.lockCouponEvent(event)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(TxToken::current).isInstanceOf(IllegalStateException.class);

        boolean same = inTx(() -> {
            FundBudgetService.LockedCouponEvent e = budgets.lockCouponEvent(event);
            return e.tx() == TxToken.current() && e.tx().isCurrent() && e.perCouponMax() == 5000 && !e.budgetReleased();
        });
        assertThat(same).isTrue();
    }

    private <T> T inTx(java.util.function.Supplier<T> body) {
        return new TransactionTemplate(txManager).execute(s -> body.get());
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private long member() {
        return insert("INSERT INTO customer (type) VALUES ('member')");
    }

    private long reservation() {
        long store = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region
                + ", '가게', 'cafe', 'center', 'approved')");
        long customer = member();
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)"
                + " VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + store + ", " + customer
                + ", '2026-12-01 09:00:00', 2, 'confirmed', '2026-11-30 00:00:00')");
    }

    private Integer counted(long coupon) {
        return jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon);
    }

    private boolean released(long event) {
        return jdbc.queryForObject("SELECT budget_released_at IS NOT NULL FROM association_coupon_event WHERE id = ?",
                Boolean.class, event);
    }

    private long event(String type, Integer amount, Integer rate, Integer max, int qty) {
        jdbc.update("""
                INSERT INTO association_coupon_event (region_id, title, benefit_type, discount_amount, discount_rate, max_discount_amount,
                    total_quantity, eligible_store_scope, issue_start_at, issue_end_at, valid_start_at, valid_end_at, reserved_budget, confirmed_at)
                VALUES (?, '행사', ?, ?, ?, ?, ?, 'all', '2026-11-27 00:00:00', '2026-11-30 00:00:00', '2026-11-27 00:00:00', '2026-12-05 00:00:00', 0, NOW(6))
                """, region, type, amount, rate, max, qty);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void coupon(long customer, long event, String status, Integer discount) {
        coupon(customer, event, status, discount, null);
    }

    private long coupon(long customer, long event, String status, Integer discount, Long reservation) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, issuer_kind, association_event_id, downloaded_at, expires_at, status, discount_applied, reservation_id)
                VALUES (?, 'association', ?, NOW(6), '2026-12-05 00:00:00', ?, ?, ?)
                """, customer, event, status, discount, reservation);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

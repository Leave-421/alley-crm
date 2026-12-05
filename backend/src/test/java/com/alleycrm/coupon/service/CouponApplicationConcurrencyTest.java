package com.alleycrm.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.coupon.service.CouponApplicationService.Outcome;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.reservation.request.ReservationRequestBody;
import com.alleycrm.reservation.request.ReservationRequestService;
import com.alleycrm.wallet.FundBudgetService;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 쿠폰 적용 이력(E32)의 동시성 · 롤백. 테스트 트랜잭션 없이 실제로 커밋하고, 경합은 별도 스레드 · 별도 트랜잭션(별도 DB 연결)으로 만든다.
 * 한쪽이 잠금을 쥔 채 버티는 동안 다른 쪽을 시작해 실제로 기다리게 한다. 만든 행은 권역 · 손님 기준으로 지운다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CouponApplicationConcurrencyTest {

    /** 2026-11-27 10:00 Asia/Seoul */
    private static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    PlatformTransactionManager txManager;
    @Autowired
    CouponApplyService applyService;
    @Autowired
    CouponApplicationService applications;
    @Autowired
    CouponExpiryService expiryService;
    @Autowired
    ReservationStateService reservationStates;
    @Autowired
    ReservationRequestService requests;
    @Autowired
    FundBudgetService budgets;
    @Autowired
    WalletService wallets;
    @Autowired
    AccountService accountService;

    long region;
    long store;
    long policy;
    long customer;
    final List<Long> customers = new ArrayList<>();
    final List<String> logins = new ArrayList<>();

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('쿠폰 이력 동시성')");
        store = insert("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time,
                                   capacity_per_slot, booking_window_days)
                VALUES (%d, '동시성 가게', 'cafe', 'center', 'approved', '10:00', '22:00', 5, 7)
                """.formatted(region));
        policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + store + ", 'fixed_discount', 3000, 7, 10, 1, UTC_TIMESTAMP(6))");
        customer = member();
    }

    @AfterEach
    void clean() {
        clock.reset();
        String reservations = "SELECT id FROM reservation WHERE store_id = " + store;
        String ids = customers.isEmpty() ? "-1" : String.join(",", customers.stream().map(String::valueOf).toList());
        String wallets = "SELECT id FROM wallet WHERE (owner_type = 'fund' AND owner_id = " + region
                + ") OR (owner_type = 'customer' AND owner_id IN (" + ids + ")) OR (owner_type = 'store' AND owner_id = " + store + ")";
        for (String sql : new String[] {
                "DELETE FROM coupon_application WHERE coupon_id IN (SELECT id FROM coupon WHERE customer_id IN (" + ids + "))",
                "DELETE FROM share_consent WHERE reservation_id IN (" + reservations + ")",
                "DELETE FROM wallet_tx WHERE reservation_id IN (" + reservations + ") OR wallet_id IN (" + wallets + ")",
                "DELETE FROM wallet WHERE id IN (SELECT id FROM (" + wallets + ") w)",
                "DELETE FROM coupon WHERE customer_id IN (" + ids + ")",
                "DELETE FROM association_coupon_event WHERE region_id = " + region,
                "DELETE FROM coupon_policy WHERE store_id = " + store,
                "DELETE FROM customer_card WHERE store_id = " + store,
                "DELETE FROM reservation WHERE store_id = " + store,
                "DELETE FROM visitor WHERE customer_id IN (" + ids + ")",
                "DELETE FROM customer WHERE id IN (" + ids + ")",
                "DELETE FROM store WHERE id = " + store,
                "DELETE FROM region WHERE id = " + region}) {
            jdbc.update(sql);
        }
        for (String login : logins) {
            jdbc.update("DELETE FROM account WHERE login_id = ?", login);
        }
    }

    // ---- 경쟁 ----

    @Test
    void 같은_쿠폰을_두_예약에_동시에_적용하면_하나만_되고_이력도_하나다() throws Exception {
        long coupon = storeCoupon("downloaded", null);
        long r1 = reservation("confirmed");
        long r2 = reservation("confirmed");
        CyclicBarrier start = new CyclicBarrier(2);

        CompletableFuture<Boolean> a = CompletableFuture.supplyAsync(() -> applyHolding(start, coupon, r1));
        CompletableFuture<Boolean> b = CompletableFuture.supplyAsync(() -> applyHolding(start, coupon, r2));

        assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        long winner = linkOf(coupon);
        assertThat(winner).isIn(r1, r2);
        assertThat(history(coupon)).singleElement().satisfies(h -> {
            assertThat(h.get("reservation_id")).isEqualTo(winner);
            assertThat(h.get("released_at")).isNull();
        });
    }

    @Test
    void 같은_취소의_해제를_동시에_두_번_불러도_한_번만_풀린다() throws Exception {
        long r = reservation("canceled");
        long coupon = storeCoupon("apply_canceled", r);
        historyRow(coupon, r);
        CyclicBarrier start = new CyclicBarrier(2);

        long begin = System.nanoTime();
        CompletableFuture<Outcome> a = CompletableFuture.supplyAsync(() -> releaseHolding(start, r));
        CompletableFuture<Outcome> b = CompletableFuture.supplyAsync(() -> releaseHolding(start, r));

        assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(Outcome.RELEASED, Outcome.NOT_LINKED);
        // 두 번째는 첫 번째가 예약 잠금을 놓을 때까지(500ms) 기다린 뒤 자기 500ms를 버틴다 → 합쳐 1초 가까이 걸린다
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin)).isGreaterThanOrEqualTo(950);
        assertThat(statusOf(coupon)).isEqualTo("downloaded");
        assertThat(history(coupon)).singleElement().satisfies(h -> assertThat(h.get("release_reason")).isEqualTo("restored"));
    }

    @Test
    void 새_예약_적용이_잠금을_쥔_동안_이전_예약_해제를_다시_불러도_새_연결을_풀지_않는다() throws Exception {
        long first = reservation("canceled");
        long coupon = storeCoupon("apply_canceled", first);
        historyRow(coupon, first);
        assertThat(inTx(() -> applications.releaseForReuse(first)).outcome()).isEqualTo(Outcome.RELEASED);
        long second = reservation("confirmed");

        CountDownLatch applied = new CountDownLatch(1);
        CompletableFuture<Void> apply = CompletableFuture.runAsync(() -> inTx(() -> {
            applyService.checkForRequest(customer, coupon, store, NOW);
            applyService.applyToReservation(customer, coupon, second);
            applied.countDown();
            sleep(800);
            return null;
        }));
        assertThat(applied.await(10, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Outcome> retry = CompletableFuture.supplyAsync(() -> inTx(() -> applications.releaseForReuse(first)).outcome());

        apply.get(15, TimeUnit.SECONDS);
        assertThat(retry.get(15, TimeUnit.SECONDS)).isEqualTo(Outcome.NOT_LINKED);
        assertThat(linkOf(coupon)).isEqualTo(second);
        assertThat(statusOf(coupon)).isEqualTo("applied");
        List<Map<String, Object>> history = history(coupon);
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("released_at")).isNotNull();
        assertThat(history.get(1).get("reservation_id")).isEqualTo(second);
        assertThat(history.get(1).get("released_at")).isNull();
    }

    @Test
    void 해제가_커밋되기를_기다린_만료_작업은_되돌린_쿠폰을_본_뒤_만료한다() throws Exception {
        Instant expiresAt = NOW.plusSeconds(3600);
        long r = reservation("canceled");
        long coupon = storeCoupon("apply_canceled", r, expiresAt);
        historyRow(coupon, r);

        CountDownLatch released = new CountDownLatch(1);
        CompletableFuture<Outcome> release = CompletableFuture.supplyAsync(() -> inTx(() -> {
            Outcome o = applications.releaseForReuse(r).outcome();
            released.countDown();
            sleep(800);
            return o;
        }));
        assertThat(released.await(10, TimeUnit.SECONDS)).isTrue();
        clock.setTo(expiresAt); // 해제는 기한 전에 판단했고, 만료 작업은 기한이 된 뒤 돈다
        CompletableFuture<Integer> expire = CompletableFuture.supplyAsync(expiryService::expireDue);
        sleep(300);
        assertThat(expire.isDone()).as("만료 작업이 해제 트랜잭션의 쿠폰 잠금을 기다린다").isFalse();

        assertThat(release.get(15, TimeUnit.SECONDS)).isEqualTo(Outcome.RELEASED);
        assertThat(expire.get(15, TimeUnit.SECONDS)).isGreaterThanOrEqualTo(1);
        assertThat(statusOf(coupon)).isEqualTo("expired");
        assertThat(linkOf(coupon)).isNull();
        assertThat(history(coupon)).singleElement().satisfies(h -> assertThat(h.get("released_at")).isNotNull());
    }

    @Test
    void 상인회_쿠폰_적용이_잠금을_쥔_동안_예산_반환은_기다렸다가_적용된_쿠폰으로_센다() throws Exception {
        wallets.post(WalletOwner.fund(region), WalletTxType.FUND_DEPOSITED, 100_000, null);
        long event = associationEvent("2026-11-27 05:00:00");
        budgets.reserve(event);
        long coupon = associationCoupon(event, "downloaded", null, "2026-11-27 05:00:00");
        long r = reservation("confirmed");

        CountDownLatch applied = new CountDownLatch(1);
        CompletableFuture<Void> apply = CompletableFuture.runAsync(() -> inTx(() -> {
            applyService.checkForRequest(customer, coupon, store, NOW);
            applyService.applyToReservation(customer, coupon, r);
            applied.countDown();
            sleep(800);
            return null;
        }));
        assertThat(applied.await(10, TimeUnit.SECONDS)).isTrue();
        clock.setTo(Instant.parse("2026-11-27T06:00:00Z")); // 행사 유효기간 끝 뒤
        CompletableFuture<Integer> release = CompletableFuture.supplyAsync(budgets::releaseDue);
        sleep(300);
        assertThat(release.isDone()).as("예산 반환이 적용 트랜잭션의 쿠폰 잠금을 기다린다").isFalse();

        apply.get(15, TimeUnit.SECONDS);
        release.get(15, TimeUnit.SECONDS);
        assertThat(jdbc.queryForObject("SELECT budget_released_at IS NOT NULL FROM association_coupon_event WHERE id = ?",
                Boolean.class, event)).isTrue();
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon))
                .isEqualTo(5000);
        assertThat(wallets.balance(WalletOwner.fund(region))).isEqualTo(100_000 - 50_000 + 45_000);
        assertThat(history(coupon)).singleElement().satisfies(h -> assertThat(h.get("reservation_id")).isEqualTo(r));
    }

    // ---- 롤백 ----

    @Test
    void 이력을_남긴_뒤_예약_신청_트랜잭션이_실패하면_예약_쿠폰_이력이_모두_되돌아간다() {
        String login = memberLogin();
        long member = customers.get(customers.size() - 1);
        long coupon = storeCoupon(member, "downloaded", null, NOW.plusSeconds(86_400));
        ReservationRequestBody body = new ReservationRequestBody(String.valueOf(store), Instant.parse("2026-11-28T09:00:00Z"),
                2, null, true, null, String.valueOf(coupon), null, null);

        assertThatThrownBy(() -> inTx(() -> {
            requests.request(body, login);
            assertThat(history(coupon)).hasSize(1); // 같은 트랜잭션에서는 보인다
            throw new IllegalStateException("예약 신청 뒤 단계 실패 주입");
        })).hasMessageContaining("실패 주입");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservation WHERE store_id = ?", Integer.class, store)).isZero();
        assertThat(statusOf(coupon)).isEqualTo("downloaded");
        assertThat(linkOf(coupon)).isNull();
        assertThat(history(coupon)).isEmpty();
    }

    @Test
    void 이력_저장이_실패하면_예약_신청_전체가_실패하고_쿠폰도_그대로다() {
        String login = memberLogin();
        long member = customers.get(customers.size() - 1);
        long coupon = storeCoupon(member, "downloaded", null, NOW.plusSeconds(86_400));
        long stale = reservation("canceled");
        historyRow(coupon, stale); // 풀리지 않은 이력이 남은 비정상 상태 → 이력 저장 거절
        ReservationRequestBody body = new ReservationRequestBody(String.valueOf(store), Instant.parse("2026-11-28T09:00:00Z"),
                2, null, true, null, String.valueOf(coupon), null, null);

        assertThatThrownBy(() -> requests.request(body, login)).isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservation WHERE store_id = ? AND status = 'confirmed'",
                Integer.class, store)).isZero();
        assertThat(statusOf(coupon)).isEqualTo("downloaded");
        assertThat(linkOf(coupon)).isNull();
        assertThat(history(coupon)).hasSize(1);
    }

    @Test
    void 취소와_해제_뒤_예외가_나면_예약_쿠폰_이력이_모두_되돌아간다() {
        long r = reservation("confirmed");
        long coupon = storeCoupon("applied", r);
        historyRow(coupon, r);

        assertThatThrownBy(() -> inTx(() -> {
            reservationStates.cancelByCustomer(customer, r);
            assertThat(applications.releaseForReuse(r).outcome()).isEqualTo(Outcome.RELEASED);
            throw new IllegalStateException("해제 뒤 실패 주입");
        })).hasMessageContaining("실패 주입");

        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, r)).isEqualTo("confirmed");
        assertThat(statusOf(coupon)).isEqualTo("applied");
        assertThat(linkOf(coupon)).isEqualTo(r);
        assertThat(history(coupon)).singleElement().satisfies(h -> assertThat(h.get("released_at")).isNull());
    }

    @Test
    void 기금_반환_보정_뒤_실패하면_기금도_되돌아가고_성공하면_한_번만_반영된다() {
        wallets.post(WalletOwner.fund(region), WalletTxType.FUND_DEPOSITED, 100_000, null);
        long event = associationEvent("2026-12-20 00:00:00");
        long r = reservation("confirmed");
        long coupon = associationCoupon(event, "applied", r, "2026-12-20 00:00:00");
        historyRow(coupon, r);
        // 행사를 일찍 끝내 예산을 이미 돌려준 예외 경로: 쿠폰 몫 5,000을 셌다
        jdbc.update("UPDATE association_coupon_event SET budget_released_at = ? WHERE id = ?", NOW_UTC, event);
        jdbc.update("UPDATE coupon SET budget_counted_amount = 5000 WHERE id = ?", coupon);

        assertThatThrownBy(() -> inTx(() -> {
            reservationStates.cancelByCustomer(customer, r); // 기금 반환 보정 5,000 포함
            applications.releaseForReuse(r);
            throw new IllegalStateException("보정 뒤 실패 주입");
        })).hasMessageContaining("실패 주입");
        assertThat(wallets.balance(WalletOwner.fund(region))).isEqualTo(100_000);
        assertThat(jdbc.queryForObject("SELECT budget_counted_amount FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(5000);
        assertThat(linkOf(coupon)).isEqualTo(r);

        assertThat(inTx(() -> {
            reservationStates.cancelByCustomer(customer, r);
            return applications.releaseForReuse(r).outcome();
        })).isEqualTo(Outcome.RELEASED);
        assertThat(inTx(() -> applications.releaseForReuse(r).outcome())).isEqualTo(Outcome.NOT_LINKED);
        assertThat(inTx(() -> budgets.returnCountedOnCancel(r))).isZero();
        assertThat(wallets.balance(WalletOwner.fund(region))).isEqualTo(105_000);
        assertThat(statusOf(coupon)).isEqualTo("downloaded");
    }

    // ---- 준비 ----

    private boolean applyHolding(CyclicBarrier start, long coupon, long reservation) {
        try {
            return inTx(() -> {
                await(start);
                applyService.checkForRequest(customer, coupon, store, NOW);
                applyService.applyToReservation(customer, coupon, reservation);
                sleep(500);
                return true;
            });
        } catch (ApiException e) {
            return false;
        }
    }

    private Outcome releaseHolding(CyclicBarrier start, long reservation) {
        return inTx(() -> {
            await(start);
            Outcome o = applications.releaseForReuse(reservation).outcome();
            sleep(500);
            return o;
        });
    }

    private <T> T inTx(Supplier<T> body) {
        return new TransactionTemplate(txManager).execute(s -> body.get());
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private long member() {
        long id = insert("INSERT INTO customer (type) VALUES ('member')");
        customers.add(id);
        return id;
    }

    private String memberLogin() {
        String login = "hc" + System.nanoTime();
        accountService.signupCustomer(login, "password1", "회원", null, null);
        logins.add(login);
        customers.add(jdbc.queryForObject(
                "SELECT c.id FROM customer c JOIN account a ON a.id = c.account_id WHERE a.login_id = ?", Long.class, login));
        return login;
    }

    private long reservation(String status) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at) "
                + "VALUES ('" + UUID.randomUUID().toString().substring(0, 12) + "', " + store + ", " + customer + ", '"
                + NOW_UTC.plusDays(3) + "', 2, '" + status + "', '" + NOW_UTC.minusHours(1) + "')");
    }

    private long storeCoupon(String status, Long reservation) {
        return storeCoupon(status, reservation, NOW.plusSeconds(6 * 86_400));
    }

    private long storeCoupon(String status, Long reservation, Instant expiresAt) {
        return storeCoupon(customer, status, reservation, expiresAt);
    }

    private long storeCoupon(long owner, String status, Long reservation, Instant expiresAt) {
        LocalDateTime exp = LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status, reservation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, owner, policy, store, exp.minusDays(7), exp, status, reservation);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long associationEvent(String validEnd) {
        jdbc.update("""
                INSERT INTO association_coupon_event (region_id, title, benefit_type, discount_amount, total_quantity,
                    eligible_store_scope, issue_start_at, issue_end_at, valid_start_at, valid_end_at, reserved_budget, confirmed_at)
                VALUES (?, '행사', 'fixed_discount', 5000, 10, 'all', '2026-11-20 00:00:00', '2026-11-26 00:00:00',
                        '2026-11-20 00:00:00', ?, 0, NOW(6))
                """, region, validEnd);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long associationCoupon(long event, String status, Long reservation, String expiresAt) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, issuer_kind, association_event_id, downloaded_at, expires_at, status, reservation_id)
                VALUES (?, 'association', ?, ?, ?, ?, ?)
                """, customer, event, NOW_UTC.minusDays(1), expiresAt, status, reservation);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void historyRow(long coupon, long reservation) {
        jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at) VALUES (?, ?, ?)",
                coupon, reservation, NOW_UTC.minusHours(1));
    }

    private List<Map<String, Object>> history(long coupon) {
        return jdbc.queryForList("""
                SELECT reservation_id, released_at, release_reason FROM coupon_application WHERE coupon_id = ? ORDER BY id
                """, coupon);
    }

    private Long linkOf(long coupon) {
        return jdbc.queryForObject("SELECT reservation_id FROM coupon WHERE id = ?", Long.class, coupon);
    }

    private String statusOf(long coupon) {
        return jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

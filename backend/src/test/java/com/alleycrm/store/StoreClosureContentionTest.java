package com.alleycrm.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.reservation.Reservation;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.store.StoreClosureService.ClosurePreviewRequest;
import com.alleycrm.store.StoreClosureService.ClosurePutRequest;
import com.alleycrm.store.StoreClosureService.ClosureSummaryResponse;
import com.alleycrm.store.StoreClosureService.ClosureWriteResponse;
import com.alleycrm.wallet.FundBudgetService;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * C26 #490 휴업 쓰기의 경쟁 · 롤백(12-04 최종 계약 9장 · 12장 「동시성」, #52 잠금 순서 가게 → 예약 → 쿠폰 → 행사 → 지갑).
 * 한쪽이 트랜잭션 안에서 잠금을 쥔 채 멈추고, 다른 쪽이 기다리는지 · 기다린 뒤 최신 상태로 판단하는지 · 중복 처리가 없는지 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class StoreClosureContentionTest {

    static final String PASSWORD = "password1";
    /** 2026-12-04(금) 10:00 KST */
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
    @Autowired
    ReservationStateService states;
    @Autowired
    StoreClosureService closures;
    @Autowired
    FundBudgetService budgets;
    @Autowired
    PlatformTransactionManager txManager;

    TransactionTemplate tx;
    long regionId;
    long storeId;
    AccountPrincipal owner;
    long member;
    long guest;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        tx = new TransactionTemplate(txManager);
        regionId = insert("INSERT INTO region (name) VALUES ('휴업 경쟁 권역')");
        storeId = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, closed_days, capacity_per_slot,"
                + " cancel_deadline_hours) VALUES (" + regionId + ", '휴업 경쟁 가게', 'cafe', 'center', 'approved', '00:00', '23:59', '', 10, 2)");
        owner = accountService.createOwner(storeId, "cc-owner-" + System.nanoTime(), PASSWORD);
        long account = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('cc-member-" + System.nanoTime() + "', 'x', 'customer')");
        member = insert("INSERT INTO customer (type, account_id, name) VALUES ('member', " + account + ", '김회원')");
        guest = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '이손님', '01011112222')");
        wallets.post(WalletOwner.customer(member), WalletTxType.CHARGE, 100_000, null);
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
    void 휴업_저장이_가게를_쥐면_같은_날짜_새_예약은_기다렸다가_휴업을_보고_거절된다() throws Exception {
        Holder<ClosureWriteResponse> put = holdPut("2026-12-06", "2026-12-07");
        CompletableFuture<MvcResult> request = CompletableFuture.supplyAsync(() -> reserve("2026-12-06T03:00:00Z"));
        assertWaiting(request);
        put.release();

        assertThat(put.get().canceledCount()).isZero();
        assertThat(request.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(409); // slot_unavailable
        assertThat(count("SELECT COUNT(*) FROM reservation WHERE store_id = " + storeId)).isZero();
    }

    @Test
    void 휴업_저장이_가게를_쥐면_휴업_날짜로의_예약_변경은_기다렸다가_거절된다() throws Exception {
        long r = confirmed(member, "2026-12-05T03:00:00Z", 0);
        Holder<ClosureWriteResponse> put = holdPut("2026-12-06", "2026-12-07");
        CompletableFuture<Reservation> change = CompletableFuture.supplyAsync(
                () -> states.change(member, r, Instant.parse("2026-12-06T03:00:00Z"), null));
        assertWaiting(change);
        put.release();

        put.get();
        assertThatThrownBy(() -> change.get(10, TimeUnit.SECONDS)).cause()
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(ErrorCode.SLOT_UNAVAILABLE);
        assertThat(jdbc.queryForObject("SELECT start_at FROM reservation WHERE id = ?", java.time.LocalDateTime.class, r).getDayOfMonth())
                .isEqualTo(5);
    }

    @Test
    void 휴업_저장이_먼저면_같은_예약의_손님_취소는_기다렸다가_conflict_환불과_쿠폰_되돌림은_한_번() throws Exception {
        long r = confirmed(member, "2026-12-06T03:00:00Z", 20_000);
        long coupon = appliedStoreCoupon(r);
        Holder<ClosureWriteResponse> put = holdPut("2026-12-06", "2026-12-07");
        CompletableFuture<Reservation> cancel = CompletableFuture.supplyAsync(() -> states.cancelByCustomer(member, r));
        assertWaiting(cancel);
        put.release();

        assertThat(put.get().canceledCount()).isEqualTo(1);
        assertThatThrownBy(() -> cancel.get(10, TimeUnit.SECONDS)).cause()
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(ErrorCode.CONFLICT);
        assertThat(refunds()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM coupon_application WHERE coupon_id = " + coupon + " AND released_at IS NOT NULL")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon)).isEqualTo("downloaded");
    }

    @Test
    void 사장님_취소가_먼저면_휴업_저장은_기다렸다가_바뀐_대상으로_409_환불은_한_번() throws Exception {
        long r = confirmed(member, "2026-12-06T03:00:00Z", 20_000);
        String version = closures.preview(owner, new ClosurePreviewRequest("2026-12-06", null)).targetsVersion();
        Holder<Reservation> ownerCancel = hold(() -> states.cancelByOwner(storeId, r, "재료 소진"));
        CompletableFuture<ClosureWriteResponse> put = CompletableFuture.supplyAsync(
                () -> closures.put(owner, new ClosurePutRequest("2026-12-06", null, null, version)));
        assertWaiting(put);
        ownerCancel.release();

        ownerCancel.get();
        assertThatThrownBy(() -> put.get(10, TimeUnit.SECONDS)).cause()
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(ErrorCode.CONFLICT);
        assertThat(refunds()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT closure_start_date IS NULL FROM store WHERE id = ?", Boolean.class, storeId)).isTrue();
    }

    @Test
    void 휴업_저장_중에도_이미_시작한_예약의_방문_처리는_교착_없이_끝난다() throws Exception {
        long started = confirmed(member, "2026-12-04T00:30:00Z", 0); // 오늘 09:30 시작(휴업 대상 아님)
        confirmed(guest, "2026-12-06T03:00:00Z", 10_000);
        Holder<ClosureWriteResponse> put = holdPut("2026-12-06", null);
        CompletableFuture<Reservation> visit = CompletableFuture.supplyAsync(() -> states.visit(storeId, started, 15_000));
        Thread.sleep(300);
        put.release();

        assertThat(put.get().canceledCount()).isEqualTo(1);
        assertThat(visit.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo("visited");
    }

    @Test
    void 휴업_저장과_행사_예산_반환은_같은_방향으로_잠가_교착_없이_차례로_끝난다() throws Exception {
        long r = confirmed(member, "2026-12-06T03:00:00Z", 0);
        long event = insert("""
                INSERT INTO association_coupon_event (region_id, title, benefit_type, discount_amount, total_quantity, issued_count,
                    eligible_store_scope, issue_start_at, issue_end_at, valid_start_at, valid_end_at, reserved_budget, confirmed_at)
                VALUES (%d, '골목 할인', 'fixed_discount', 5000, 10, 1, 'all', '2026-11-20 00:00:00', '2026-11-30 00:00:00',
                    '2026-11-20 00:00:00', '2026-12-04 00:00:00', 50000, '2026-11-20 00:00:00')
                """.formatted(regionId));
        long coupon = insert("""
                INSERT INTO coupon (customer_id, issuer_kind, association_event_id, downloaded_at, expires_at, status, reservation_id)
                VALUES (%d, 'association', %d, '2026-11-21 00:00:00', '2026-12-04 00:00:00', 'applied', %d)
                """.formatted(member, event, r));
        jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at) VALUES (?, ?, '2026-11-22 00:00:00')", coupon, r);
        Holder<ClosureWriteResponse> put = holdPut("2026-12-06", null);
        CompletableFuture<Integer> release = CompletableFuture.supplyAsync(budgets::releaseDue);
        assertWaiting(release); // 쿠폰 잠금에서 기다린다(쿠폰 → 행사 → 지갑, 같은 방향)
        put.release();

        assertThat(put.get().canceledCount()).isEqualTo(1);
        assertThat(release.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        // 기한이 지난 쿠폰은 적용 취소로 남고(되돌리지 않음), 예산 반환은 그 쿠폰을 세지 않는다
        assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon)).isEqualTo("apply_canceled");
        assertThat(count("SELECT COUNT(*) FROM wallet_tx WHERE type = 'fund_budget_released' AND association_event_id = " + event)).isEqualTo(1);
    }

    @Test
    void 휴업_저장을_기다린_재개는_저장된_휴업을_최신으로_다시_읽고_연다() throws Exception {
        Holder<ClosureWriteResponse> put = holdPut("2026-12-04", null);
        CompletableFuture<ClosureSummaryResponse> resume = CompletableFuture.supplyAsync(() -> closures.resume(owner));
        assertWaiting(resume);
        put.release();

        assertThat(put.get().businessStatus()).isEqualTo("paused");
        assertThat(resume.get(10, TimeUnit.SECONDS).businessStatus()).isEqualTo("open");
        assertThat(jdbc.queryForObject("SELECT closure_start_date IS NULL FROM store WHERE id = ?", Boolean.class, storeId)).isTrue();
    }

    @Test
    void 휴업_저장을_기다린_DELETE는_새로_저장된_예정_휴업을_지운다() throws Exception {
        Holder<ClosureWriteResponse> put = holdPut("2026-12-10", "2026-12-12");
        CompletableFuture<ClosureSummaryResponse> delete = CompletableFuture.supplyAsync(() -> closures.delete(owner));
        assertWaiting(delete);
        put.release();

        assertThat(put.get().closure().phase()).isEqualTo("scheduled");
        assertThat(delete.get(10, TimeUnit.SECONDS).closure()).isNull();
        assertThat(count("SELECT COUNT(*) FROM store_closure_period WHERE store_id = " + storeId)).isZero();
    }

    @Test
    void 같은_요청이_동시에_두_번_와도_한_번만_처리하고_뒤_요청은_200_0건() throws Exception {
        confirmed(member, "2026-12-06T03:00:00Z", 20_000);
        String version = closures.preview(owner, new ClosurePreviewRequest("2026-12-06", "2026-12-07")).targetsVersion();
        ClosurePutRequest body = new ClosurePutRequest("2026-12-06", "2026-12-07", "공사", version);
        Holder<ClosureWriteResponse> first = hold(() -> closures.put(owner, body));
        CompletableFuture<ClosureWriteResponse> second = CompletableFuture.supplyAsync(() -> closures.put(owner, body));
        assertWaiting(second);
        first.release();

        assertThat(first.get().canceledCount()).isEqualTo(1);
        ClosureWriteResponse again = second.get(10, TimeUnit.SECONDS);
        assertThat(again.canceledCount()).isZero();
        assertThat(again.totalRefund()).isZero();
        assertThat(refunds()).isEqualTo(1);
    }

    @Test
    void 저장이_뒤에서_실패하면_취소_환불_쿠폰_일정_구간이_모두_롤백된다() {
        long r = confirmed(member, "2026-12-06T03:00:00Z", 20_000);
        long coupon = appliedStoreCoupon(r);
        String version = closures.preview(owner, new ClosurePreviewRequest("2026-12-06", null)).targetsVersion();

        assertThatThrownBy(() -> tx.executeWithoutResult(t -> {
            closures.put(owner, new ClosurePutRequest("2026-12-06", null, "공지", version));
            throw new IllegalStateException("뒤 단계 실패");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, r)).isEqualTo("confirmed");
        assertThat(refunds()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon)).isEqualTo("applied");
        assertThat(jdbc.queryForMap("SELECT closure_start_date, closure_notice FROM store WHERE id = ?", storeId))
                .containsEntry("closure_start_date", null).containsEntry("closure_notice", null);
        assertThat(count("SELECT COUNT(*) FROM store_closure_period WHERE store_id = " + storeId)).isZero();
    }

    // ---- 준비

    /** 휴업 저장을 트랜잭션 안에서 하고 커밋 전에 멈춘다(가게 · 대상 예약 · 쿠폰 · 행사 · 지갑 잠금을 쥔 채) */
    private Holder<ClosureWriteResponse> holdPut(String start, String end) throws Exception {
        String version = closures.preview(owner, new ClosurePreviewRequest(start, end)).targetsVersion();
        return hold(() -> closures.put(owner, new ClosurePutRequest(start, end, null, version)));
    }

    private <T> Holder<T> hold(Supplier<T> work) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<T> future = CompletableFuture.supplyAsync(() -> tx.execute(t -> {
            T result = work.get();
            locked.countDown();
            await(release);
            return result;
        }));
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        return new Holder<>(future, release);
    }

    record Holder<T>(CompletableFuture<T> future, CountDownLatch latch) {
        void release() {
            latch.countDown();
        }

        T get() throws Exception {
            return future.get(10, TimeUnit.SECONDS);
        }
    }

    private static void assertWaiting(CompletableFuture<?> other) throws InterruptedException {
        Thread.sleep(300);
        assertThat(other).isNotDone();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("시간 초과");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private MvcResult reserve(String startUtc) {
        try {
            return mvc.perform(post("/api/v1/reservations").with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"storeId":"%d","startAt":"%s","partySize":2,"shareConsent":true,"guest":{"name":"박손님","phone":"01099998888"}}
                            """.formatted(storeId, startUtc))).andReturn();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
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

    private long appliedStoreCoupon(long reservation) {
        long policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, issued_count,"
                + " confirmed_at) VALUES (" + storeId + ", 'fixed_discount', 3000, 7, 10, 1, UTC_TIMESTAMP(6))");
        long coupon = insert("INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status, reservation_id)"
                + " VALUES (" + member + ", " + policy + ", " + storeId + ", '2026-11-30 00:00:00', '2026-12-20 00:00:00', 'applied', "
                + reservation + ")");
        jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at) VALUES (?, ?, '2026-12-01 00:00:00')",
                coupon, reservation);
        return coupon;
    }

    private long refunds() {
        return count("SELECT COUNT(*) FROM wallet_tx t JOIN reservation r ON r.id = t.reservation_id"
                + " WHERE t.type = 'deposit_refunded' AND r.store_id = " + storeId);
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

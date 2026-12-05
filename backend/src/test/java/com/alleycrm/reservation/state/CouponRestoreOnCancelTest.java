package com.alleycrm.reservation.state;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.store.StoreService;
import com.alleycrm.wallet.FundBudgetService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 취소 경로의 쿠폰 복원 연결(D30 #491 · E28 #492 · E32 #534, 12-04 최종 계약 6장 · 8-2 · 9장). 서비스 경로로 사유별 결과와
 * 가게 선잠금이 막는 경쟁(E28 최종 위험 확인 T1 · T3b 재현)을 고정한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CouponRestoreOnCancelTest {

    /** 2026-12-05 10:00 Asia/Seoul */
    static final Instant NOW = Instant.parse("2026-12-05T01:00:00Z");
    static final String START = "2026-12-08 03:00:00";
    /** 지금부터 20시간 뒤. 취소 기한 계산 구간(24시간) 안이라 손님 취소의 환불 계산이 가게 행을 잠금 없이 읽는다 */
    static final String SOON = "2026-12-05 21:00:00";

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    ReservationStateService states;
    @Autowired
    StoreService stores;
    @Autowired
    PlatformTransactionManager txManager;
    /** 경쟁 테스트의 멈춤 지점: 쿠폰 · 행사 잠금(lockForReservation) 직전. 손님 취소는 이미 가게 · 예약을 잠갔고 환불을 계산했다 */
    @MockitoSpyBean
    FundBudgetService fundBudgets;

    TransactionTemplate tx;
    long region;
    long store;
    long policy;
    long member;
    CountDownLatch paused;
    CountDownLatch resume;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        tx = new TransactionTemplate(txManager);
        paused = new CountDownLatch(1);
        resume = new CountDownLatch(1);
        doAnswer(inv -> {
            if (Thread.currentThread().getName().startsWith("restore")) {
                paused.countDown();
                await(resume);
            }
            return inv.callRealMethod();
        }).when((FundBudgetService) AopTestUtils.getUltimateTargetObject(fundBudgets)).lockForReservation(anyLong());
        region = insert("INSERT INTO region (name) VALUES ('복원 권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, capacity_per_slot, cancel_deadline_hours)"
                + " VALUES (" + region + ", '복원 가게', 'cafe', 'center', 'approved', '00:00', '23:59', 10, 2)");
        jdbc.update("INSERT INTO account (login_id, password_hash, role, store_id) VALUES ('restore-owner', 'x', 'owner', ?)", store);
        policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, issued_count, confirmed_at)"
                + " VALUES (" + store + ", 'fixed_discount', 3000, 7, 10, 1, UTC_TIMESTAMP(6))");
        long account = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('restore-member', 'x', 'customer')");
        member = insert("INSERT INTO customer (type, account_id, name) VALUES ('member', " + account + ", '회원')");
    }

    @AfterEach
    void clean() {
        resume.countDown();
        reset(fundBudgets);
        clock.reset();
        for (String t : new String[] {"notification", "coupon_application", "coupon", "coupon_policy", "wallet_tx", "wallet",
                "reservation", "customer", "account", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void 손님_취소는_기한_안이면_같은_쿠폰을_다시_쓸_수_있게_풀고_이력을_남긴다() {
        long r = confirmed(START);
        long coupon = appliedCoupon(r, "2026-12-10 00:00:00");

        states.cancelByCustomer(member, r);

        assertThat(coupon(coupon)).containsEntry("status", "downloaded");
        assertThat(coupon(coupon).get("reservation_id")).isNull();
        Map<String, Object> history = jdbc.queryForMap("SELECT released_at, release_reason FROM coupon_application WHERE coupon_id = ?", coupon);
        assertThat(history.get("released_at")).isNotNull();
        assertThat(history.get("release_reason")).isNotNull();
    }

    @Test
    void 사장님_확정_취소와_휴업_취소도_되돌린다() {
        long owner = confirmed(START);
        long ownerCoupon = appliedCoupon(owner, "2026-12-10 00:00:00");
        long closure = confirmed("2026-12-09 03:00:00");
        long closureCoupon = appliedCoupon(closure, "2026-12-10 00:00:00");

        states.cancelByOwner(store, owner, "재료 소진");
        tx.execute(t -> states.cancelForClosure(store, LocalDate.of(2026, 12, 9), null));

        assertThat(coupon(ownerCoupon)).containsEntry("status", "downloaded");
        assertThat(coupon(closureCoupon)).containsEntry("status", "downloaded");
        assertThat(coupon(closureCoupon).get("reservation_id")).isNull();
    }

    @Test
    void 기한이_지난_쿠폰은_적용_취소로_두고_연결을_유지한다() {
        long r = confirmed(START);
        long coupon = appliedCoupon(r, "2026-12-05 00:30:00"); // 지금(01:00 UTC)보다 앞

        states.cancelByCustomer(member, r);

        assertThat(coupon(coupon)).containsEntry("status", "apply_canceled").containsEntry("reservation_id", r);
    }

    @Test
    void 일반_미방문_자동_취소는_늦은_방문용으로_연결을_유지하고_휴업_중_자동_취소는_되돌린다() {
        long normal = confirmed("2026-12-02 03:00:00");
        long normalCoupon = appliedCoupon(normal, "2026-12-10 00:00:00");
        long pausedStore = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, business_status,"
                + " business_status_changed_at) VALUES (" + region + ", '휴업 가게', 'cafe', 'center', 'approved', '00:00', '23:59', 'paused',"
                + " '2026-12-01 00:00:00')");
        long pausedReservation = insertReservation(pausedStore, "2026-12-02 03:00:00");
        long pausedPolicy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, issued_count,"
                + " confirmed_at) VALUES (" + pausedStore + ", 'fixed_discount', 3000, 7, 10, 1, UTC_TIMESTAMP(6))");
        long pausedCoupon = appliedCoupon(pausedReservation, pausedPolicy, pausedStore, "2026-12-10 00:00:00");

        assertThat(states.autoCancelDue()).isEqualTo(2);

        assertThat(coupon(normalCoupon)).containsEntry("status", "apply_canceled").containsEntry("reservation_id", normal);
        assertThat(coupon(pausedCoupon)).containsEntry("status", "downloaded");
        assertThat(coupon(pausedCoupon).get("reservation_id")).isNull();
    }

    /**
     * E28 최종 위험 확인 T1의 재현 조건 그대로: 예약 시각 24시간 안이라 손님 취소의 환불 계산이 가게 행을 읽고(읽기 기준 시점이 생긴다),
     * 쿠폰을 잠그기 전에 멈춘 사이 운영 중단이 온다. 가게 선잠금이 없으면 운영 중단이 그대로 커밋되고, 복원은 기준 시점의 영업 상태를 보고
     * 운영 중단 가게에 다운로드됨 쿠폰을 남겼다. 이제 운영 중단이 가게 잠금에서 기다렸다가, 되돌린 쿠폰까지 적용 취소한다.
     */
    @Test
    void 취소가_가게를_먼저_잠그면_운영_중단은_기다렸다가_되돌린_쿠폰까지_적용_취소한다() throws Exception {
        long r = confirmed(SOON);
        long coupon = appliedCoupon(r, "2026-12-10 00:00:00");

        CompletableFuture<Void> cancel = CompletableFuture.runAsync(named("restore", () -> states.cancelByCustomer(member, r)));
        assertThat(paused.await(10, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Void> close = CompletableFuture.runAsync(this::closeStore);
        assertBlocked(close); // 가게 행 잠금에서 기다린다
        resume.countDown();
        cancel.get(15, TimeUnit.SECONDS);
        close.get(15, TimeUnit.SECONDS);

        assertThat(businessStatus()).isEqualTo("closed");
        assertThat(coupon(coupon)).containsEntry("status", "apply_canceled");
        assertThat(coupon(coupon).get("reservation_id")).isNull();
    }

    /** T3b: 운영 중단이 가게를 먼저 쥐면, 손님 취소는 첫 문장(가게 잠금)에서 기다렸다가 closed를 보고 되돌리지 않는다. */
    @Test
    void 운영_중단이_가게를_먼저_잠그면_취소는_기다렸다가_운영_중단을_보고_되돌리지_않는다() throws Exception {
        long r = confirmed(SOON);
        long coupon = appliedCoupon(r, "2026-12-10 00:00:00");
        resume.countDown(); // 멈추지 않는다
        CountDownLatch closed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        CompletableFuture<Void> close = CompletableFuture.runAsync(() -> tx.executeWithoutResult(t -> {
            closeStoreInCurrentTx();
            closed.countDown();
            await(release);
        }));
        assertThat(closed.await(10, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Void> cancel = CompletableFuture.runAsync(named("restore", () -> states.cancelByCustomer(member, r)));
        assertBlocked(cancel);
        release.countDown();
        close.get(15, TimeUnit.SECONDS);
        cancel.get(15, TimeUnit.SECONDS);

        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, r)).isEqualTo("canceled");
        assertThat(coupon(coupon)).containsEntry("status", "apply_canceled").containsEntry("reservation_id", r);
    }

    /** 사장님 운영 중단(실제 영업 상태 변경 서비스: 가게 행 → 같은 트랜잭션 미사용 쿠폰 적용 취소) */
    private void closeStore() {
        tx.executeWithoutResult(t -> closeStoreInCurrentTx());
    }

    private void closeStoreInCurrentTx() {
        stores.changeStatus(new AccountPrincipal(0L, "restore-owner", AccountRole.OWNER, store, region), "closed", true);
    }

    private static void assertBlocked(CompletableFuture<?> f) throws Exception {
        try {
            f.get(1500, TimeUnit.MILLISECONDS);
            throw new AssertionError("잠금에서 기다릴 줄 알았는데 끝났다");
        } catch (TimeoutException expected) {
            // 기다리는 중
        }
    }

    /** 멈춤 지점은 이 이름의 스레드에서만 멈춘다 */
    private static Runnable named(String name, Runnable body) {
        return () -> {
            String before = Thread.currentThread().getName();
            Thread.currentThread().setName(name + "-" + before);
            try {
                body.run();
            } finally {
                Thread.currentThread().setName(before);
            }
        };
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("시간 초과");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private String businessStatus() {
        return jdbc.queryForObject("SELECT business_status FROM store WHERE id = ?", String.class, store);
    }

    private long confirmed(String startUtc) {
        return insertReservation(store, startUtc);
    }

    private long insertReservation(long storeId, String startUtc) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, confirmed_at)"
                + " VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + storeId + ", " + member + ", '" + startUtc
                + "', 2, 'confirmed', '2026-12-01 00:00:00', '2026-12-01 00:00:00')");
    }

    private long appliedCoupon(long reservation, String expiresAtUtc) {
        return appliedCoupon(reservation, policy, store, expiresAtUtc);
    }

    /** 예약에 적용된 가게 쿠폰 + 적용 이력(E32) */
    private long appliedCoupon(long reservation, long policyId, long storeId, String expiresAtUtc) {
        long coupon = insert("INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status, reservation_id)"
                + " VALUES (" + member + ", " + policyId + ", " + storeId + ", '2026-11-30 00:00:00', '" + expiresAtUtc + "', 'applied', "
                + reservation + ")");
        jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at) VALUES (?, ?, '2026-12-01 00:00:00')",
                coupon, reservation);
        return coupon;
    }

    private Map<String, Object> coupon(long id) {
        Map<String, Object> row = jdbc.queryForMap("SELECT status, reservation_id FROM coupon WHERE id = ?", id);
        if (row.get("reservation_id") instanceof Number n) {
            row.put("reservation_id", n.longValue());
        }
        return row;
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

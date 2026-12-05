package com.alleycrm.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.coupon.repository.CouponLimitRepository;
import com.alleycrm.coupon.repository.ReservationStatusReader;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.store.StoreJoinService;
import com.alleycrm.store.StoreService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 운영 중단 · 최종 탈퇴의 쿠폰 적용 취소와 방문 처리 · 다운로드 · 사용 확인이 동시에 일어날 때(E28 #492, 12-04 최종 계약 9장).
 * 실제 커밋과 별도 트랜잭션이 필요해 테스트 트랜잭션을 쓰지 않고, 만든 행은 끝나고 지운다. 한쪽을 원하는 지점(잠금을 쥔 채 또는
 * 잠그기 전)에서 멈추려고 spy를 쓴다.
 *
 * <p>잠금 순서: 운영 중단은 가게 행(영업 상태 UPDATE) → 그 가게 미예약 '다운로드됨' 쿠폰. 다운로드는 가게 행 → 쿠폰(같은 순서).
 * 방문 처리 · 사용 확인은 예약 → 쿠폰이고 가게 행을 잡지 않는다. 운영 중단 · 탈퇴가 '예약에 적용됨'을 바꾸지 않으므로 어느 쪽이
 * 먼저 끝나도 방문 할인 · 사용 확인은 그대로다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CouponStoreClosureConcurrencyTest {

    /** 2026-12-01 10:00 Asia/Seoul */
    private static final Instant NOW = Instant.parse("2026-12-01T01:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    /** 멈춘 쪽이 잠금을 쥔 동안 다른 쪽이 끝나는지 기다려 보는 시간 */
    private static final long WAIT_MILLIS = 3_000;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    StoreService stores;
    @Autowired
    StoreJoinService joins;
    @Autowired
    ReservationStateService reservationStates;
    @Autowired
    CouponStatusService statusService;
    @Autowired
    CouponOfferService offers;
    @Autowired
    PlatformTransactionManager txManager;

    @MockitoSpyBean
    CouponVisitService couponVisit;
    @MockitoSpyBean
    CouponLimitRepository limits;
    @MockitoSpyBean
    ReservationStatusReader reservationReader;

    long region;
    long store;
    long event;
    long customerAccount;
    long customer;
    long otherAccount;
    long otherCustomer;
    AccountPrincipal owner;
    AccountPrincipal association;
    ExecutorService pool;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('운영 중단 동시성 권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, closed_days)"
                + " VALUES (" + region + ", '운영 중단할 가게', 'cafe', 'center', 'approved', '10:00', '22:00', '')");
        event = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + store + ", 'fixed_discount', 3000, 7, 10, 0, '2026-11-01 00:00:00')");
        customerAccount = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('ccc" + System.nanoTime() + "', 'x', 'customer')");
        customer = insert("INSERT INTO customer (type, account_id) VALUES ('member', " + customerAccount + ")");
        otherAccount = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('ccc" + System.nanoTime() + "', 'x', 'customer')");
        otherCustomer = insert("INSERT INTO customer (type, account_id) VALUES ('member', " + otherAccount + ")");
        owner = new AccountPrincipal(0L, "owner", AccountRole.OWNER, store, region);
        association = new AccountPrincipal(0L, "association", AccountRole.ASSOCIATION, null, region);
        pool = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void cleanUp() {
        pool.shutdownNow();
        reset(couponVisit, limits, reservationReader);
        clock.reset();
        jdbc.update("DELETE FROM notification WHERE recipient_type = 'account' AND recipient_id IN (?, ?)", customerAccount, otherAccount);
        jdbc.update("DELETE FROM notification WHERE recipient_type = 'guest_reservation' AND recipient_id IN (SELECT id FROM reservation WHERE store_id = ?)", store);
        jdbc.update("DELETE FROM coupon WHERE customer_id IN (?, ?)", customer, otherCustomer);
        jdbc.update("DELETE FROM referral_fee WHERE receiving_store_id = ?", store);
        jdbc.update("DELETE FROM reservation WHERE store_id = ?", store);
        jdbc.update("DELETE FROM settlement WHERE region_id = ?", region);
        jdbc.update("DELETE FROM customer WHERE id IN (?, ?)", customer, otherCustomer);
        jdbc.update("DELETE FROM account WHERE id IN (?, ?)", customerAccount, otherAccount);
        jdbc.update("DELETE FROM coupon_policy WHERE id = ?", event);
        jdbc.update("DELETE FROM store WHERE id = ?", store);
        jdbc.update("DELETE FROM region WHERE id = ?", region);
    }

    @Test
    void 방문_처리가_쿠폰을_잠근_채_있을_때_운영_중단해도_할인이_남고_미예약_쿠폰만_적용_취소된다() throws Exception {
        long reservation = reservation("confirmed");
        long applied = coupon(customer, "applied", reservation);
        long downloaded = coupon(otherCustomer, "downloaded", null);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod(); // 쿠폰 FOR UPDATE · 할인 기록 뒤(커밋 전)
            holding.countDown();
            assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue();
            return result;
        }).when(couponVisit).recordDiscount(anyLong(), anyInt());

        Future<?> visit = pool.submit(() -> reservationStates.visit(store, reservation, 12000));
        assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
        Future<?> closure = pool.submit(() -> stores.changeStatus(owner, "closed", true));
        boolean closureDoneWhileVisitOpen = finishedWithin(closure, WAIT_MILLIS);
        resume.countDown();
        visit.get(30, TimeUnit.SECONDS);
        closure.get(30, TimeUnit.SECONDS);

        assertThat(jdbc.queryForObject("SELECT business_status FROM store WHERE id = ?", String.class, store))
                .isEqualTo("closed");
        assertThat(statusOf(applied)).as("운영 중단이 방문 커밋 전에 끝남: %s", closureDoneWhileVisitOpen).isEqualTo("applied");
        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, applied))
                .isEqualTo(3000);
        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
    }

    @Test
    void 운영_중단_트랜잭션이_커밋_전일_때_방문_처리가_들어와도_교착_없이_할인이_남는다() throws Exception {
        long reservation = reservation("confirmed");
        long applied = coupon(customer, "applied", reservation);
        long downloaded = coupon(otherCustomer, "downloaded", null);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        // 운영 중단: 가게 행 UPDATE와 미예약 쿠폰 적용 취소까지 마친 뒤 커밋 전에 멈춘다(바깥 트랜잭션에 합류)
        Future<?> closure = pool.submit(() -> new TransactionTemplate(txManager).execute(s -> {
            stores.changeStatus(owner, "closed", true);
            holding.countDown();
            try {
                assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return null;
        }));
        assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

        Future<?> visit = pool.submit(() -> reservationStates.visit(store, reservation, 12000));
        // InnoDB는 운영 중단 UPDATE가 훑은 쿠폰 행을 커밋까지 잡을 수 있어 방문 처리가 기다릴 수 있다. 운영 중단은 방문 쪽 잠금을
        // 기다리지 않으므로 교착은 없다
        boolean visitDoneWhileClosureOpen = finishedWithin(visit, WAIT_MILLIS);
        resume.countDown();
        closure.get(30, TimeUnit.SECONDS);
        visit.get(30, TimeUnit.SECONDS);

        assertThat(statusOf(applied)).as("방문 처리가 운영 중단 커밋 전에 끝남: %s", visitDoneWhileClosureOpen)
                .isEqualTo("applied");
        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, applied))
                .isEqualTo(3000);
        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
    }


    @Test
    void 다운로드_도중에_운영_중단하면_방금_받은_쿠폰도_적용_취소되고_그_쿠폰만_30일_제한에서_빠진다() throws Exception {
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(invocation -> {
            holding.countDown(); // 가게 행 FOR UPDATE · 발급 수 +1 뒤, 쿠폰 저장 전
            assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(limits).findPastDownloadsLocked(anyLong(), anyLong());

        Future<?> download = pool.submit(() -> offers.download(customerAccount, store));
        assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
        Future<?> closure = pool.submit(() -> stores.changeStatus(owner, "closed", true));
        boolean closureDoneWhileDownloadOpen = finishedWithin(closure, WAIT_MILLIS);
        resume.countDown();
        download.get(30, TimeUnit.SECONDS);
        closure.get(30, TimeUnit.SECONDS);

        assertThat(closureDoneWhileDownloadOpen).as("운영 중단은 다운로드가 쥔 가게 행을 기다린다").isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE customer_id = ?", String.class, customer))
                .isEqualTo("apply_canceled");
        reset(limits);
        assertThat(limits.findPastDownloads(customer, event)).isEmpty();
    }

    @Test
    void 사용_확인과_최종_탈퇴가_겹쳐도_방문한_쿠폰은_사용_완료가_된다() throws Exception {
        long reservation = reservation("visited");
        jdbc.update("UPDATE reservation SET visit_amount = 12000, visited_at = start_at, settlement_month = '2026-12' WHERE id = ?",
                reservation);
        long applied = coupon(customer, "applied", reservation);
        jdbc.update("UPDATE coupon SET discount_applied = 3000 WHERE id = ?", applied);
        long downloaded = coupon(otherCustomer, "downloaded", null);
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-12', 'confirmed', ?)",
                region, NOW_UTC);
        joins.requestWithdrawal(owner);
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(invocation -> {
            reading.countDown(); // 사용 확인이 예약을 읽은 뒤, 쿠폰을 잠그기 전
            assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(reservationReader).findStatusOfStoreReservation(anyLong(), anyLong());

        Future<?> use = pool.submit(() -> statusService.confirmUse(store, reservation));
        assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue();
        joins.withdraw(association, store); // 탈퇴가 먼저 커밋된다
        resume.countDown();
        use.get(30, TimeUnit.SECONDS);

        assertThat(statusOf(applied)).isEqualTo("used");
        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, applied))
                .isEqualTo(3000);
        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
    }

    // ---- 준비 ----

    private static boolean finishedWithin(Future<?> future, long millis) throws Exception {
        try {
            future.get(millis, TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        }
    }

    /** 1시간 전에 시작한 예약(방문 처리할 수 있다). */
    private long reservation(String status) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, ?)
                """, "R" + UUID.randomUUID().toString().substring(0, 12), store, customer, NOW_UTC.minusHours(1), status,
                NOW_UTC.minusDays(1));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 하루 전에 받은 3,000원 쿠폰(기간 7일). */
    private long coupon(long customerId, String status, Long reservationId) {
        LocalDateTime downloadedAt = NOW_UTC.minusDays(1);
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status,
                                    reservation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, customerId, event, store, downloadedAt, downloadedAt.plusDays(7), status, reservationId);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private String statusOf(long coupon) {
        return jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

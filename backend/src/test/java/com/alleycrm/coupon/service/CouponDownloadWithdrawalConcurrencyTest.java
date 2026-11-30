package com.alleycrm.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.coupon.repository.CouponLimitRepository;
import com.alleycrm.store.StoreJoinService;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 쿠폰 다운로드 도중에 가게 탈퇴 신청과 최종 탈퇴가 모두 끝나는 경우(CONTRACTS_API 3.4 「원자 처리」 · 3.6, PR #367).
 * 다운로드가 가게를 '승인'으로 읽고 아직 커밋하지 않은 사이에, 다른 트랜잭션이 탈퇴 신청 → 상인회 탈퇴 처리(미사용 쿠폰 적용 취소)를
 * 커밋해도 탈퇴한 가게의 미사용 쿠폰이 남지 않아야 한다(FR-CPN-07 #4).
 *
 * <p>실제 커밋과 별도 트랜잭션이 필요해 테스트 트랜잭션을 쓰지 않고, 만든 행은 끝나고 지운다. 다운로드를 원하는 지점에서 멈추려고
 * {@link CouponLimitRepository#findPastDownloadsLocked}(가게를 읽고 발급 수를 올린 뒤, 쿠폰을 저장하기 전)를 spy로 붙잡는다.
 * 다운로드는 API로 불러 서비스 서명이 바뀌어도(E23 #362) 이 테스트는 그대로다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CouponDownloadWithdrawalConcurrencyTest {

    private static final String PASSWORD = "password1";
    /** 탈퇴 처리 스레드가 다운로드가 멈춘 동안 끝나는지 기다려 보는 시간 */
    private static final long WITHDRAWAL_WAIT_MILLIS = 3_000;

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    StoreJoinService joins;

    @MockitoSpyBean
    CouponLimitRepository limits;

    long region;
    long store;
    long event;
    long memberAccount;
    long memberCustomer;
    AccountPrincipal owner;
    AccountPrincipal association;

    @BeforeEach
    void seed() {
        region = insert("INSERT INTO region (name) VALUES ('쿠폰 탈퇴 동시성 권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region
                + ", '탈퇴할 가게', 'cafe', 'center', 'approved')");
        event = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + store + ", 'fixed_discount', 3000, 7, 10, 0, UTC_TIMESTAMP(6))");
        String loginId = "cwc" + System.nanoTime();
        jdbc.update("INSERT INTO account (login_id, password_hash, role) VALUES (?, ?, 'customer')",
                loginId, passwordEncoder.encode(PASSWORD));
        memberAccount = jdbc.queryForObject("SELECT id FROM account WHERE login_id = ?", Long.class, loginId);
        memberCustomer = insert("INSERT INTO customer (type, account_id) VALUES ('member', " + memberAccount + ")");
        owner = new AccountPrincipal(0L, "owner", AccountRole.OWNER, store, region);
        association = new AccountPrincipal(0L, "association", AccountRole.ASSOCIATION, null, region);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM coupon WHERE customer_id = ?", memberCustomer);
        jdbc.update("DELETE FROM customer WHERE id = ?", memberCustomer);
        jdbc.update("DELETE FROM account WHERE id = ?", memberAccount);
        jdbc.update("DELETE FROM coupon_policy WHERE id = ?", event);
        jdbc.update("DELETE FROM store WHERE id = ?", store);
        jdbc.update("DELETE FROM region WHERE id = ?", region);
    }

    @Test
    void 다운로드_도중에_탈퇴_신청과_최종_탈퇴가_끝나도_탈퇴한_가게의_미사용_쿠폰이_남지_않는다() throws Exception {
        MockHttpSession member = login();
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(invocation -> {
            paused.countDown();
            assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(limits).findPastDownloadsLocked(anyLong(), anyLong(), any());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> download = pool.submit(() -> mvc.perform(post("/api/v1/coupons").session(member)
                            .with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"storeId\":\"" + store + "\"}"))
                    .andReturn().getResponse().getStatus());
            // 다운로드가 가게를 읽고 발급 수를 올린 뒤, 쿠폰을 저장하기 전에 멈췄다(트랜잭션은 열린 채)
            assertThat(paused.await(10, TimeUnit.SECONDS)).isTrue();

            Future<?> withdrawal = pool.submit(() -> {
                joins.requestWithdrawal(owner);
                joins.withdraw(association, store); // 같은 트랜잭션에서 미사용 쿠폰 적용 취소
                return null;
            });
            boolean withdrawalDoneWhileDownloadOpen = finishedWithin(withdrawal, WITHDRAWAL_WAIT_MILLIS);

            resume.countDown();
            int downloadStatus = download.get(30, TimeUnit.SECONDS);
            withdrawal.get(60, TimeUnit.SECONDS);

            assertThat(jdbc.queryForObject("SELECT join_status FROM store WHERE id = ?", String.class, store))
                    .isEqualTo("withdrawn");
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM coupon WHERE target_store_id = ? AND status IN ('downloaded', 'applied')
                    """, Integer.class, store))
                    .as("탈퇴한 가게의 미사용 쿠폰(다운로드 %d, 탈퇴 처리가 다운로드 커밋 전에 끝남: %s)",
                            downloadStatus, withdrawalDoneWhileDownloadOpen)
                    .isZero();
            // 다운로드가 먼저 가게 행을 잡았으므로 발급은 성공하고, 탈퇴 신청은 그 커밋을 기다린 뒤 처리된다
            assertThat(downloadStatus).isEqualTo(201);
            assertThat(withdrawalDoneWhileDownloadOpen).isFalse();
            assertThat(jdbc.queryForObject("SELECT status FROM coupon WHERE customer_id = ?", String.class, memberCustomer))
                    .isEqualTo("apply_canceled");
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void 탈퇴_신청이_먼저_커밋되면_다운로드는_409이고_발급_수가_그대로다() throws Exception {
        MockHttpSession member = login();
        joins.requestWithdrawal(owner);

        mvc.perform(post("/api/v1/coupons").session(member).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"storeId\":\"" + store + "\"}"))
                .andExpect(status().isConflict());

        assertThat(jdbc.queryForObject("SELECT issued_count FROM coupon_policy WHERE id = ?", Integer.class, event)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM coupon WHERE customer_id = ?", Integer.class, memberCustomer))
                .isZero();
    }

    private static boolean finishedWithin(Future<?> future, long millis) throws Exception {
        try {
            future.get(millis, TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        }
    }

    private MockHttpSession login() throws Exception {
        String loginId = jdbc.queryForObject("SELECT login_id FROM account WHERE id = ?", String.class, memberAccount);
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

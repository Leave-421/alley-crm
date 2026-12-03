package com.alleycrm.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.config.AfterCommitAsyncConfig;
import com.alleycrm.config.AfterCommitDedupe;
import com.alleycrm.config.AfterCommitTasks;
import com.alleycrm.coupon.dto.AssociationCouponEventCreateRequest;
import com.alleycrm.coupon.service.AssociationCouponEventService;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

/** E27의 실제 실행기, MySQL 저장 문장과 행사/알림 커밋 경계를 검증한다. */
@SpringBootTest(properties = {
        "app.after-commit.async=true", "app.after-commit.retry-delays-ms=10,20,40", "app.after-commit.retry-jitter=0"
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AssociationCouponNotificationAsyncTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {
        @Bean
        @ServiceConnection
        MySQLContainer mysqlContainer() {
            // 두 번째 INSERT 행의 실패를 주입할 트리거를 테스트 계정이 만들 수 있게 한다.
            return new MySQLContainer(DockerImageName.parse("mysql:8.4.13")).withCommand("--log-bin-trust-function-creators=1");
        }
    }

    private static final Instant CREATE_AT = Instant.parse("2026-11-30T03:00:00Z");
    private static final Instant NOTIFY_AT = CREATE_AT.plusSeconds(3600);
    private static final String PASSWORD = "password1";
    private static final String TYPE = NotificationType.ASSOCIATION_COUPON_OPENED;
    private static final List<String> SQL_COUNTERS = List.of("Com_insert_select", "Com_insert", "Com_select");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired AppClock clock;
    @Autowired AccountService accounts;
    @Autowired WalletService wallets;
    @Autowired AssociationCouponEventService events;
    @Autowired AfterCommitTasks tasks;
    @Autowired TransactionTemplate tx;
    @Autowired @Qualifier(AfterCommitAsyncConfig.EXECUTOR) ThreadPoolTaskExecutor executor;
    @MockitoSpyBean NotificationService notifications;

    private final List<Long> memberIds = new ArrayList<>();
    private final List<Long> regionIds = new ArrayList<>();
    private final List<Long> storeIds = new ArrayList<>();
    private final List<CompletableFuture<Void>> jobs = new CopyOnWriteArrayList<>();
    private final CountDownLatch releaseWorker = new CountDownLatch(1);
    private final CountDownLatch releaseRetry = new CountDownLatch(1);
    private final CompletableFuture<Long> retrySubmitted = new CompletableFuture<>();
    private final CompletableFuture<SQLException> lockFailure = new CompletableFuture<>();
    private boolean pauseRetry;
    private long regionId;
    private long guestId;
    private long eventId;
    private boolean failureTriggerCreated;

    @BeforeEach
    void setup() {
        clock.setTo(CREATE_AT);
        regionId = region("행사 권역");
        wallets.post(WalletOwner.fund(regionId), WalletTxType.FUND_DEPOSITED, 100_000, null);
        executor.setTaskDecorator(task -> {
            CompletableFuture<Void> done = new CompletableFuture<>();
            jobs.add(done);
            boolean retry = pauseRetry && jobs.size() == 2;
            if (retry) {
                retrySubmitted.complete(System.nanoTime());
            }
            return () -> {
                try {
                    assertThat(releaseWorker.await(10, TimeUnit.SECONDS)).isTrue();
                    if (retry) {
                        assertThat(releaseRetry.await(10, TimeUnit.SECONDS)).isTrue();
                    }
                    task.run();
                    done.complete(null);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    done.completeExceptionally(e);
                } catch (RuntimeException | Error e) {
                    done.completeExceptionally(e);
                }
            };
        });
    }

    @AfterEach
    void cleanup() throws Exception {
        releaseWorker.countDown();
        releaseRetry.countDown();
        CompletableFuture<Void> allJobs;
        try {
            if (pauseRetry && !jobs.isEmpty()) {
                jobs.getFirst().handle((ignored, failure) -> null).get(10, TimeUnit.SECONDS);
                if (lockFailure.isDone()) {
                    retrySubmitted.get(10, TimeUnit.SECONDS);
                }
            }
            allJobs = CompletableFuture.allOf(jobs.toArray(CompletableFuture<?>[]::new));
            // 작업 실패는 데이터 정리를 마친 뒤 보고한다.
            allJobs.handle((ignored, failure) -> null).get(10, TimeUnit.SECONDS);
        } finally {
            executor.setTaskDecorator(null);
            clock.reset();
        }
        if (failureTriggerCreated) {
            jdbc.execute("DROP TRIGGER e27_fail_second_notice");
        }
        jdbc.update("""
                DELETE FROM notification
                WHERE type = ? AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.associationCouponEventId')) = ?
                """, TYPE, String.valueOf(eventId));
        jdbc.update("""
                DELETE wt FROM wallet_tx wt JOIN wallet w ON w.id = wt.wallet_id
                WHERE w.owner_type = 'fund' AND w.owner_id = ?
                """, regionId);
        jdbc.update("DELETE FROM wallet WHERE owner_type = 'fund' AND owner_id = ?", regionId);
        jdbc.update("DELETE FROM association_coupon_event WHERE region_id = ?", regionId);
        for (long storeId : storeIds) {
            jdbc.update("DELETE FROM reservation WHERE store_id = ?", storeId);
            jdbc.update("DELETE FROM account WHERE store_id = ?", storeId);
            jdbc.update("DELETE FROM store WHERE id = ?", storeId);
        }
        jdbc.update("DELETE FROM customer WHERE id = ?", guestId);
        for (long memberId : memberIds) {
            jdbc.update("DELETE FROM customer WHERE account_id = ?", memberId);
            jdbc.update("DELETE FROM account WHERE id = ?", memberId);
        }
        for (long id : regionIds) {
            jdbc.update("DELETE FROM account WHERE region_id = ?", id);
            jdbc.update("DELETE FROM region WHERE id = ?", id);
        }
        allJobs.join();
    }

    @Test
    void 커밋_뒤_별도_스레드에서_그때_커밋된_전체_회원에게_알림을_일괄_저장한다() throws Exception {
        long storeId = store(regionId);
        long otherStoreId = store(region("다른 권역"));
        long firstMember = member("e27first");
        reserve(storeId, customerId(firstMember), "E27-M1");
        accounts.createOwner(storeId, "e27owner", PASSWORD);
        guestId = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '비회원', '01055556666')");
        reserve(otherStoreId, guestId, "E27-GUEST");
        int defaultIsolation = isolation();
        CompletableFuture<InsertObservation> inserted = observeInsert();

        createEvent();
        assertCommittedEventAndFund();
        assertThat(recipients()).isEmpty();

        long lateMember = member("e27late");
        reserve(otherStoreId, customerId(lateMember), "E27-M2");
        clock.setTo(NOTIFY_AT);
        tx.executeWithoutResult(transaction -> {
            jdbc.update("INSERT INTO account (role, login_id, password_hash) VALUES ('customer', 'e27pending', '')");
            releaseWorker.countDown();
            awaitJob(0);
            transaction.setRollbackOnly();
        });

        Instant afterInsert = clock.instant();
        assertThat(inserted.get(10, TimeUnit.SECONDS)).satisfies(observation -> {
            assertThat(observation.thread()).startsWith("after-commit-").isNotEqualTo(Thread.currentThread().getName());
            assertThat(observation.isolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            assertThat(observation.rows()).isEqualTo(2);
            assertThat(observation.statementCounts()).isEqualTo(List.of(1L, 0L, 0L));
        });
        assertThat(recipients()).containsExactlyInAnyOrder(firstMember, lateMember);

        var first = notifications.pageForAccount(firstMember, 0, 20).getFirst();
        var second = notifications.pageForAccount(lateMember, 0, 20).getFirst();
        assertThat(first.id()).isPositive().isNotEqualTo(second.id());
        assertThat(second.id()).isPositive();
        assertThat(first.createdAt()).isBetween(NOTIFY_AT, afterInsert).isEqualTo(second.createdAt());
        assertThat(first.createdAt()).isEqualTo(first.createdAt().truncatedTo(ChronoUnit.MICROS));
        assertThat(first.readAt()).isNull();
        assertThat(second.readAt()).isNull();
        assertThat(second.payload()).containsExactlyEntriesOf(Map.of("associationCouponEventId", String.valueOf(eventId)));

        MockHttpSession member = login("e27first");
        mvc.perform(get("/api/v1/notifications").session(member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.items[0].id").value(String.valueOf(first.id())))
                .andExpect(jsonPath("$.items[0].type").value(TYPE))
                .andExpect(jsonPath("$.items[0].payload.associationCouponEventId").value(String.valueOf(eventId)));
        mvc.perform(post("/api/v1/notifications/{id}/read", second.id()).session(member).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/notifications/{id}/read", first.id()).session(member).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/notifications").session(member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(0))
                .andExpect(jsonPath("$.items[0].readAt").isNotEmpty());
        mvc.perform(get("/api/v1/association-coupon-events/{id}", eventId).session(member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("upcoming"));
        mvc.perform(post("/api/v1/association-coupon-events/{id}/claim", eventId).session(member).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));

        CompletableFuture<Integer> otherIsolation = new CompletableFuture<>();
        tasks.run("default-isolation-probe", eventId, () -> otherIsolation.complete(isolation()));
        awaitJob(1);
        assertThat(otherIsolation.get(10, TimeUnit.SECONDS)).isEqualTo(defaultIsolation);
    }

    @Test
    void 두번째_행_INSERT_실패는_알림을_전부_되돌리고_행사와_기금을_유지한다(CapturedOutput output) throws Exception {
        member("e27first");
        member("e27second");
        assertThat(jdbc.queryForObject("SELECT @@GLOBAL.log_bin", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT @@GLOBAL.log_bin_trust_function_creators", Integer.class)).isEqualTo(1);
        jdbc.execute("""
                CREATE TRIGGER e27_fail_second_notice BEFORE INSERT ON notification FOR EACH ROW
                BEGIN
                    IF NEW.type = 'association_coupon_opened' THEN
                        SET @e27_insert_rows = COALESCE(@e27_insert_rows, 0) + 1;
                        IF @e27_insert_rows = 2 THEN
                            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'E27 second notification rejected';
                        END IF;
                    END IF;
                END
                """);
        failureTriggerCreated = true;

        createEvent();
        assertCommittedEventAndFund();
        releaseWorker.countDown();
        awaitJob(0);

        assertThat(recipients()).isEmpty();
        assertCommittedEventAndFund();
        assertThat(output.getOut())
                .containsPattern("(?m)^.*ERROR.*AfterCommitTasks.*커밋 뒤 작업 실패: association-coupon-opened "
                        + "AssociationCouponOpenedEvent\\[eventId=" + eventId + ", regionId=" + regionId + "\\] \\(시도 1\\)")
                .contains("E27 second notification rejected")
                .doesNotContain("커밋 뒤 작업 일시 실패");
        assertThat(jobs).hasSize(1);
    }

    @Test
    void 잠금_시간_초과로_첫_시도를_롤백하고_같은_키로_커밋된_회원에게_재시도한다(CapturedOutput output)
            throws Exception {
        pauseRetry = true;
        long originalMember = member("e27first");
        List<Attempt> attempts = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            var attempt = new Attempt(AfterCommitDedupe.currentKey().orElseThrow(), isolation(),
                    Thread.currentThread().getName(), System.nanoTime(), new CompletableFuture<>());
            attempts.add(attempt);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    attempt.outcome().complete(new Completion(status, System.nanoTime()));
                }
            });
            int rows = (int) invocation.callRealMethod();
            if (attempts.size() == 1) {
                assertThat(rows).isEqualTo(1);
                lockRegionWithShortTimeout();
            }
            return rows;
        }).when(notifications).notifyAssociationCouponOpened(anyLong());

        createEvent();
        assertCommittedEventAndFund();
        tx.executeWithoutResult(holdingLock -> {
            jdbc.queryForObject("SELECT id FROM region WHERE id = ? FOR UPDATE", Long.class, regionId);
            releaseWorker.countDown();
            assertThat(retrySubmitted).succeedsWithin(10, TimeUnit.SECONDS);
        });

        assertThat(lockFailure.get(10, TimeUnit.SECONDS).getErrorCode()).isEqualTo(1205);
        Completion rollback = attempts.getFirst().outcome().get(10, TimeUnit.SECONDS);
        assertThat(rollback.status()).isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(recipients()).isEmpty();
        long newMember = member("e27late");
        tx.executeWithoutResult(pending -> {
            jdbc.update("INSERT INTO account (role, login_id, password_hash) VALUES ('customer', 'e27pending', '')");
            releaseRetry.countDown();
            awaitJob(1);
            pending.setRollbackOnly();
        });

        assertThat(attempts).hasSize(2).allSatisfy(attempt -> {
            assertThat(attempt.isolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            assertThat(attempt.key()).hasSize(64).isEqualTo(attempts.getFirst().key());
            assertThat(attempt.thread()).startsWith("after-commit-");
        });
        Completion commit = attempts.getLast().outcome().get(10, TimeUnit.SECONDS);
        assertThat(commit.status()).isEqualTo(TransactionSynchronization.STATUS_COMMITTED);
        assertThat(recipients()).containsExactlyInAnyOrder(originalMember, newMember);
        assertThat(jdbc.queryForList("""
                SELECT DISTINCT dedupe_key FROM notification
                WHERE type = ? AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.associationCouponEventId')) = ?
                """, String.class, TYPE, String.valueOf(eventId))).containsExactly(attempts.getFirst().key());
        assertCommittedEventAndFund();
        assertThat(output.getOut()).contains("커밋 뒤 작업 일시 실패, 10ms 뒤 다시 시도: association-coupon-opened",
                "Lock wait timeout exceeded").doesNotContain("커밋 뒤 작업 실패: association-coupon-opened");
        long submitted = retrySubmitted.get(10, TimeUnit.SECONDS);
        System.out.printf("E27 retry timing (ns): first_to_rollback=%d rollback_to_resubmit=%d "
                        + "resubmit_to_retry_body=%d retry_body_to_commit=%d first_body_to_commit=%d%n",
                rollback.at() - attempts.getFirst().started(), submitted - rollback.at(),
                attempts.getLast().started() - submitted, commit.at() - attempts.getLast().started(),
                commit.at() - attempts.getFirst().started());
    }

    private void lockRegionWithShortTimeout() {
        int previous = jdbc.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
        jdbc.update("SET SESSION innodb_lock_wait_timeout = ?", 1);
        try {
            jdbc.queryForObject("SELECT id FROM region WHERE id = ? FOR UPDATE", Long.class, regionId);
            throw new AssertionError("다른 트랜잭션이 잡은 지역 잠금을 얻었습니다");
        } catch (DataAccessException e) {
            if (e.getMostSpecificCause() instanceof SQLException sql) {
                lockFailure.complete(sql);
            }
            throw e;
        } finally {
            jdbc.update("SET SESSION innodb_lock_wait_timeout = ?", previous);
        }
    }

    @Test
    void 회원이_없으면_일괄_INSERT는_0건으로_끝난다() throws Exception {
        CompletableFuture<InsertObservation> inserted = observeInsert();

        createEvent();
        releaseWorker.countDown();
        awaitJob(0);

        assertThat(inserted.get(10, TimeUnit.SECONDS).rows()).isZero();
        assertThat(recipients()).isEmpty();
        assertCommittedEventAndFund();
    }

    @Test
    void 이벤트_발행_뒤_행사_트랜잭션이_롤백되면_알림_작업을_넘기지_않는다() {
        member("e27first");
        tx.executeWithoutResult(transaction -> {
            eventId = Long.parseLong(events.create(regionId, request()).id());
            assertThat(jobs).isEmpty();
            transaction.setRollbackOnly();
        });

        assertThat(jobs).isEmpty();
        assertThat(recipients()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM association_coupon_event WHERE id = ?", Long.class, eventId))
                .isZero();
        assertThat(wallets.balance(WalletOwner.fund(regionId))).isEqualTo(100_000);
    }

    private CompletableFuture<InsertObservation> observeInsert() {
        CompletableFuture<InsertObservation> inserted = new CompletableFuture<>();
        doAnswer(invocation -> {
            int level = isolation();
            List<Long> before = sqlCounters();
            int rows = (int) invocation.callRealMethod();
            List<Long> after = sqlCounters();
            inserted.complete(new InsertObservation(Thread.currentThread().getName(), level, rows,
                    List.of(after.get(0) - before.get(0), after.get(1) - before.get(1), after.get(2) - before.get(2))));
            return rows;
        }).when(notifications).notifyAssociationCouponOpened(anyLong());
        return inserted;
    }

    private List<Long> sqlCounters() {
        Map<String, Long> counts = jdbc.query("""
                SHOW SESSION STATUS WHERE Variable_name IN ('Com_insert_select', 'Com_insert', 'Com_select')
                """, rs -> {
            Map<String, Long> result = new HashMap<>();
            while (rs.next()) {
                result.put(rs.getString(1), rs.getLong(2));
            }
            return result;
        });
        return SQL_COUNTERS.stream().map(counts::get).toList();
    }

    private int isolation() {
        return jdbc.execute((ConnectionCallback<Integer>) Connection::getTransactionIsolation);
    }

    private void awaitJob(int index) {
        assertThat(jobs).hasSize(index + 1);
        assertThat(jobs.get(index)).succeedsWithin(10, TimeUnit.SECONDS);
    }

    private List<Long> recipients() {
        return jdbc.query("""
                SELECT recipient_type, recipient_id FROM notification
                WHERE type = ? AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.associationCouponEventId')) = ?
                """, (rs, row) -> {
            assertThat(rs.getString("recipient_type")).isEqualTo(NotificationType.RECIPIENT_ACCOUNT);
            return rs.getLong("recipient_id");
        }, TYPE, String.valueOf(eventId));
    }

    private void assertCommittedEventAndFund() {
        assertThat(jdbc.queryForObject("SELECT reserved_budget FROM association_coupon_event WHERE id = ?",
                Long.class, eventId)).isEqualTo(50_000);
        assertThat(wallets.balance(WalletOwner.fund(regionId))).isEqualTo(50_000);
        assertThat(jdbc.queryForList("""
                SELECT amount FROM wallet_tx WHERE association_event_id = ? AND type = 'fund_budget_reserved'
                """, Long.class, eventId)).containsExactly(-50_000L);
    }

    private void createEvent() throws Exception {
        accounts.createAssociation(regionId, "e27association", PASSWORD);
        String body = mvc.perform(post("/api/v1/association/coupon-events")
                        .session(login("e27association")).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request())))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        eventId = Long.parseLong(json.readTree(body).get("id").asString());
    }

    private AssociationCouponEventCreateRequest request() {
        return new AssociationCouponEventCreateRequest("미래 시작 행사", "fixed_discount", 5000, null, null, "all",
                null, 10, "2026-12-01T00:00:00Z", "2026-12-07T15:00:00Z",
                "2026-12-01T00:00:00Z", "2026-12-14T15:00:00Z");
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("loginId", loginId, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private long member(String loginId) {
        long id = accounts.signupCustomer(loginId, PASSWORD, "회원", null, null).id();
        memberIds.add(id);
        return id;
    }

    private long customerId(long accountId) {
        return jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, accountId);
    }

    private long region(String name) {
        long id = insert("INSERT INTO region (name) VALUES (?)", name);
        regionIds.add(id);
        return id;
    }

    private long store(long region) {
        long id = insert("""
                INSERT INTO store (region_id, name, category, alley, join_status)
                VALUES (?, 'E27 가게', 'cafe', 'center', 'approved')
                """, region);
        storeIds.add(id);
        return id;
    }

    private void reserve(long store, long customer, String reservationNo) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, '2026-11-29 09:00:00', 2, 'confirmed', '2026-11-28 09:00:00')
                """, reservationNo, store, customer);
    }

    private long insert(String sql, Object... args) {
        return tx.execute(transaction -> {
            jdbc.update(sql, args);
            return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        });
    }

    private record InsertObservation(String thread, int isolation, int rows, List<Long> statementCounts) {
    }

    private record Attempt(String key, int isolation, String thread, long started, CompletableFuture<Completion> outcome) {
    }

    private record Completion(int status, long at) {
    }
}

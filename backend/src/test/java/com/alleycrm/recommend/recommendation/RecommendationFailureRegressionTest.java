package com.alleycrm.recommend.recommendation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.config.AfterCommitAsyncConfig;
import com.alleycrm.notification.NotificationService;
import com.alleycrm.notification.NotificationType;
import com.alleycrm.recommend.NextStoreRecommendedEvent;
import com.alleycrm.reservation.ReservationStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "app.after-commit.async=true")
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, RecommendationFailureRegressionTest.FailureConfiguration.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class RecommendationFailureRegressionTest {

    private static final String INJECTED_FAILURE = "추천 알림 저장 직후 주입한 테스트 예외";
    private static final String GUEST_RECIPIENT = "guest_reservation";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired AppClock clock;
    @Autowired TransactionTemplate tx;
    @Autowired FailAfterWrite failure;
    @Autowired @Qualifier(AfterCommitAsyncConfig.EXECUTOR) ThreadPoolTaskExecutor executor;

    @Test
    void 추천_작업_예외는_자체_쓰기만_롤백하고_확정_예약과_예치금을_유지한다(CapturedOutput output) throws Exception {
        clock.setTo(Instant.parse("2026-11-27T01:00:00Z"));
        List<CompletableFuture<Void>> jobs = new CopyOnWriteArrayList<>();
        executor.setTaskDecorator(task -> {
            var done = new CompletableFuture<Void>();
            jobs.add(done);
            return () -> {
                try {
                    task.run();
                    done.complete(null);
                } catch (RuntimeException | Error unexpected) {
                    done.completeExceptionally(unexpected);
                    throw unexpected;
                }
            };
        });

        ResultActions request;
        try {
            long storeId = seedStores();
            request = mvc.perform(post("/api/v1/reservations").with(TestCsrf.csrf(mvc))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("storeId", String.valueOf(storeId),
                                    "startAt", "2026-11-28T09:00:00Z", "partySize", 2, "shareConsent", true,
                                    "guest", Map.of("name", "회귀 테스트 손님", "phone", "01055556666")))));
            // 요청 커밋 과정에서 큐에 넣은 추천 작업과 예약 확정 알림 작업이 모두 끝날 때까지 기다린다.
            CompletableFuture.allOf(jobs.toArray(CompletableFuture<?>[]::new)).get(10, TimeUnit.SECONDS);
        } finally {
            executor.setTaskDecorator(null);
            clock.reset();
        }

        String body = request.andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value(ReservationStatus.CONFIRMED))
                .andReturn().getResponse().getContentAsString();
        long reservationId = Long.parseLong(json.readTree(body).get("id").asString());
        assertThat(failure.completion.get(10, TimeUnit.SECONDS))
                .isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertConfirmedDeposit(jdbc, reservationId);
        assertThat(jdbc.queryForList("""
                SELECT type FROM notification WHERE recipient_type = ? AND recipient_id = ?
                """, String.class, GUEST_RECIPIENT, reservationId))
                .containsExactly(NotificationType.RESERVATION_CONFIRMED);
        assertThat(output.getOut()).contains("커밋 뒤 작업 실패: next-store-recommendation",
                "reservationId=" + reservationId, INJECTED_FAILURE);
    }

    private long seedStores() {
        return tx.execute(status -> {
            jdbc.update("INSERT INTO region (name) VALUES ('추천 실패 검증 권역')");
            long regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            String insertStore = """
                    INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time,
                                       capacity_per_slot, booking_window_days, deposit_per_person)
                    VALUES (?, ?, ?, 'center', 'approved', '10:00', '22:00', 5, 7, ?)
                    """;
            jdbc.update(insertStore, regionId, "예약 가게", "cafe", 1000);
            long storeId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            jdbc.update(insertStore, regionId, "추천 후보 가게", "dessert", 0);
            return storeId;
        });
    }

    private static void assertConfirmedDeposit(JdbcTemplate jdbc, long reservationId) {
        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, reservationId))
                .isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(jdbc.queryForList("SELECT amount FROM wallet_tx WHERE reservation_id = ? AND type = 'deposit_paid'",
                Long.class, reservationId)).containsExactly(-2000L);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FailureConfiguration {

        @Bean
        FailAfterWrite recommendationFailure(JdbcTemplate jdbc, NotificationService notifications) {
            return new FailAfterWrite(jdbc, notifications);
        }
    }

    static class FailAfterWrite {

        private final JdbcTemplate jdbc;
        private final NotificationService notifications;
        private final CompletableFuture<Integer> completion = new CompletableFuture<>();

        FailAfterWrite(JdbcTemplate jdbc, NotificationService notifications) {
            this.jdbc = jdbc;
            this.notifications = notifications;
        }

        // 실제 추천 결과를 발행한 스레드와 트랜잭션에서만 테스트용 쓰기와 실패를 주입한다.
        @EventListener
        public void onRecommendation(NextStoreRecommendedEvent event) {
            long reservationId = event.reservationId();
            assertThat(Thread.currentThread().getName()).startsWith("after-commit-");
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertConfirmedDeposit(jdbc, reservationId);

            notifications.notifyGuestReservation(reservationId, NotificationType.NEXT_STORE_RECOMMENDED,
                    Map.of("reservationId", String.valueOf(reservationId), "baseStoreId", String.valueOf(event.storeId())));
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM notification WHERE recipient_type = ? AND recipient_id = ? AND type = ?
                    """, Long.class, GUEST_RECIPIENT, reservationId,
                    NotificationType.NEXT_STORE_RECOMMENDED)).isEqualTo(1L);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    completion.complete(status);
                }
            });
            throw new IllegalStateException(INJECTED_FAILURE);
        }
    }
}

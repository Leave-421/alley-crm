package com.alleycrm.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * D29(개발 저장소 #461): 실제 예약 API에서 커밋 뒤 작업 큐가 가득 차도 예약은 201로 끝나고 저장된 채 남으며,
 * 버려진 후속 작업은 ERROR 로그에 남는다. 스레드 1 · 큐 1로 줄이고 스레드를 붙잡아 포화를 만든다.
 */
@SpringBootTest(properties = {"app.after-commit.async=true", "app.after-commit.threads=1", "app.after-commit.queue=1"})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class AfterCommitSaturationTest {

    static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AppClock clock;
    @Autowired
    AfterCommitTasks tasks;
    @Autowired
    @Qualifier(AfterCommitAsyncConfig.EXECUTOR)
    ThreadPoolTaskExecutor executor;

    long regionId;
    long storeId;
    final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        jdbc.update("INSERT INTO region (name) VALUES ('포화 권역')");
        regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, capacity_per_slot)
                VALUES (?, '포화 가게', 'cafe', 'center', 'approved', '10:00', '22:00', 1)
                """, regionId);
        storeId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @AfterEach
    void clean() throws Exception {
        release.countDown();
        long deadline = System.currentTimeMillis() + 10_000;
        int idle = 0;
        while (idle < 2) {
            boolean empty = executor.getActiveCount() == 0 && executor.getThreadPoolExecutor().getQueue().isEmpty();
            idle = empty ? idle + 1 : 0;
            if (idle == 2) break;
            if (System.currentTimeMillis() > deadline) throw new IllegalStateException("실행기가 비지 않음");
            Thread.sleep(100);
        }
        clock.reset();
        List<Long> reservations = jdbc.queryForList("SELECT id FROM reservation WHERE store_id = ?", Long.class, storeId);
        List<Long> customers = jdbc.queryForList("SELECT DISTINCT customer_id FROM reservation WHERE store_id = ?", Long.class, storeId);
        for (long r : reservations) {
            jdbc.update("DELETE FROM notification WHERE recipient_type = 'guest_reservation' AND recipient_id = ?", r);
            jdbc.update("DELETE FROM share_consent WHERE reservation_id = ?", r);
        }
        jdbc.update("DELETE FROM reservation WHERE store_id = ?", storeId);
        for (long c : customers) {
            jdbc.update("DELETE FROM visitor WHERE customer_id = ?", c);
            jdbc.update("DELETE FROM customer WHERE id = ?", c);
        }
        jdbc.update("DELETE FROM store WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM region WHERE id = ?", regionId);
    }

    @Test
    void 큐가_가득_차도_예약은_201로_저장되고_버려진_후속_작업은_ERROR로_남는다(CapturedOutput out) throws Exception {
        tasks.run("blocker", "test", () -> await()); // 스레드 1개를 붙잡는다
        tasks.run("filler", "test", () -> { }); // 큐 1칸을 채운다

        String body = mvc.perform(post("/api/v1/reservations").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", String.valueOf(storeId),
                                "startAt", "2026-11-28T09:00:00Z", "partySize", 2, "shareConsent", true,
                                "guest", Map.of("name", "비회원", "phone", "01055556666")))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        long id = Long.parseLong(json.readTree(body).get("id").asString());
        assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, id)).isEqualTo("confirmed");
        assertThat(out.getOut()).contains("커밋 뒤 작업 거절").contains("reservationId=" + id);
    }

    private void await() {
        try {
            release.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

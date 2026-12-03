package com.alleycrm.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.config.AfterCommitAsyncConfig;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/**
 * D29(개발 저장소 #461): 커밋 뒤 작업을 실행기 스레드로 돌리는 운영 설정(app.after-commit.async=true)에서도
 * 예약 직후 사장님 SSE로 reservation_booked가 도착한다. 다른 테스트는 동기 모드로 돈다.
 */
@SpringBootTest(properties = "app.after-commit.async=true")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OwnerNotificationStreamAsyncTest {

    static final String PASSWORD = "password1";
    static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AccountService accountService;
    @Autowired
    AppClock clock;
    @Autowired
    @Qualifier(AfterCommitAsyncConfig.EXECUTOR)
    ThreadPoolTaskExecutor executor;

    long regionId;
    long storeId;
    String owner;
    long ownerId;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        jdbc.update("INSERT INTO region (name) VALUES ('비동기 알림 권역')");
        regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, capacity_per_slot)
                VALUES (?, '비동기 가게', 'cafe', 'center', 'approved', '10:00', '22:00', 1)
                """, regionId);
        storeId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        owner = "sseasync" + System.nanoTime();
        ownerId = accountService.createOwner(storeId, owner, PASSWORD).id();
    }

    @AfterEach
    void clean() throws Exception {
        clock.reset();
        awaitIdle(); // 실행기에 남은 후속 작업이 끝난 뒤 지운다(끝나기 전에 지우면 뒤늦게 알림이 생긴다)
        // 이 테스트가 만든 알림만: 사장님 계정 앞, 이 가게 예약의 비회원 앞
        jdbc.update("DELETE FROM notification WHERE recipient_type = 'account' AND recipient_id = ?", ownerId);
        jdbc.update("DELETE FROM notification WHERE recipient_type = 'guest_reservation' AND recipient_id IN (SELECT id FROM reservation WHERE store_id = ?)",
                storeId);
        List<Long> customers = jdbc.queryForList("SELECT DISTINCT customer_id FROM reservation WHERE store_id = ?", Long.class, storeId);
        jdbc.update("DELETE FROM share_consent WHERE reservation_id IN (SELECT id FROM reservation WHERE store_id = ?)", storeId);
        jdbc.update("DELETE FROM reservation WHERE store_id = ?", storeId);
        for (long c : customers) {
            jdbc.update("DELETE FROM visitor WHERE customer_id = ?", c);
            jdbc.update("DELETE FROM customer WHERE id = ?", c);
        }
        jdbc.update("DELETE FROM account WHERE login_id LIKE 'sseasync%'");
        jdbc.update("DELETE FROM store WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM region WHERE id = ?", regionId);
    }

    @Test
    void 비동기_모드에서도_예약_직후_사장님_SSE로_새_예약이_온다() throws Exception {
        MvcResult stream = mvc.perform(get("/api/v1/owner/notifications/stream").accept(MediaType.TEXT_EVENT_STREAM).session(login()))
                .andExpect(request().asyncStarted())
                .andReturn();

        String reservationId = reserve();

        String body = "";
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            body = stream.getResponse().getContentAsString();
            if (body.contains("reservation_booked")) break;
            Thread.sleep(50);
        }
        assertThat(body).contains("event:notification").contains("\"type\":\"reservation_booked\"")
                .contains("\"reservationId\":\"" + reservationId + "\"");
    }

    private void awaitIdle() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        int idle = 0;
        while (idle < 2) {
            boolean empty = executor.getActiveCount() == 0 && executor.getThreadPoolExecutor().getQueue().isEmpty();
            idle = empty ? idle + 1 : 0;
            if (idle == 2) break;
            if (System.currentTimeMillis() > deadline) throw new IllegalStateException("커밋 뒤 작업이 10초 안에 끝나지 않음");
            Thread.sleep(100);
        }
    }

    private String reserve() throws Exception {
        String body = mvc.perform(post("/api/v1/reservations").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", String.valueOf(storeId),
                                "startAt", "2026-11-28T09:00:00Z", "partySize", 2, "shareConsent", true,
                                "guest", Map.of("name", "비회원", "phone", "01077778888")))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asString();
    }

    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + owner + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }
}

package com.alleycrm.reservation.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/**
 * D29(개발 저장소 #461): 선착순 예약 동시성. 시작 장벽으로 요청을 한꺼번에 보내고, 응답과 커밋된 예약을 함께 본다.
 * 요청 도착 순서(FIFO)는 보장하지 않는다 — 정원 · 손님 중복 조건만 지키면 된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ReservationConcurrencyTest {

    /** 2026-11-27(금) 10:00 Asia/Seoul */
    static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");
    static final String SLOT = "2026-11-28T09:00:00Z"; // 토 18:00

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    ObjectMapper json;

    long storeId;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        jdbc.update("INSERT INTO region (name) VALUES ('권역')");
        long region = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, closed_days)
                VALUES (?, '가게', 'cafe', 'center', 'approved', '10:00', '22:00', 'mon')
                """, region);
        storeId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @AfterEach
    void clean() {
        clock.reset();
        for (String t : new String[] {"share_consent", "reservation", "customer", "account", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @RepeatedTest(5)
    void 남은_자리_1개에_3명이_동시에_신청하면_1명만_성공하고_2명은_마감() throws Exception {
        List<Integer> codes = concurrently(List.of(req(SLOT, "01000000001"), req(SLOT, "01000000002"), req(SLOT, "01000000003")));

        assertThat(codes).filteredOn(c -> c == 201).hasSize(1);
        assertThat(codes).filteredOn(c -> c == 409).hasSize(2);
        assertThat(activeAt(SLOT)).isEqualTo(1);
    }

    @RepeatedTest(5)
    void 남은_자리_2개에_3명이_동시에_신청하면_2명만_성공() throws Exception {
        jdbc.update("UPDATE store SET capacity_per_slot = 2 WHERE id = ?", storeId);

        List<Integer> codes = concurrently(List.of(req(SLOT, "01000000001"), req(SLOT, "01000000002"), req(SLOT, "01000000003")));

        assertThat(codes).filteredOn(c -> c == 201).hasSize(2);
        assertThat(codes).filteredOn(c -> c == 409).hasSize(1);
        assertThat(activeAt(SLOT)).isEqualTo(2);
    }

    @RepeatedTest(5)
    void 같은_비회원_전화번호로_같은_시각에_동시에_신청하면_1건만() throws Exception {
        jdbc.update("UPDATE store SET capacity_per_slot = 3 WHERE id = ?", storeId);

        List<Integer> codes = concurrently(List.of(req(SLOT, "01000000009"), req(SLOT, "01000000009"), req(SLOT, "01000000009")));

        assertThat(codes).filteredOn(c -> c == 201).hasSize(1);
        assertThat(activeAt(SLOT)).isEqualTo(1);
    }

    @Test
    void 같은_가게_다른_시각은_동시에_신청해도_모두_성공() throws Exception {
        List<Integer> codes = concurrently(List.of(req("2026-11-28T09:00:00Z", "01000000001"),
                req("2026-11-28T09:30:00Z", "01000000002"), req("2026-11-28T10:00:00Z", "01000000003")));

        assertThat(codes).containsOnly(201);
    }

    private Map<String, Object> req(String startAt, String phone) {
        return Map.of("storeId", String.valueOf(storeId), "startAt", startAt, "partySize", 2,
                "shareConsent", true, "guest", Map.of("name", "손님", "phone", phone));
    }

    /** 요청을 시작 장벽으로 동시에 보내고 응답 코드를 돌려준다 */
    private List<Integer> concurrently(List<Map<String, Object>> bodies) throws Exception {
        CyclicBarrier start = new CyclicBarrier(bodies.size());
        ExecutorService pool = Executors.newFixedThreadPool(bodies.size());
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (Map<String, Object> body : bodies) {
                String content = json.writeValueAsString(body);
                futures.add(pool.submit(() -> {
                    var csrf = TestCsrf.csrf(mvc);
                    start.await(5, TimeUnit.SECONDS);
                    MvcResult r = mvc.perform(post("/api/v1/reservations").with(csrf)
                            .contentType(MediaType.APPLICATION_JSON).content(content)).andReturn();
                    return r.getResponse().getStatus();
                }));
            }
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> f : futures) {
                codes.add(f.get(20, TimeUnit.SECONDS));
            }
            return codes;
        } finally {
            pool.shutdownNow();
        }
    }

    private int activeAt(String startAt) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM reservation WHERE store_id = ? AND start_at = ? AND status IN ('requested', 'confirmed')
                """, Integer.class, storeId, java.time.LocalDateTime.ofInstant(Instant.parse(startAt), java.time.ZoneOffset.UTC));
    }
}

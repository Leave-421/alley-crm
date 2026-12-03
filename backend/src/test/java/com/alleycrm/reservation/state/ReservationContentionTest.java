package com.alleycrm.reservation.state;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.reservation.ReservationStateService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

/**
 * D29(개발 저장소 #461) 경합: 신규 · 변경 · 손님 취소 · 사장님 취소가 같은 자리를 두고 동시에 들어와도
 * 정원을 넘지 않고, 실패한 요청은 예약금 · 예약을 일부만 바꾸지 않는다. 각 경우를 여러 번 반복한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ReservationContentionTest {

    /** 2026-11-27(금) 10:00 Asia/Seoul */
    static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");
    static final Instant H18 = Instant.parse("2026-11-28T09:00:00Z"); // 토 18:00
    static final Instant H1830 = Instant.parse("2026-11-28T09:30:00Z");
    static final Instant H19 = Instant.parse("2026-11-28T10:00:00Z");

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    ObjectMapper json;
    @Autowired
    ReservationStateService states;

    long storeId;
    long customerA;
    long customerB;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        long region = insert("INSERT INTO region (name) VALUES ('권역')");
        storeId = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, capacity_per_slot)"
                + " VALUES (" + region + ", '가게', 'cafe', 'center', 'approved', '10:00', '22:00', 1)");
        jdbc.update("INSERT INTO account (login_id, password_hash, role, store_id) VALUES ('owner1', 'x', 'owner', ?)", storeId);
        long accA = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('memberA', 'x', 'customer')");
        customerA = insert("INSERT INTO customer (type, account_id) VALUES ('member', " + accA + ")");
        long accB = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('memberB', 'x', 'customer')");
        customerB = insert("INSERT INTO customer (type, account_id) VALUES ('member', " + accB + ")");
    }

    @AfterEach
    void clean() {
        clock.reset();
        for (String t : new String[] {"notification", "wallet_tx", "wallet", "share_consent", "reservation", "customer", "account", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @RepeatedTest(5)
    void 변경과_신규가_같은_빈_자리를_두고_동시에_들어오면_하나만() throws Exception {
        long r = reservation(customerA, H18);

        List<Object> results = concurrently(List.of(
                () -> states.change(customerA, r, H19, null),
                () -> guestBook(H19, "01000000001")));

        assertThat(results).filteredOn(ReservationContentionTest::succeeded).hasSize(1);
        assertThat(activeAt(H19)).isEqualTo(1);
        // 변경이 이겼으면 18시가 비고, 신규가 이겼으면 18시 예약이 그대로 남는다(어느 쪽이든 활성은 1건)
        assertThat(activeAt(H18) + activeAt(H19)).isEqualTo(succeeded(results.get(0)) ? 1 : 2);
    }

    @RepeatedTest(20) // 교착은 타이밍에 따라 드러나서 더 많이 반복한다(D29: 잠금 순서가 반대였던 문제)
    void 두_손님이_같은_빈_자리로_동시에_변경하면_하나만_바뀌고_나머지는_원래_예약_그대로() throws Exception {
        long r1 = reservation(customerA, H18);
        long r2 = reservation(customerB, H1830);

        List<Object> results = concurrently(List.of(
                () -> states.change(customerA, r1, H19, null),
                () -> states.change(customerB, r2, H19, null)));

        assertThat(results).filteredOn(ReservationContentionTest::succeeded).hasSize(1);
        assertThat(activeAt(H19)).isEqualTo(1);
        // 실패한 쪽은 원래 시각에 그대로 남는다
        assertThat(activeAt(H18) + activeAt(H1830)).isEqualTo(1);
    }

    @RepeatedTest(5)
    void 손님_취소와_신규가_같은_자리에_동시에_들어와도_정원을_넘지_않는다() throws Exception {
        long r = reservation(customerA, H18); // 정원 1이 찬 자리

        List<Object> results = concurrently(List.of(
                () -> states.cancelByCustomer(customerA, r),
                () -> guestBook(H18, "01000000001")));

        assertThat(succeeded(results.get(0))).isTrue(); // 취소는 늘 된다
        assertThat(activeAt(H18)).isLessThanOrEqualTo(1);
        // 신규가 성공했다면 취소가 먼저 끝난 것이다
        if (succeeded(results.get(1))) {
            assertThat(statusOf(r)).isEqualTo("canceled");
            assertThat(activeAt(H18)).isEqualTo(1);
        }
    }

    @RepeatedTest(5)
    void 사장님_취소와_신규가_같은_자리에_동시에_들어와도_정원을_넘지_않는다() throws Exception {
        long r = reservation(customerA, H18);

        List<Object> results = concurrently(List.of(
                () -> states.cancelByOwner(storeId, r, "재료 소진"),
                () -> guestBook(H18, "01000000001")));

        assertThat(succeeded(results.get(0))).isTrue();
        assertThat(activeAt(H18)).isLessThanOrEqualTo(1);
        if (succeeded(results.get(1))) {
            assertThat(statusOf(r)).isEqualTo("canceled");
        }
    }

    @RepeatedTest(5)
    void 잔액이_한_건분뿐인_회원이_두_자리를_동시에_예약하면_한_건만_되고_잔액은_마이너스가_되지_않는다() throws Exception {
        jdbc.update("UPDATE store SET deposit_per_person = 10000, capacity_per_slot = 5 WHERE id = ?", storeId);
        mvc.perform(post("/api/v1/wallets/me/charge").with(TestCsrf.csrf(mvc)).with(user("memberA"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\": 20000}")); // 2명 × 10,000 = 한 건분

        List<Object> results = concurrently(List.of(
                () -> memberBook("memberA", H18),
                () -> memberBook("memberA", H19)));

        assertThat(results).filteredOn(ReservationContentionTest::succeeded).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservation WHERE customer_id = ? AND status = 'confirmed'",
                Integer.class, customerA)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT balance FROM wallet WHERE owner_type = 'customer' AND owner_id = ?",
                Long.class, customerA)).isZero();
        // 실패한 요청은 예약금 거래를 남기지 않는다
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet_tx WHERE type = 'deposit_paid'", Integer.class)).isEqualTo(1);
    }

    // ---- 도우미

    private Integer guestBook(Instant start, String phone) throws Exception {
        return book(post("/api/v1/reservations"), start, Map.of("name", "손님", "phone", phone));
    }

    private Integer memberBook(String login, Instant start) throws Exception {
        return book(post("/api/v1/reservations").with(user(login)), start, null);
    }

    private Integer book(MockHttpServletRequestBuilder req, Instant start, Map<String, Object> guest) throws Exception {
        var body = new java.util.HashMap<String, Object>(Map.of("storeId", String.valueOf(storeId), "startAt", start.toString(),
                "partySize", 2, "shareConsent", true));
        if (guest != null) body.put("guest", guest);
        int code = mvc.perform(req.with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andReturn().getResponse().getStatus();
        if (code != 201) throw new IllegalStateException("HTTP " + code);
        return code;
    }

    /** 성공이면 결과, 실패(ApiException · HTTP 실패)면 그 예외를 담는다 */
    private List<Object> concurrently(List<Callable<?>> tasks) throws Exception {
        CyclicBarrier start = new CyclicBarrier(tasks.size());
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<?> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        return task.call();
                    } catch (ApiException | IllegalStateException e) {
                        return e;
                    }
                }));
            }
            List<Object> results = new ArrayList<>();
            for (Future<Object> f : futures) {
                results.add(f.get(20, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private static boolean succeeded(Object result) {
        return !(result instanceof Exception);
    }

    private long reservation(long customer, Instant start) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, confirmed_at)"
                + " VALUES ('" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + storeId + ", " + customer + ", '"
                + LocalDateTime.ofInstant(start, ZoneOffset.UTC) + "', 2, 'confirmed', '2026-11-26 00:00:00', '2026-11-26 00:00:00')");
    }

    private int activeAt(Instant start) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM reservation WHERE store_id = ? AND start_at = ? AND status = 'confirmed'",
                Integer.class, storeId, LocalDateTime.ofInstant(start, ZoneOffset.UTC));
    }

    private String statusOf(long id) {
        return jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, id);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

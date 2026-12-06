package com.alleycrm.recommend.record;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.recommend.domain.ReasonType;
import com.alleycrm.recommend.domain.RecommendationBadge;
import com.alleycrm.recommend.visitor.VisitorCookie;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 가게 2 ~ 3곳 묶음의 같은 노출 · 정식 제안 요청이 동시에 와도 모두 성공하고 같은 ID를 받는다(CONTRACTS_API 3.1 · 3.3).
 * 묶음 순서가 가게 ID 오름차순이 아니면(화면 순서: 방문 기반 먼저) 저장 중 교착으로 일부 요청이 실패하던 것의 회귀 테스트.
 * 실제 커밋이 필요해 테스트 트랜잭션을 쓰지 않고, 만든 행은 끝나고 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ExplorationRecordBundleConcurrencyTest {

    private static final int REQUESTS = 8;
    /** 묶음 순서(가게 인덱스): 오름차순 · 역순 · 섞임. 화면 순서는 오름차순이 아닐 수 있다. */
    private static final List<List<Integer>> ORDERS = List.of(List.of(0), List.of(0, 1), List.of(1, 0),
            List.of(0, 1, 2), List.of(2, 1, 0), List.of(1, 2, 0));

    @Autowired
    ExplorationRecordService service;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    long region;
    long baseStore;
    List<Long> stores = new ArrayList<>();
    long customer;
    long reservation;
    long visitor;
    String anonId;

    @BeforeEach
    void seed() {
        region = insert("INSERT INTO region (name) VALUES ('묶음 동시성 권역')");
        baseStore = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", '기준', 'cafe', 'center', 'approved')");
        for (int i = 0; i < 3; i++) {
            stores.add(insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", 'S" + i + "', 'pub', 'center', 'approved')"));
        }
        customer = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '손님', '01044441111')");
        reservation = insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, requested_at) "
                + "VALUES ('E3-B1', " + baseStore + ", " + customer + ", NOW(6), 2, NOW(6))");
        anonId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO visitor (anon_id) VALUES (?)", anonId);
        visitor = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM recommendation_exposure WHERE visitor_id = ?", visitor);
        jdbc.update("DELETE FROM course_proposal WHERE base_reservation_id = ?", reservation);
        jdbc.update("DELETE FROM reservation WHERE id = ?", reservation);
        jdbc.update("DELETE FROM visitor WHERE id = ?", visitor);
        jdbc.update("DELETE FROM customer WHERE id = ?", customer);
        jdbc.update("DELETE FROM store WHERE region_id = ?", region);
        jdbc.update("DELETE FROM region WHERE id = ?", region);
    }

    @Test
    void 같은_노출_묶음이_동시에_8건_와도_순서와_상관없이_모두_성공하고_같은_ID() throws Exception {
        for (List<Integer> order : ORDERS) {
            UUID display = UUID.randomUUID();
            List<ExposureItem> items = items(order);

            List<List<RecordedExposure>> results = runConcurrently(() -> exposures(display, items));

            List<Long> requested = items.stream().map(ExposureItem::storeId).toList();
            for (List<RecordedExposure> r : results) {
                assertThat(r).as("응답은 요청 순서 %s", order).extracting(RecordedExposure::storeId).containsExactlyElementsOf(requested);
                assertThat(r).isEqualTo(results.get(0));
            }
            assertThat(rows("SELECT COUNT(*) FROM recommendation_exposure WHERE visitor_id = ? AND display_id = ?",
                    visitor, display.toString())).as("묶음 %s 행 수", order).isEqualTo(items.size());
            // 순위 · 배지는 가게마다 요청 값 그대로(저장 순서와 상관없음)
            for (ExposureItem item : items) {
                Map<String, Object> row = jdbc.queryForMap("SELECT `rank`, badge FROM recommendation_exposure "
                        + "WHERE visitor_id = ? AND display_id = ? AND recommended_store_id = ?", visitor, display.toString(), item.storeId());
                assertThat(((Number) row.get("rank")).intValue()).isEqualTo(item.rank());
                assertThat(row.get("badge")).isEqualTo(item.badge().code());
            }
        }
    }

    @Test
    void 같은_정식_제안_묶음이_동시에_8건_와도_순서와_상관없이_모두_성공하고_같은_ID() throws Exception {
        for (List<Integer> order : ORDERS) {
            jdbc.update("DELETE FROM course_proposal WHERE base_reservation_id = ?", reservation);
            List<Long> ids = order.stream().map(stores::get).toList();

            List<List<RecordedProposal>> results = runConcurrently(() -> service.recordProposals(reservation, ids));

            for (List<RecordedProposal> r : results) {
                assertThat(r).as("응답은 요청 순서 %s", order).extracting(RecordedProposal::storeId).containsExactlyElementsOf(ids);
                assertThat(r).isEqualTo(results.get(0));
            }
            assertThat(rows("SELECT COUNT(*) FROM course_proposal WHERE base_reservation_id = ?", reservation))
                    .as("묶음 %s 행 수", order).isEqualTo(ids.size());
        }
    }

    @Test
    void 비회원의_동시_POST_8건이_가게별로_같은_제안_ID를_반환한다() throws Exception {
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/v1/guest/lookup")
                .with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"reservationNo":"E3-B1","phone":"01044441111"}
                        """))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
        List<String> requested = List.of(stores.get(2), stores.get(0), stores.get(1)).stream().map(String::valueOf).toList();
        String body = json.writeValueAsString(Map.of("baseReservationId", String.valueOf(reservation), "storeIds", requested));
        var csrf = TestCsrf.csrf(mvc);

        List<JsonNode> responses = runConcurrently(() -> json.readTree(mvc.perform(post("/api/v1/course-proposals")
                .session(session).with(csrf).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("items"));

        JsonNode first = responses.getFirst();
        assertThat(responses).allSatisfy(items -> assertThat(items).isEqualTo(first));
        assertThat(first.valueStream().map(item -> item.get("storeId").asString()).toList())
                .containsExactlyElementsOf(requested);
        assertThat(first.valueStream().map(item -> item.get("courseProposalId").asLong()).toList()).doesNotHaveDuplicates();
        assertThat(rows("SELECT COUNT(*) FROM course_proposal WHERE base_reservation_id = ?", reservation)).isEqualTo(3);
    }

    @Test
    void 부분적으로_겹치는_정식_제안_묶음이_동시에_와도_가게마다_한_건_같은_ID() throws Exception {
        List<List<Long>> bundles = List.of(List.of(stores.get(0), stores.get(1), stores.get(2)), List.of(stores.get(2), stores.get(1)),
                List.of(stores.get(1), stores.get(0)), List.of(stores.get(2), stores.get(0), stores.get(1)));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(REQUESTS);
        List<Future<List<RecordedProposal>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < REQUESTS; i++) {
                List<Long> bundle = bundles.get(i % bundles.size());
                futures.add(pool.submit(() -> {
                    start.await();
                    return service.recordProposals(reservation, bundle);
                }));
            }
            start.countDown();
            Map<Long, Long> idByStore = new HashMap<>();
            for (Future<List<RecordedProposal>> f : futures) {
                for (RecordedProposal p : f.get(30, TimeUnit.SECONDS)) {
                    assertThat(idByStore.computeIfAbsent(p.storeId(), k -> p.courseProposalId())).isEqualTo(p.courseProposalId());
                }
            }
            assertThat(idByStore).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
        assertThat(rows("SELECT COUNT(*) FROM course_proposal WHERE base_reservation_id = ?", reservation)).isEqualTo(3);
    }

    @Test
    void 같은_displayId_재전송은_같은_ID_다른_displayId는_새_기록() {
        List<ExposureItem> items = items(List.of(2, 0, 1));
        UUID display = UUID.randomUUID();
        List<RecordedExposure> first = exposures(display, items);
        List<RecordedExposure> resent = exposures(display, items(List.of(1, 2, 0))); // 같은 표시, 다른 순서로 다시 보냄
        assertThat(resent.stream().collect(java.util.stream.Collectors.toMap(RecordedExposure::storeId, RecordedExposure::exposureId)))
                .isEqualTo(first.stream().collect(java.util.stream.Collectors.toMap(RecordedExposure::storeId, RecordedExposure::exposureId)));

        List<RecordedExposure> again = exposures(UUID.randomUUID(), items);
        assertThat(again).extracting(RecordedExposure::exposureId).doesNotContainAnyElementsOf(
                first.stream().map(RecordedExposure::exposureId).toList());
        assertThat(rows("SELECT COUNT(*) FROM recommendation_exposure WHERE visitor_id = ?", visitor)).isEqualTo(6);
    }

    @Test
    void 저장_중_하나라도_실패하면_묶음_전체를_남기지_않는다() {
        long missingStore = stores.get(2) + 1000;
        List<ExposureItem> items = List.of(item(stores.get(1), 1), new ExposureItem(missingStore, 2, RecommendationBadge.VISIT_DATA,
                ReasonType.VISIT_DATA), item(stores.get(0), 3));
        assertThatThrownBy(() -> exposures(UUID.randomUUID(), items)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(rows("SELECT COUNT(*) FROM recommendation_exposure WHERE visitor_id = ?", visitor)).isZero();

        assertThatThrownBy(() -> service.recordProposals(reservation, List.of(stores.get(1), missingStore, stores.get(0))))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(rows("SELECT COUNT(*) FROM course_proposal WHERE base_reservation_id = ?", reservation)).isZero();
    }

    private List<ExposureItem> items(List<Integer> order) {
        List<ExposureItem> items = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            items.add(item(stores.get(order.get(i)), i + 1));
        }
        return items;
    }

    private static ExposureItem item(long storeId, int rank) {
        return new ExposureItem(storeId, rank, rank == 1 ? RecommendationBadge.VISIT_DATA : RecommendationBadge.LOCAL_POPULAR,
                rank == 1 ? ReasonType.VISIT_DATA : ReasonType.DISTANCE);
    }

    private List<RecordedExposure> exposures(UUID display, List<ExposureItem> items) {
        bindBrowser(anonId);
        try {
            return service.recordExposures(display, baseStore, 0, items);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private static <T> List<T> runConcurrently(Callable<T> task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(REQUESTS);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < REQUESTS; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS)); // 하나라도 실패(교착 등)하면 여기서 테스트 실패
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private int rows(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private static void bindBrowser(String cookieValue) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(VisitorCookie.NAME, cookieValue));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, new MockHttpServletResponse()));
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

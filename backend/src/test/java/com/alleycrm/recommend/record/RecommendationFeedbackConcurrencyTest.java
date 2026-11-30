package com.alleycrm.recommend.record;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.recommend.visitor.VisitorCookie;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 추천 거절 · 리롤 기록의 동시 요청(CONTRACTS_API 3.11 「같은 (노출, 종류)는 한 번만」, #329 후속). 같은 노출의 요청은 노출 행 잠금으로
 * 줄 서고, 잠금 뒤에 최신 기록을 다시 본다. 실제 커밋이 필요해 테스트 트랜잭션을 쓰지 않고, 만든 행은 끝나고 지운다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class RecommendationFeedbackConcurrencyTest {

    private static final int REQUESTS = 8;

    @Autowired
    ExplorationRecordService service;

    @MockitoSpyBean
    ExplorationRecordRepository records;

    @Autowired
    JdbcTemplate jdbc;

    long region;
    long visitor;
    String anonId;
    List<Long> exposures;

    @BeforeEach
    void seed() {
        region = insert("INSERT INTO region (name) VALUES ('피드백 동시성 권역')");
        long base = store("기준");
        anonId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO visitor (anon_id) VALUES (?)", anonId);
        visitor = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        String display = UUID.randomUUID().toString();
        exposures = new ArrayList<>();
        for (String name : List.of("A", "B", "C")) {
            exposures.add(insert("INSERT INTO recommendation_exposure (visitor_id, display_id, base_store_id, recommended_store_id, "
                    + "`rank`, page, badge, shown_at) VALUES (" + visitor + ", '" + display + "', " + base + ", " + store(name)
                    + ", 1, 0, 'local_popular', NOW(6))"));
        }
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE f FROM recommendation_feedback f JOIN recommendation_exposure e ON e.id = f.exposure_id "
                + "WHERE e.visitor_id = ?", visitor);
        jdbc.update("DELETE FROM recommendation_exposure WHERE visitor_id = ?", visitor);
        jdbc.update("DELETE FROM visitor WHERE id = ?", visitor);
        jdbc.update("DELETE FROM store WHERE region_id = ?", region);
        jdbc.update("DELETE FROM region WHERE id = ?", region);
    }

    /**
     * 먼저 온 요청이 '기록 없음'을 확인한 뒤 멈춘 사이에 같은 요청이 오는 경우를 고정해 재현한다. 뒤 요청은 앞 요청이 끝날 때까지
     * 기다렸다가 앞 요청이 남긴 기록을 보고 새로 만들지 않는다.
     */
    @Test
    void 앞_요청이_확인하고_저장하기_전에_같은_요청이_와도_1건() throws Exception {
        CountDownLatch firstChecked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondChecked = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            Object exists = invocation.callRealMethod();
            if (calls.getAndIncrement() == 0) {
                firstChecked.countDown();
                releaseFirst.await(30, TimeUnit.SECONDS);
            } else {
                secondChecked.countDown();
            }
            return exists;
        }).when(records).feedbackExists(anyLong(), anyString());
        long exposure = exposures.get(0);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = pool.submit(() -> feedback("reject", List.of(exposure)));
            assertThat(firstChecked.await(30, TimeUnit.SECONDS)).isTrue();
            Future<?> second = pool.submit(() -> feedback("reject", List.of(exposure)));
            boolean secondCheckedWhileFirstOpen = secondChecked.await(2, TimeUnit.SECONDS);
            releaseFirst.countDown();
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);

            assertThat(count(exposure, "reject")).isEqualTo(1);
            assertThat(secondCheckedWhileFirstOpen).as("뒤 요청은 앞 요청이 끝날 때까지 기록을 확인하지 못하고 기다린다").isFalse();
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void 같은_노출에_거절과_리롤이_동시에_와도_종류마다_1건() throws Exception {
        long exposure = exposures.get(0);
        List<Runnable> tasks = new ArrayList<>();
        for (int i = 0; i < REQUESTS; i++) {
            String type = i % 2 == 0 ? "reject" : "reroll";
            tasks.add(() -> feedback(type, List.of(exposure)));
        }

        runConcurrently(tasks);

        assertThat(count(exposure, "reject")).isEqualTo(1);
        assertThat(count(exposure, "reroll")).isEqualTo(1);
    }

    @Test
    void 여러_노출을_서로_다른_순서로_동시에_보내도_교착_없이_노출마다_1건() throws Exception {
        List<Long> forward = exposures;
        List<Long> backward = exposures.reversed();
        List<Runnable> tasks = new ArrayList<>();
        for (int i = 0; i < REQUESTS; i++) {
            List<Long> ids = i % 2 == 0 ? forward : backward;
            tasks.add(() -> feedback("reroll", ids));
        }

        runConcurrently(tasks); // 교착으로 한 요청이라도 실패하면 여기서 예외

        for (long exposure : exposures) {
            assertThat(count(exposure, "reroll")).isEqualTo(1);
        }
    }

    /**
     * 앞 요청이 첫 노출만 잠근 채 멈춘 사이에 역순 요청이 오는 경우를 고정한다. 보낸 순서대로 잠그면 서로 상대의 잠금을 기다리는 교착이
     * 되지만, 둘 다 ID 오름차순으로 잠가 뒤 요청은 첫 노출에서 기다린다.
     */
    @Test
    void 앞_요청이_첫_노출을_잠근_사이에_역순_요청이_와도_교착_없이_둘_다_끝난다() throws Exception {
        CountDownLatch firstLocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            if (calls.getAndIncrement() == 0) {
                firstLocked.countDown();
                releaseFirst.await(30, TimeUnit.SECONDS);
            }
            return result;
        }).when(records).lockExposure(anyLong());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = pool.submit(() -> feedback("reject", exposures));
            assertThat(firstLocked.await(30, TimeUnit.SECONDS)).isTrue();
            Future<?> second = pool.submit(() -> feedback("reject", exposures.reversed()));
            Thread.sleep(500); // 뒤 요청이 잠금을 기다리기 시작할 시간
            releaseFirst.countDown();
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }

        for (long exposure : exposures) {
            assertThat(count(exposure, "reject")).isEqualTo(1);
        }
    }

    // ---- 준비 ----

    /** 이 브라우저(방문자 쿠키)의 요청으로 기록한다. 로그인하지 않은 요청이라 회원 손님 ID는 없다. */
    private void feedback(String type, List<Long> exposureIds) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(VisitorCookie.NAME, anonId));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, new MockHttpServletResponse()));
        try {
            service.recordFeedback(type, exposureIds, null);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private static void runConcurrently(List<Runnable> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Runnable task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    task.run();
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private int count(long exposure, String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM recommendation_feedback WHERE exposure_id = ? AND type = ?",
                Integer.class, exposure, type);
    }

    private long store(String name) {
        return insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region + ", '" + name
                + "', 'cafe', 'center', 'approved')");
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

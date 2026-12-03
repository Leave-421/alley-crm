package com.alleycrm.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 개발 저장소 #467 · 기획 12-03: 알림 저장 작업의 제한적 재시도 */
@ExtendWith(OutputCaptureExtension.class)
class AfterCommitRetryTest {

    /** 트랜잭션 시작 · 커밋 · 롤백과 격리 수준을 기록한다(DB 없음) */
    static class RecordingTx implements PlatformTransactionManager {
        final List<Integer> isolations = new CopyOnWriteArrayList<>();
        final AtomicInteger commits = new AtomicInteger();
        final AtomicInteger rollbacks = new AtomicInteger();

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            isolations.add(definition.getIsolationLevel());
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            commits.incrementAndGet();
        }

        @Override
        public void rollback(TransactionStatus status) {
            rollbacks.incrementAndGet();
        }
    }

    final RecordingTx tx = new RecordingTx();
    ThreadPoolTaskExecutor executor;
    ThreadPoolTaskScheduler scheduler;

    @AfterEach
    void stop() {
        if (executor != null) executor.shutdown();
        if (scheduler != null) scheduler.shutdown();
    }

    /** 테스트에서는 간격을 짧게(10 · 20 · 40ms, 지터 없음) */
    private AfterCommitTasks tasks(int threads, List<Long> delays) {
        executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.initialize();
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.initialize();
        return new AfterCommitTasks(executor, tx, scheduler, delays, 0);
    }

    private AfterCommitTasks tasks() {
        return tasks(1, List.of(10L, 20L, 40L));
    }

    @Test
    void 첫_실행이_성공하면_다시_시도하지_않는다(CapturedOutput out) throws Exception {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);
        tasks().runWithRetry("notice", "ref-1", () -> {
            runs.incrementAndGet();
            done.countDown();
        });

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(150); // 재시도가 있었다면 이 안에 왔다
        assertThat(runs).hasValue(1);
        assertThat(out.getOut()).doesNotContain("다시 시도");
    }

    @Test
    void 일시적인_오류_뒤_다시_시도해_성공하고_시도마다_새_트랜잭션이며_실패한_시도는_롤백한다() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);
        tasks().runWithRetry("notice", "ref-2", TransactionDefinition.ISOLATION_READ_COMMITTED, () -> {
            if (runs.incrementAndGet() <= 2) throw new CannotAcquireLockException("잠금 대기 시간 초과");
            done.countDown();
        });

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(runs).hasValue(3);
        assertThat(tx.isolations).hasSize(3).containsOnly(TransactionDefinition.ISOLATION_READ_COMMITTED); // 격리 수준 유지
        assertThat(tx.rollbacks).hasValue(2);
        assertThat(tx.commits).hasValue(1);
    }

    @Test
    void 최대_횟수를_넘기면_멈추고_ERROR에_작업_이름_관련_ID_시도_횟수_원인을_남긴다(CapturedOutput out) throws Exception {
        AtomicInteger runs = new AtomicInteger();
        tasks().runWithRetry("notice", "ref-3", () -> {
            runs.incrementAndGet();
            throw new CannotAcquireLockException("교착");
        });

        awaitLog(out, "커밋 뒤 작업 실패: notice ref-3 (시도 4)");
        Thread.sleep(150);
        assertThat(runs).hasValue(4); // 첫 실행 1 + 재시도 3
        assertThat(out.getOut()).contains("CannotAcquireLockException").contains("교착");
    }

    @Test
    void 재시도_대상이_아닌_오류는_바로_실패로_본다(CapturedOutput out) throws Exception {
        AtomicInteger runs = new AtomicInteger();
        tasks().runWithRetry("notice", "ref-4", () -> {
            runs.incrementAndGet();
            throw new DataIntegrityViolationException("잘못된 데이터");
        });

        awaitLog(out, "커밋 뒤 작업 실패: notice ref-4 (시도 1)");
        Thread.sleep(150);
        assertThat(runs).hasValue(1);
        assertThat(out.getOut()).doesNotContain("다시 시도");
    }

    @Test
    void 재시도를_기다리는_동안_작업_스레드를_쥐지_않는다() throws Exception {
        // 스레드 1개. 실패한 작업이 300ms 뒤 재시도를 기다리는 동안 다른 작업이 바로 돈다
        AfterCommitTasks tasks = tasks(1, List.of(300L));
        CountDownLatch failed = new CountDownLatch(1);
        CountDownLatch retried = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        tasks.runWithRetry("slow-retry", "ref-5", () -> {
            if (runs.incrementAndGet() == 1) {
                failed.countDown();
                throw new CannotAcquireLockException("잠금");
            }
            retried.countDown();
        });
        assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();

        long t0 = System.nanoTime();
        CountDownLatch other = new CountDownLatch(1);
        tasks.run("other", "ref-6", other::countDown);

        assertThat(other.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)).isLessThan(250); // 재시도 대기(300ms)에 막히지 않았다
        assertThat(retried.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void 재시도_작업에는_시도마다_같은_중복_방지_키가_있고_재시도_없는_작업에는_없다() throws Exception {
        List<String> keys = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(2);
        AfterCommitTasks tasks = tasks();
        tasks.runWithRetry("notice", "ref-7", () -> {
            keys.add(AfterCommitDedupe.currentKey().orElse("none"));
            if (keys.size() == 1) throw new CannotAcquireLockException("잠금");
            done.countDown();
        });
        tasks.run("plain", "ref-8", () -> {
            keys.add("plain:" + AfterCommitDedupe.currentKey().orElse("none"));
            done.countDown();
        });

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(keys).contains("plain:none").hasSize(3);
        List<String> retryKeys = keys.stream().filter(k -> !k.startsWith("plain:")).toList();
        assertThat(retryKeys).hasSize(2).doesNotContain("none");
        assertThat(retryKeys.get(0)).isEqualTo(retryKeys.get(1)); // 두 시도가 같은 키
    }

    @Test
    void 같은_내용의_이벤트가_따로_두_번_생기면_키가_다르다() throws Exception {
        List<String> keys = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(2);
        AfterCommitTasks tasks = tasks();
        for (int i = 0; i < 2; i++) { // 예: 같은 가게가 다시 신청했다가 또 거절됨(이벤트 문자열이 같다)
            tasks.runWithRetry("store-join-notice", "StoreJoinDecidedEvent[storeId=1, joinStatus=rejected]", () -> {
                keys.add(AfterCommitDedupe.currentKey().orElseThrow());
                done.countDown();
            });
        }
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(keys.get(0)).isNotEqualTo(keys.get(1));
    }

    @Test
    void 같은_스레드에서_겹쳐_돌아도_바깥_작업의_키를_지우거나_물려주지_않는다() {
        // 동기 실행기: 안쪽 작업이 바깥 작업 본문 안에서 바로 돈다
        AfterCommitTasks tasks = new AfterCommitTasks(new org.springframework.core.task.SyncTaskExecutor(), tx,
                new ThreadPoolTaskScheduler(), List.of(10L), 0);
        List<String> seen = new CopyOnWriteArrayList<>();
        tasks.runWithRetry("outer", "ref", () -> {
            String outer = AfterCommitDedupe.currentKey().orElseThrow();
            tasks.run("inner-plain", "ref", () -> seen.add("inner:" + AfterCommitDedupe.currentKey().orElse("none")));
            seen.add(AfterCommitDedupe.currentKey().orElse("none").equals(outer) ? "outer-kept" : "outer-lost");
        });

        assertThat(seen).containsExactly("inner:none", "outer-kept");
        assertThat(AfterCommitDedupe.currentKey()).isEmpty(); // 부른 스레드에 남지 않는다
    }

    @Test
    void 일시적인_오류만_재시도_대상이다() {
        assertThat(AfterCommitTasks.isTransient(new CannotAcquireLockException("x"))).isTrue();
        assertThat(AfterCommitTasks.isTransient(new org.springframework.dao.QueryTimeoutException("x"))).isTrue();
        assertThat(AfterCommitTasks.isTransient(new org.springframework.transaction.CannotCreateTransactionException("연결 획득 실패"))).isTrue();
        assertThat(AfterCommitTasks.isTransient(new DataIntegrityViolationException("x"))).isFalse();
        assertThat(AfterCommitTasks.isTransient(new org.springframework.jdbc.BadSqlGrammarException("x", "SELECT", new java.sql.SQLException()))).isFalse();
        assertThat(AfterCommitTasks.isTransient(new IllegalStateException("x"))).isFalse();
    }

    private static void awaitLog(CapturedOutput out, String text) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (!out.getOut().contains(text)) {
            if (System.currentTimeMillis() > deadline) throw new AssertionError("로그 없음: " + text);
            Thread.sleep(20);
        }
    }
}

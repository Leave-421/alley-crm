package com.alleycrm.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** D29(개발 저장소 #461): 커밋 뒤 작업이 실패 · 거절돼도 부른 쪽에 예외가 가지 않고 ERROR 로그에 작업 이름 · 관련 ID가 남는다 */
@ExtendWith(OutputCaptureExtension.class)
class AfterCommitTasksTest {

    /** 트랜잭션 경계만 흉내 낸다(DB 없음) */
    static final PlatformTransactionManager TX = new PlatformTransactionManager() {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    };

    ThreadPoolTaskExecutor executor;

    @AfterEach
    void stop() {
        if (executor != null) executor.shutdown();
    }

    private AfterCommitTasks tasks(int queue) {
        executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(queue);
        executor.initialize();
        return new AfterCommitTasks(executor, TX);
    }

    @Test
    void 큐가_가득_차면_거절을_ERROR로_남기고_부른_쪽은_그대로_진행한다(CapturedOutput out) throws Exception {
        AfterCommitTasks tasks = tasks(2);
        CountDownLatch release = new CountDownLatch(1);
        tasks.run("blocker", "ref-0", () -> await(release)); // 스레드 1개를 붙잡는다
        tasks.run("queued", "ref-1", () -> { });
        tasks.run("queued", "ref-2", () -> { }); // 큐 2칸이 찬다

        assertThatCode(() -> tasks.run("overflow", "ref-3", () -> { })).doesNotThrowAnyException();
        release.countDown();

        assertThat(out.getOut()).contains("커밋 뒤 작업 거절").contains("overflow ref-3");
    }

    @Test
    void 실행기가_종료된_뒤에_넘긴_작업도_ERROR로_남긴다(CapturedOutput out) {
        AfterCommitTasks tasks = tasks(10);
        executor.shutdown();

        assertThatCode(() -> tasks.run("after-shutdown", "ref-9", () -> { })).doesNotThrowAnyException();

        assertThat(out.getOut()).contains("커밋 뒤 작업 거절").contains("after-shutdown ref-9");
    }

    @Test
    void 작업이_실패하면_ERROR에_작업_이름과_관련_ID를_남긴다(CapturedOutput out) throws Exception {
        AfterCommitTasks tasks = tasks(10);
        CountDownLatch done = new CountDownLatch(1);
        tasks.run("boom", "ref-7", () -> {
            throw new IllegalStateException("실패 재현");
        });
        tasks.run("after", "ref-8", done::countDown); // 실행 스레드가 살아 다음 작업을 돈다

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(out.getOut()).contains("커밋 뒤 작업 실패").contains("boom ref-7").contains("실패 재현");
    }

    @Test
    void 정상_종료하면_큐에_남은_작업을_대기_시간_안에_모두_마친다() {
        // 운영 설정 그대로(스레드 1, 종료 시 최대 10초 대기)
        executor = (ThreadPoolTaskExecutor) new AfterCommitAsyncConfig().afterCommitExecutor(true, 1, 10);
        AfterCommitTasks tasks = new AfterCommitTasks(executor, TX);
        java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
        for (int i = 0; i < 5; i++) {
            tasks.run("slow", "ref-" + i, () -> {
                sleep(200);
                done.incrementAndGet();
            });
        }

        long t0 = System.currentTimeMillis();
        executor.shutdown(); // 서버 종료 때 스프링이 부르는 것과 같다

        assertThat(done.get()).isEqualTo(5); // 1초어치 작업이 남아 있었지만 버리지 않고 마쳤다
        assertThat(System.currentTimeMillis() - t0).isLessThan(10_000);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

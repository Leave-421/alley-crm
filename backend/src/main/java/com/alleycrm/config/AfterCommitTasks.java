package com.alleycrm.config;

import java.sql.SQLTransientException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 커밋 뒤 후속 작업(알림 저장 · 다음 가게 추천 등)을 {@link AfterCommitAsyncConfig#EXECUTOR}에 넘기는 공용 도우미(D29, 개발 저장소 #461).
 * 커밋 뒤 리스너는 이 도우미에 작업을 넘기기만 하고 바로 돌아간다(요청 스레드의 DB 연결을 붙잡지 않는다).
 *
 * <ul>
 *   <li>작업은 실행 스레드에서 새 트랜잭션(REQUIRES_NEW)으로 돈다. 격리 수준을 줄 수 있다(예: 알림 전용 READ COMMITTED)</li>
 *   <li>실패하면 그 작업만 롤백하고 ERROR 로그에 작업 이름 · 관련 ID(이벤트) · 시도 횟수 · 예외를 남긴다. 원래 요청(이미 커밋)에는 영향이 없다</li>
 *   <li>{@link #runWithRetry}로 넘긴 작업은 일시적인 오류(잠금 대기 시간 초과 · 교착 · 쿼리 시간 초과 · 연결 획득 실패)일 때만
 *       최대 3회 다시 시도한다(기본 1초 → 2초 → 4초, ±20% 지터, 기획 12-03 결정 · #467). 기다리는 동안은 대기 전용 스케줄러가 시각만 들고 있어
 *       DB 연결 · 작업 스레드를 쥐지 않는다. 시도마다 새 트랜잭션이고 격리 수준은 그대로다. 다시 해도 같은 오류(SQL 오류 · 잘못된 데이터)는 바로 실패로 본다.
 *       이 작업 안에서 저장하는 알림은 {@link AfterCommitDedupe} 키로 중복 저장을 막는다(알림 저장 작업에만 쓴다)</li>
 *   <li>거절되면(큐 포화 · 서버 종료 중) 버리되 조용히 버리지 않고 ERROR 로그에 작업 이름 · 관련 ID를 남긴다.
 *       요청 스레드에서 대신 돌리지 않는다(연결을 붙잡아 연결 풀 고갈이 다시 생기므로)</li>
 *   <li>서버를 정상 종료하면 큐에 남은 작업이 끝나기를 최대 10초 기다린다. 10초를 넘기면 기다림만 멈추고 작업을 강제로 끊지는 않지만,
 *       이후 프로세스가 끝나면 남은 작업은 완료를 보장할 수 없고 유실될 수 있다. 재시도를 기다리던 작업도 마찬가지다.
 *       서버가 강제 종료되면 메모리의 작업은 복구하지 않는다</li>
 * </ul>
 * 관련 ID에는 이벤트 객체를 그대로 넘긴다. 이벤트는 ID · 상태 · 시각만 담고 이름 · 전화번호는 담지 않는다.
 */
@Component
public class AfterCommitTasks implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(AfterCommitTasks.class);

    private final TaskExecutor executor;
    private final PlatformTransactionManager txManager;
    private final TaskScheduler retryScheduler;
    private final List<Long> retryDelaysMs;
    private final double jitter;

    @Autowired
    public AfterCommitTasks(@Qualifier(AfterCommitAsyncConfig.EXECUTOR) TaskExecutor executor, PlatformTransactionManager txManager,
            @Value("${app.after-commit.retry-delays-ms:1000,2000,4000}") List<Long> retryDelaysMs,
            @Value("${app.after-commit.retry-jitter:0.2}") double jitter) {
        this(executor, txManager, newRetryScheduler(), retryDelaysMs, jitter);
    }

    AfterCommitTasks(TaskExecutor executor, PlatformTransactionManager txManager, TaskScheduler retryScheduler,
            List<Long> retryDelaysMs, double jitter) {
        this.executor = executor;
        this.txManager = txManager;
        this.retryScheduler = retryScheduler;
        this.retryDelaysMs = List.copyOf(retryDelaysMs);
        this.jitter = jitter;
    }

    /** 재시도 없이(단위 테스트용) */
    public AfterCommitTasks(TaskExecutor executor, PlatformTransactionManager txManager) {
        this(executor, txManager, null, List.of(), 0);
    }

    /**
     * 재시도 대기 전용 스케줄러. 기다리는 동안 시각만 들고 있다가 때가 되면 작업을 실행기에 다시 넘긴다(DB 작업 없음, 스레드 1개).
     * 빈으로 등록하지 않는다: TaskScheduler 빈이 있으면 스프링 부트 기본 스케줄러가 물러나 @Scheduled 작업이 이 스레드로 옮겨 온다
     */
    private static TaskScheduler newRetryScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("after-commit-retry-");
        scheduler.initialize();
        return scheduler;
    }

    /** 서버 종료: 기다리던 재시도는 버린다(메모리 작업은 복구하지 않는다, 12-03 결정) */
    @Override
    public void destroy() {
        if (retryScheduler instanceof ThreadPoolTaskScheduler s) s.shutdown();
    }

    /** 기본 격리 수준의 새 트랜잭션으로, 재시도 없이 */
    public void run(String task, Object ref, Runnable body) {
        run(task, ref, TransactionDefinition.ISOLATION_DEFAULT, body);
    }

    /** isolation: {@link TransactionDefinition}의 ISOLATION_* 값. 재시도 없이 */
    public void run(String task, Object ref, int isolation, Runnable body) {
        submit(new Job(task, ref, isolation, body, false, null), 1);
    }

    /** 일시적인 오류면 다시 시도한다. 다시 돌려도 결과가 한 번만 남는 작업(중복 방지가 있는 알림 저장)에만 쓴다 */
    public void runWithRetry(String task, Object ref, Runnable body) {
        runWithRetry(task, ref, TransactionDefinition.ISOLATION_DEFAULT, body);
    }

    public void runWithRetry(String task, Object ref, int isolation, Runnable body) {
        boolean retry = retryScheduler != null;
        // 이벤트 내용으로 키를 만들지 않는다: 같은 가게가 다시 거절되는 것처럼 같은 내용의 이벤트가 따로 또 생길 수 있다
        submit(new Job(task, ref, isolation, body, retry, retry ? AfterCommitDedupe.newKey(task) : null), 1);
    }

    /** dedupeKey: 재시도 작업이면 넘길 때 한 번 만든 키(시도끼리 같고, 따로 발생한 이벤트끼리는 다르다). 아니면 null */
    private record Job(String task, Object ref, int isolation, Runnable body, boolean retry, String dedupeKey) {
    }

    private void submit(Job job, int attempt) {
        try {
            executor.execute(() -> attempt(job, attempt));
        } catch (TaskRejectedException ex) {
            log.error("커밋 뒤 작업 거절(큐 포화 · 서버 종료 중), 이 작업은 남지 않는다: {} {} (시도 {})", job.task(), job.ref(), attempt);
        }
    }

    private void attempt(Job job, int attempt) {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(job.isolation());
        // 같은 스레드에서 작업이 겹쳐 돌 수 있다(동기 실행기 · 본문 안에서 이어지는 작업). 앞 키를 보관했다가 되돌린다
        String previous = AfterCommitDedupe.currentKey().orElse(null);
        AfterCommitDedupe.set(job.dedupeKey()); // 재시도 없는 작업은 null: 바깥 작업의 키를 물려받지 않는다
        try {
            tx.executeWithoutResult(status -> job.body().run());
        } catch (RuntimeException ex) {
            if (job.retry() && attempt <= retryDelaysMs.size() && isTransient(ex)) {
                long delay = withJitter(retryDelaysMs.get(attempt - 1));
                log.warn("커밋 뒤 작업 일시 실패, {}ms 뒤 다시 시도: {} {} (시도 {}) {}", delay, job.task(), job.ref(), attempt, ex.toString());
                scheduleRetry(job, attempt + 1, delay);
            } else {
                log.error("커밋 뒤 작업 실패: {} {} (시도 {})", job.task(), job.ref(), attempt, ex);
            }
        } finally {
            AfterCommitDedupe.set(previous);
        }
    }

    private void scheduleRetry(Job job, int nextAttempt, long delayMs) {
        try {
            // 기다리는 동안은 스케줄러가 시각만 든다. 때가 되면 실행기에 다시 넘긴다(연결 · 작업 스레드를 쥐지 않는다).
            // 대기는 실제 경과 시간이라 바꿔 끼우는 시연 시계(AppClock)가 아니라 스케줄러의 시계를 쓴다
            retryScheduler.schedule(() -> submit(job, nextAttempt), retryScheduler.getClock().instant().plus(Duration.ofMillis(delayMs)));
        } catch (TaskRejectedException ex) {
            log.error("커밋 뒤 작업 재시도 예약 거절(서버 종료 중), 이 작업은 남지 않는다: {} {} (시도 {})", job.task(), job.ref(), nextAttempt);
        }
    }

    private long withJitter(long base) {
        if (jitter <= 0) return base;
        return Math.max(0, Math.round(base * (1 + ThreadLocalRandom.current().nextDouble(-jitter, jitter))));
    }

    /** 다시 하면 나아질 수 있는 오류만: 잠금 대기 시간 초과 · 교착 · 쿼리 시간 초과 · 연결 획득 실패 */
    static boolean isTransient(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof TransientDataAccessException || t instanceof CannotCreateTransactionException
                    || t instanceof CannotGetJdbcConnectionException || t instanceof SQLTransientException) {
                return true;
            }
            if (t.getCause() == t) break;
        }
        return false;
    }
}

package com.alleycrm.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 커밋 뒤 후속 작업(알림 저장 · 다음 가게 추천 · 방문 금액 · 지연 안내)을 돌리는 실행기(D29, 개발 저장소 #461). 작업은 {@link AfterCommitTasks}로 넘긴다.
 *
 * <p>커밋 뒤 리스너({@code @TransactionalEventListener})는 원래 요청의 DB 연결을 아직 반납하지 않은 상태에서 불린다.
 * 그 안에서 새 트랜잭션(REQUIRES_NEW)을 열면 요청 하나가 연결을 2 ~ 3개 잡아, 동시 요청이 연결 풀(기본 10)을 넘으면
 * 서로 연결을 기다리다 30초 제한에 걸려 500이 났다(동시 20 · 300건 측정에서 재현). 후속 작업을 {@link AfterCommitTasks}로 이 실행기에 넘기면
 * 요청 스레드는 연결을 바로 돌려준다.
 *
 * <p>{@code app.after-commit.async=false}면 부른 스레드에서 바로 돈다(테스트가 응답 직후 알림을 확인할 수 있게).
 */
@Configuration
public class AfterCommitAsyncConfig {

    public static final String EXECUTOR = "afterCommitExecutor";

    @Bean(EXECUTOR)
    TaskExecutor afterCommitExecutor(@Value("${app.after-commit.async:true}") boolean async,
            @Value("${app.after-commit.threads:2}") int threads, @Value("${app.after-commit.queue:10000}") int queue) {
        if (!async) {
            return new SyncTaskExecutor();
        }
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setQueueCapacity(queue);
        executor.setThreadNamePrefix("after-commit-");
        // 큐가 가득 차면 거절한다(기본 AbortPolicy). 거절은 AfterCommitTasks가 ERROR 로그로 남긴다.
        // 부른 스레드에서 대신 돌리면(CallerRuns) 요청의 DB 연결을 붙잡아 연결 풀 고갈이 다시 생긴다
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }
}

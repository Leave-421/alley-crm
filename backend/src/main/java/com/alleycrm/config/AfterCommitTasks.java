package com.alleycrm.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 커밋 뒤 후속 작업(알림 저장 · 다음 가게 추천 등)을 {@link AfterCommitAsyncConfig#EXECUTOR}에 넘기는 공용 도우미(D29, 개발 저장소 #461).
 * 커밋 뒤 리스너는 이 도우미에 작업을 넘기기만 하고 바로 돌아간다(요청 스레드의 DB 연결을 붙잡지 않는다).
 *
 * <ul>
 *   <li>작업은 실행 스레드에서 새 트랜잭션(REQUIRES_NEW)으로 돈다. 격리 수준을 줄 수 있다(예: 알림 전용 READ COMMITTED)</li>
 *   <li>실패하면 ERROR 로그에 작업 이름 · 관련 ID(이벤트) · 예외를 남긴다. 원래 요청(이미 커밋)에는 영향이 없고 자동 재시도는 없다(v1 합의)</li>
 *   <li>거절되면(큐 포화 · 서버 종료 중) 버리되 조용히 버리지 않고 ERROR 로그에 작업 이름 · 관련 ID를 남긴다.
 *       요청 스레드에서 대신 돌리지 않는다(연결을 붙잡아 연결 풀 고갈이 다시 생기므로)</li>
 *   <li>서버를 정상 종료하면 큐에 남은 작업이 끝나기를 최대 10초 기다린다. 10초를 넘기면 기다림만 멈추고 작업을 강제로 끊지는 않지만,
 *       이후 프로세스가 끝나면 남은 작업은 완료를 보장할 수 없고 유실될 수 있다.
 *       서버가 강제 종료되면 메모리의 작업은 복구하지 않는다</li>
 * </ul>
 * 관련 ID에는 이벤트 객체를 그대로 넘긴다. 이벤트는 ID · 상태 · 시각만 담고 이름 · 전화번호는 담지 않는다.
 */
@Component
public class AfterCommitTasks {

    private static final Logger log = LoggerFactory.getLogger(AfterCommitTasks.class);

    private final TaskExecutor executor;
    private final PlatformTransactionManager txManager;

    public AfterCommitTasks(@Qualifier(AfterCommitAsyncConfig.EXECUTOR) TaskExecutor executor, PlatformTransactionManager txManager) {
        this.executor = executor;
        this.txManager = txManager;
    }

    /** 기본 격리 수준의 새 트랜잭션으로 */
    public void run(String task, Object ref, Runnable body) {
        run(task, ref, TransactionDefinition.ISOLATION_DEFAULT, body);
    }

    /** isolation: {@link TransactionDefinition}의 ISOLATION_* 값 */
    public void run(String task, Object ref, int isolation, Runnable body) {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(isolation);
        Runnable job = () -> {
            try {
                tx.executeWithoutResult(status -> body.run());
            } catch (RuntimeException ex) {
                log.error("커밋 뒤 작업 실패: {} {}", task, ref, ex);
            }
        };
        try {
            executor.execute(job);
        } catch (TaskRejectedException ex) {
            log.error("커밋 뒤 작업 거절(큐 포화 · 서버 종료 중), 이 작업은 남지 않는다: {} {}", task, ref);
        }
    }
}

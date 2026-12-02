package com.alleycrm.reservation;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * D28 옛 대기 데이터 전환. 시작할 때 한 번 돌고, 남은 행이 없으면 아무것도 하지 않는다(여러 번 돌아도 같다).
 * <ol>
 *   <li>변경 대기(pending_*)가 남은 예약: 바꿀 값을 버리고 원래 예약으로 확정 유지</li>
 *   <li>신청(requested) 예약: 신청 시각이 이른 순으로, 가게 잠금 아래 같은 시각 확정 예약 수가 정원보다 적으면 확정,
 *       아니면 가게 측 취소(store_rejected, 100% 환불 · 쿠폰 적용 취소 · 예산 반환은 보통 경로의 리스너가 한다)</li>
 * </ol>
 * 한 건 = 한 트랜잭션({@link ReservationStateService}). 실패한 건은 로그만 남기고 다음 시작 때 다시 본다.
 */
@Component
class LegacyReservationTransition implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LegacyReservationTransition.class);

    private final JdbcTemplate jdbc;
    private final ReservationStateService states;

    LegacyReservationTransition(JdbcTemplate jdbc, ReservationStateService states) {
        this.jdbc = jdbc;
        this.states = states;
    }

    @Override
    public void run(ApplicationArguments args) {
        run();
    }

    /** 전환 결과 건수 */
    record Result(int discardedChanges, int confirmed, int canceled) {
    }

    Result run() {
        List<Long> pending = jdbc.queryForList("""
                SELECT id FROM reservation WHERE pending_start_at IS NOT NULL OR pending_party_size IS NOT NULL ORDER BY id
                """, Long.class);
        List<Long> requested = jdbc.queryForList("""
                SELECT id FROM reservation WHERE status = ? ORDER BY requested_at, id
                """, Long.class, ReservationStatus.REQUESTED);
        if (pending.isEmpty() && requested.isEmpty()) {
            return new Result(0, 0, 0);
        }
        int discarded = 0;
        for (Long id : pending) {
            try {
                if (states.discardLegacyPendingChange(id)) {
                    discarded++;
                }
            } catch (RuntimeException ex) {
                log.error("D28 전환: 변경 대기 버리기 실패 reservation {}", id, ex);
            }
        }
        int confirmed = 0;
        int canceled = 0;
        for (Long id : requested) {
            try {
                Boolean ok = states.transitionLegacyRequested(id);
                if (Boolean.TRUE.equals(ok)) {
                    confirmed++;
                } else if (Boolean.FALSE.equals(ok)) {
                    canceled++;
                }
            } catch (RuntimeException ex) {
                log.error("D28 전환: 신청 예약 전환 실패 reservation {}", id, ex);
            }
        }
        log.info("D28 전환: 변경 대기 버림 {}건, 신청 → 확정 {}건, 신청 → 가게 측 취소 {}건", discarded, confirmed, canceled);
        return new Result(discarded, confirmed, canceled);
    }
}

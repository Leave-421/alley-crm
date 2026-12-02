package com.alleycrm.settlement;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import java.time.Instant;
import java.time.YearMonth;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 월 정산 확정 시점 · 확정 월 잠금(D25, 2026-11-29 결정 5).
 * <ul>
 *   <li>확정 가능 시각 = 다음 달 8일 00:00(Asia/Seoul). 다음 달 1 ~ 7일은 신고 유예기간</li>
 *   <li>확정된 달에는 금액 정정 · 늦은 방문 처리를 받지 않는다(사장님 · 상인회 모두)</li>
 *   <li>확정과 정정 · 늦은 방문 처리가 동시에 와도 엇갈리지 않게 권역 행을 잠가 차례로 처리한다</li>
 * </ul>
 */
@Component
public class SettlementLock {

    /** 다음 달 이 날짜 00:00부터 확정할 수 있다 */
    static final int CONFIRMABLE_DAY = 8;

    private final JdbcTemplate jdbc;

    SettlementLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public static Instant confirmableAt(String month) {
        return YearMonth.parse(month).plusMonths(1).atDay(CONFIRMABLE_DAY).atStartOfDay(ServiceTime.ZONE).toInstant();
    }

    public boolean isConfirmed(long regionId, String month) {
        // 잠금 읽기: 일반 SELECT는 트랜잭션 앞쪽 조회 시점의 값을 보여 줘서, 권역 잠금을 기다리는 사이 커밋된 확정을 놓친다.
        // (배포 DB TiDB는 FOR SHARE를 지원하지 않아 FOR UPDATE를 쓴다)
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM settlement WHERE region_id = ? AND month = ? AND status = 'confirmed' FOR UPDATE",
                Integer.class, regionId, month);
        return n != null && n > 0;
    }

    /** 트랜잭션 안에서 권역 행을 잠근다. 확정 · 정정 · 늦은 방문 처리가 같은 권역에서 차례로 실행된다 */
    public void lockRegion(long regionId) {
        jdbc.queryForList("SELECT id FROM region WHERE id = ? FOR UPDATE", Long.class, regionId);
    }

    /** 권역을 잠그고, 주어진 달 중 하나라도 확정됐으면 409 */
    public void requireOpen(long regionId, String... months) {
        lockRegion(regionId);
        for (String m : months) {
            if (isConfirmed(regionId, m)) {
                throw new ApiException(ErrorCode.CONFLICT, "그 달 정산이 확정돼 바꿀 수 없습니다.");
            }
        }
    }
}

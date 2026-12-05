package com.alleycrm.reservation;

import static com.alleycrm.common.time.ServiceTime.utc;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 어느 시각에 가게가 실제로 휴업(paused) · 운영 중단(closed)이었는지(D30, 11-30 (2)). 자동 취소가 가게 측 취소 · 전액 환불과
 * 취소 상세(휴업이면 closure)를 가를 때 쓴다.
 * <p>
 * 비영업 구간 이력({@code store_closure_period}, C26)이 있는 가게는 구간으로 판정한다: 그 시각이 {@code [start_at, end_at)} 안인 구간,
 * 겹치면 운영 중단 우선. 휴업 일정(PUT /owner/store/closure)으로 시작된 휴업은 원본 영업 상태가 open이어도 구간으로 잡히고, 재개 뒤의
 * 시각은 영업으로 본다. 구간 이력이 하나도 없는 기존 가게만 예전 판정(지금도 닫혀 있고 바뀐 시각 전에 닫혔으면 그렇다고 봄)을 쓴다
 * (12-04 C · D · E 합의). 지나간 시각만 묻고 이력은 고치지 않으므로 가게 행을 잠그지 않는다.
 */
@Component
public class StoreClosureHistory {

    static final String PAUSED = "paused";
    static final String CLOSED = "closed";

    private final JdbcTemplate jdbc;

    StoreClosureHistory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean wasClosedAt(long storeId, Instant at) {
        return closedStatusAt(storeId, at).isPresent();
    }

    /** 그 시각에 닫혀 있었으면 그 상태({@code paused} 휴업 · {@code closed} 운영 중단), 아니면 비어 있다 */
    Optional<String> closedStatusAt(long storeId, Instant at) {
        Integer periods = jdbc.queryForObject("SELECT COUNT(*) FROM store_closure_period WHERE store_id = ?", Integer.class, storeId);
        if (periods != null && periods > 0) {
            return jdbc.queryForList("""
                    SELECT type FROM store_closure_period
                    WHERE store_id = ? AND start_at <= ? AND (end_at IS NULL OR end_at > ?)
                    ORDER BY CASE type WHEN 'closed' THEN 0 ELSE 1 END
                    """, String.class, storeId, utc(at), utc(at)).stream().findFirst();
        }
        List<String> rows = jdbc.queryForList("""
                SELECT business_status FROM store
                WHERE id = ? AND business_status IN (?, ?)
                  AND (business_status_changed_at IS NULL OR business_status_changed_at <= ?)
                """, String.class, storeId, PAUSED, CLOSED, utc(at));
        return rows.stream().findFirst();
    }
}

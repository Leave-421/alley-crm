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
 * 지금은 영업 상태의 지금 값과 바뀐 시각만 남으므로, 지금도 닫혀 있고 그 시각 전에 닫혔으면 그렇다고 본다(자동 취소 전에
 * 다시 열었으면 알 수 없다). 실제 비영업 구간 이력(C26 계약)이 생기면 이력이 있는 가게는 구간으로 판정하고, 이력이 없는
 * 기존 행만 이 판정을 쓴다(12-04 C · D · E 합의). 지나간 시각만 묻고 이력은 고치지 않으므로 가게 행을 잠그지 않는다.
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
        List<String> rows = jdbc.queryForList("""
                SELECT business_status FROM store
                WHERE id = ? AND business_status IN (?, ?)
                  AND (business_status_changed_at IS NULL OR business_status_changed_at <= ?)
                """, String.class, storeId, PAUSED, CLOSED, utc(at));
        return rows.stream().findFirst();
    }
}

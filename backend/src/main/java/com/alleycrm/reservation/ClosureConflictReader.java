package com.alleycrm.reservation;

import static com.alleycrm.common.time.ServiceTime.instant;
import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.common.time.ServiceTime;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 휴업과 겹치는 확정 예약(D30, 12-04 보완안). 휴업을 저장 · 수정할 때 사장님에게 안내할 목록이다. 일괄 취소하지 않고 기존 직접
 * 취소를 쓰게 한다. 휴업은 직접 재개 전까지 이어지므로 끝이 없으면 시작일부터 뒤의 확정 예약을 모두 돌려준다.
 * 응답 필드 · API는 C26 · B32 계약에서 정한다.
 */
@Component
public class ClosureConflictReader {

    private final JdbcTemplate jdbc;

    ClosureConflictReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param from 휴업 시작일(Asia/Seoul, 그날 00:00부터 포함)
     * @param until 이 날짜 00:00 전까지(Asia/Seoul). null이면 끝 없음
     */
    public List<Conflict> confirmedBetween(long storeId, LocalDate from, LocalDate until) {
        Instant start = from.atStartOfDay(ServiceTime.ZONE).toInstant();
        if (until == null) {
            return jdbc.query("""
                    SELECT id, reservation_no, start_at, party_size FROM reservation
                    WHERE store_id = ? AND status = ? AND start_at >= ? ORDER BY start_at, id
                    """, (rs, n) -> row(rs), storeId, ReservationStatus.CONFIRMED, utc(start));
        }
        Instant end = until.atStartOfDay(ServiceTime.ZONE).toInstant();
        return jdbc.query("""
                SELECT id, reservation_no, start_at, party_size FROM reservation
                WHERE store_id = ? AND status = ? AND start_at >= ? AND start_at < ? ORDER BY start_at, id
                """, (rs, n) -> row(rs), storeId, ReservationStatus.CONFIRMED, utc(start), utc(end));
    }

    private static Conflict row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Conflict(rs.getLong("id"), rs.getString("reservation_no"),
                instant(rs.getTimestamp("start_at").toLocalDateTime()), rs.getInt("party_size"));
    }

    public record Conflict(long reservationId, String reservationNo, Instant startAt, int partySize) {
    }
}

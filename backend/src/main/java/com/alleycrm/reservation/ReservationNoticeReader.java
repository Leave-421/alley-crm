package com.alleycrm.reservation;

import com.alleycrm.common.time.ServiceTime;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 손님 알림(C14)이 예약을 읽는 곳. 읽기만 한다. */
@Service
@Transactional(readOnly = true)
public class ReservationNoticeReader {

    private final JdbcTemplate jdbc;

    ReservationNoticeReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 이 예약을 기준 가게 예약으로 둔 다음 코스 예약 중 살아 있는(신청 · 확정) 것(FR-NTF-03 #2) */
    public List<String> liveNextCourseIds(long rootReservationId) {
        return jdbc.queryForList("""
                SELECT id FROM reservation WHERE course_root_id = ? AND status IN (?, ?) ORDER BY start_at, id
                """, Long.class, rootReservationId, ReservationStatus.REQUESTED, ReservationStatus.CONFIRMED)
                .stream().map(String::valueOf).toList();
    }

    /**
     * 가게 측 취소 사유(D28). 없으면 null. 휴업 취소 · 휴업 중 자동 취소 · 옛 신청 전환은 사유 칸이 NULL이라 목록에 null 한 개가 온다.
     * {@code stream().findFirst()}는 null 원소에서 NPE를 내므로(그래서 그 손님 취소 알림이 빠졌다) 목록에서 바로 꺼낸다.
     */
    public String cancelNote(long reservationId) {
        List<String> notes = jdbc.queryForList("SELECT cancel_note FROM reservation WHERE id = ?", String.class, reservationId);
        return notes.isEmpty() ? null : notes.get(0);
    }

    /**
     * 가게 측 취소 알림에 붙이는 취소 상세 · 가게(#586). {@code cancelDetail}은 휴업 취소면 "closure", 그 밖은 null.
     * 예약이 없으면 세 값 모두 null.
     */
    public CancelNotice cancelNotice(long reservationId) {
        List<CancelNotice> rows = jdbc.query("""
                SELECT r.cancel_detail, s.id, s.name FROM reservation r JOIN store s ON s.id = r.store_id WHERE r.id = ?
                """, (rs, i) -> new CancelNotice(rs.getString(1), String.valueOf(rs.getLong(2)), rs.getString(3)), reservationId);
        return rows.isEmpty() ? new CancelNotice(null, null, null) : rows.get(0);
    }

    public record CancelNotice(String cancelDetail, String storeId, String storeName) {
    }

    /** 방문 일시가 (from, to]인 확정 예약(리마인드 대상, FR-NTF-03 #3) */
    public List<Upcoming> confirmedStartingIn(Instant from, Instant to) {
        return jdbc.query("""
                SELECT id, customer_id FROM reservation WHERE status = ? AND start_at > ? AND start_at <= ? ORDER BY start_at, id
                """, (rs, i) -> new Upcoming(rs.getLong("id"), rs.getLong("customer_id")),
                ReservationStatus.CONFIRMED, ServiceTime.utc(from), ServiceTime.utc(to));
    }

    public record Upcoming(long reservationId, long customerId) {
    }

}

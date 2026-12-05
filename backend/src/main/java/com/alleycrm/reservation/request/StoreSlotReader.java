package com.alleycrm.reservation.request;

import static com.alleycrm.common.time.ServiceTime.instant;
import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.reservation.ReservationStatus;
import com.alleycrm.store.StoreDayRule;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 가게 예약 설정과 슬롯별 찬 자리를 읽는다(예약 신청 단계 30 · 예약 가능 시간 조회가 같이 씀). */
@Component
public class StoreSlotReader {

    private static final String STORE_COLUMNS = """
            SELECT id, region_id, join_status, business_status, reservation_enabled, open_time, close_time,
                   closed_days, slot_minutes, capacity_per_slot, booking_window_days, deposit_per_person,
                   max_party_size, closure_start_date, closure_expected_end_date
            FROM store WHERE id = ?""";

    private final JdbcTemplate jdbc;

    public StoreSlotReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 그 날짜(KST)에 새 예약 · 예약 변경을 받는지(예약 가능 기간 제외). 슬롯 조회 · 신규 예약 · 변경이 모두 이것을 보고,
     * 판단은 가게 응답 {@code reservable}과 같은 {@link StoreDayRule#acceptsOn} 하나다(C26 · D30, 12-04 계약 4장):
     * 승인된 가게 · 예약 받기 켜짐 · 그날 휴업 · 운영 중단이 아님(휴업 양 끝 포함, 무기한 · 재개 지연은 시작일 뒤 모든 날).
     * 예약 가능 기간은 {@link StoreSnapshot#withinBookingWindow}로 따로 본다(같은 날 변경은 기간을 보지 않으므로).
     */
    public boolean acceptsOn(StoreSnapshot store, LocalDate today, LocalDate day) {
        return StoreDayRule.acceptsOn(store.dayFacts(), today, day);
    }

    /** 신청 처리용: 가게 행을 잠근다(같은 가게 신청을 한 줄로 세움) */
    public Optional<StoreSnapshot> lock(long storeId) {
        return first(jdbc.query(STORE_COLUMNS + " FOR UPDATE", (rs, i) -> map(rs), storeId));
    }

    public Optional<StoreSnapshot> read(long storeId) {
        return first(jdbc.query(STORE_COLUMNS, (rs, i) -> map(rs), storeId));
    }

    /**
     * 같은 시작 시각의 확정 예약 수(D28부터 신청 대기가 없다. 옛 신청 행은 시작 때 전환된다). 가게 잠금({@link #lock}) 뒤 같은 트랜잭션에서 부른다.
     * 잠금 읽기(FOR UPDATE)로 센다: 일반 SELECT는 트랜잭션 앞쪽 조회(손님 확인) 시점의 값을 보여 줘서,
     * 가게 잠금을 기다리는 사이 앞사람이 커밋한 예약을 놓치고 정원을 넘겨 받는다(D29 재현).
     */
    public int taken(long storeId, Instant startAt) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM reservation
                WHERE store_id = ? AND start_at = ? AND status = ?
                FOR UPDATE
                """, Integer.class, storeId, utc(startAt), ReservationStatus.CONFIRMED);
        return n == null ? 0 : n;
    }

    /** 같은 손님이 이 가게 · 이 시작 시각에 확정 예약을 이미 갖고 있는지(12-01 결정, 중복 신청 막기) */
    public boolean hasActiveOf(long storeId, long customerId, Instant startAt) {
        return hasActiveOf(storeId, customerId, startAt, 0);
    }

    /**
     * 같은 손님의 같은 시각 확정 예약이 있나. exceptId 예약(예약 변경일 때 자기 자신)은 빼고 센다.
     * 비회원은 같은 전화번호의 비회원을 같은 손님으로 본다(12-01 결정): 같은 번호로 동시에 들어오면 손님 행이 따로
     * 생길 수 있어 손님 ID만으로는 서로를 못 본다. 잠금 읽기로 센다(이유는 {@link #taken}).
     */
    public boolean hasActiveOf(long storeId, long customerId, Instant startAt, long exceptId) {
        // 비회원이면 전화번호로도 찾는다. (하위 쿼리는 바깥 FOR UPDATE가 있어도 잠금 읽기가 아니라서 JOIN으로 쓴다)
        String guestPhone = jdbc.queryForList("SELECT phone FROM customer WHERE id = ? AND type = 'guest'", String.class, customerId)
                .stream().findFirst().orElse(null);
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM reservation r JOIN customer c ON c.id = r.customer_id
                WHERE r.store_id = ? AND r.start_at = ? AND r.status = ? AND r.id <> ?
                  AND (r.customer_id = ? OR (c.type = 'guest' AND c.phone = ? AND c.purged_at IS NULL))
                FOR UPDATE
                """, Integer.class, storeId, utc(startAt), ReservationStatus.CONFIRMED,
                exceptId, customerId, guestPhone);
        return n != null && n > 0;
    }

    /** [from, to) 구간의 시작 시각별 확정 예약 수 */
    public Map<Instant, Integer> takenBetween(long storeId, Instant from, Instant to) {
        Map<Instant, Integer> counts = new HashMap<>();
        jdbc.query("""
                SELECT start_at, COUNT(*) AS n FROM reservation
                WHERE store_id = ? AND start_at >= ? AND start_at < ? AND status = ?
                GROUP BY start_at
                """, rs -> {
            counts.put(instant(rs.getObject("start_at", LocalDateTime.class)), rs.getInt("n"));
        }, storeId, utc(from), utc(to), ReservationStatus.CONFIRMED);
        return counts;
    }

    private static StoreSnapshot map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new StoreSnapshot(
                rs.getLong("id"),
                rs.getLong("region_id"),
                rs.getString("join_status"),
                rs.getString("business_status"),
                rs.getBoolean("reservation_enabled"),
                rs.getObject("open_time", LocalTime.class),
                rs.getObject("close_time", LocalTime.class),
                rs.getString("closed_days"),
                rs.getInt("slot_minutes"),
                rs.getInt("capacity_per_slot"),
                rs.getInt("booking_window_days"),
                rs.getInt("deposit_per_person"),
                (Integer) rs.getObject("max_party_size"),
                rs.getObject("closure_start_date", LocalDate.class),
                rs.getObject("closure_expected_end_date", LocalDate.class));
    }

    private static <T> Optional<T> first(List<T> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** DB 시각은 UTC 벽시계(hibernate.jdbc.time_zone=UTC) */}

package com.alleycrm.coupon.repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 쿠폰 사용 확인 · 적용 이력(E32)에 필요한 예약 읽기. 예약 표(D 영역)는 쓰지 않는다. 사장님 요청에서 오는 조회는 가게 조건을 함께 건다(IDOR).
 * 적용 이력용 메서드는 서버 내부 흐름(예약 신청 · 취소)에서만 부른다.
 */
@Repository
public class ReservationStatusReader {

    private final JdbcTemplate jdbc;

    ReservationStatusReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 그 가게의 예약이면 상태(`reservation.status`), 없거나 다른 가게 예약이면 빈 값. */
    public Optional<String> findStatusOfStoreReservation(long reservationId, long storeId) {
        List<String> rows = jdbc.queryForList(
                "SELECT status FROM reservation WHERE id = ? AND store_id = ?", String.class, reservationId, storeId);
        return rows.stream().findFirst();
    }

    /**
     * 예약 행을 잠그고(`FOR UPDATE`) 상태 · 취소 사유를 읽는다(E32 쿠폰 연결 해제, 잠금 순서 예약 → 쿠폰). 예약은 쓰지 않는다.
     * 취소 흐름(D)이 이미 같은 트랜잭션에서 잠갔으면 다시 기다리지 않는다.
     */
    public Optional<LockedReservation> lockStatus(long reservationId) {
        List<LockedReservation> rows = jdbc.query("SELECT status, cancel_reason FROM reservation WHERE id = ? FOR UPDATE",
                (rs, i) -> new LockedReservation(rs.getString("status"), rs.getString("cancel_reason")), reservationId);
        return rows.stream().findFirst();
    }

    /** 잠근 예약의 상태(`reservation.status`)와 취소 사유(`cancel_reason`, 취소가 아니면 null). */
    public record LockedReservation(String status, String cancelReason) {
    }

    /** 예약 신청 시각(UTC). 쿠폰 적용 시각의 근거다(적용은 신청과 같은 트랜잭션, CONTRACTS_API 3.4 「처음 적용」). */
    public Instant requestedAt(long reservationId) {
        LocalDateTime at = jdbc.queryForObject(
                "SELECT requested_at FROM reservation WHERE id = ?", LocalDateTime.class, reservationId);
        return at.toInstant(ZoneOffset.UTC);
    }
}

package com.alleycrm.coupon.repository;

import com.alleycrm.coupon.domain.CouponStatus;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 회원 쿠폰 목록(E24 #403, CONTRACTS_API 「회원 쿠폰 목록」)에 붙일 가게 · 예약 · 지난 다운로드를 한 번씩 묶어 읽는다(읽기 전용).
 * 가게는 가입 상태와 상관없이 읽는다 — 탈퇴한 가게의 과거 쿠폰도 이름을 보여준다.
 */
@Repository
public class MyCouponReader {

    /** 쿠폰에 붙일 가게 값과 재다운로드 판단 값. */
    public record StoreRow(long id, String name, String joinStatus, String businessStatus, Instant businessStatusChangedAt) {
    }

    /** 쿠폰이 이어진 예약(저장값 그대로). */
    public record ReservationRow(long id, String reservationNo, long storeId, Instant startAt, String status,
            Instant requestedAt, Instant canceledAt, Instant visitedAt) {
    }

    /** 같은 회원이 행사에서 받은 쿠폰 한 장(상태 필터와 상관없는 전체 이력). */
    public record PastDownloadRow(long couponPolicyId, Instant downloadedAt, CouponStatus status) {
    }

    private final NamedParameterJdbcTemplate named;

    MyCouponReader(JdbcTemplate jdbc) {
        this.named = new NamedParameterJdbcTemplate(jdbc);
    }

    public Map<Long, StoreRow> stores(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return named.query("""
                        SELECT id, name, join_status, business_status, business_status_changed_at FROM store WHERE id IN (:ids)
                        """, new MapSqlParameterSource("ids", ids),
                        (rs, n) -> new StoreRow(rs.getLong("id"), rs.getString("name"), rs.getString("join_status"),
                                rs.getString("business_status"),
                                utc(rs.getObject("business_status_changed_at", LocalDateTime.class))))
                .stream().collect(Collectors.toMap(StoreRow::id, Function.identity()));
    }

    /** 쿠폰에 이어진 예약 중 이 손님의 것만 읽는다 — 다른 손님 예약은 어떤 경우에도 붙이지 않는다. */
    public Map<Long, ReservationRow> reservations(long customerId, Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return named.query("""
                        SELECT id, reservation_no, store_id, start_at, status, requested_at, canceled_at, visited_at
                        FROM reservation WHERE id IN (:ids) AND customer_id = :customerId
                        """, new MapSqlParameterSource("ids", ids).addValue("customerId", customerId),
                        (rs, n) -> new ReservationRow(rs.getLong("id"), rs.getString("reservation_no"), rs.getLong("store_id"),
                                utc(rs.getObject("start_at", LocalDateTime.class)), rs.getString("status"),
                                utc(rs.getObject("requested_at", LocalDateTime.class)),
                                utc(rs.getObject("canceled_at", LocalDateTime.class)),
                                utc(rs.getObject("visited_at", LocalDateTime.class))))
                .stream().collect(Collectors.toMap(ReservationRow::id, Function.identity()));
    }

    /** 이 회원이 그 행사들에서 받은 쿠폰 전부(상태 상관없음). 재다운로드 제한 계산용(CouponLimitRepository와 같은 행). */
    public List<PastDownloadRow> pastDownloads(long customerId, Collection<Long> couponPolicyIds) {
        if (couponPolicyIds.isEmpty()) {
            return List.of();
        }
        return named.query("""
                        SELECT coupon_policy_id, downloaded_at, status FROM coupon
                        WHERE customer_id = :customerId AND coupon_policy_id IN (:policyIds)
                        """, new MapSqlParameterSource("customerId", customerId).addValue("policyIds", couponPolicyIds),
                (rs, n) -> new PastDownloadRow(rs.getLong("coupon_policy_id"),
                        utc(rs.getObject("downloaded_at", LocalDateTime.class)),
                        CouponStatus.fromCode(rs.getString("status"))
                                .orElseThrow(() -> new IllegalStateException("알 수 없는 coupon.status"))));
    }

    /** DB의 DATETIME 칸은 UTC 시각 그대로다. */
    private static Instant utc(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}

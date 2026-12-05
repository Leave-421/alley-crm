package com.alleycrm.reservation;

import static com.alleycrm.common.time.ServiceTime.instant;
import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.reservation.owner.NameMask;
import com.alleycrm.wallet.WalletOwner;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 휴업 취소 대상 조회와 잠금 모으기(D30 #491, 12-04 최종 계약 4장 「취소 대상 조회」 · 9장). 상태는 바꾸지 않는다.
 * 쓰기는 {@link ReservationStateService#cancelForClosure}가 기존 한 건 취소 순서로 한다.
 * <p>
 * 대상: 그 가게의 확정 예약 중 아직 시작하지 않았고(예약 시각 &gt; 지금) 시작 시각이 휴업 날짜 범위(Asia/Seoul) 안인 것.
 * 범위는 시작일 00:00부터 종료 예정일 다음 날 00:00 전까지(양 끝 날짜 포함), 종료 예정일이 없으면(무기한) 끝이 없다.
 * 예약 가능 기간과 무관하다(기간을 줄이기 전에 받은 장기 예약도 대상).
 */
@Component
class ClosureCancelTargets {

    private static final String TARGET_COLUMNS = """
            SELECT id, reservation_no, start_at, party_size, deposit_amount, customer_id FROM reservation
            WHERE store_id = ? AND status = ? AND start_at > ?
            """;

    private final JdbcTemplate jdbc;
    private final DepositBalance deposits;

    ClosureCancelTargets(JdbcTemplate jdbc, DepositBalance deposits) {
        this.jdbc = jdbc;
        this.deposits = deposits;
    }

    /**
     * 대상 목록(ID 오름차순). lock이면 예약 행과 그 예약금 거래를 잠그는 읽기로 읽는다(최신 커밋, 가게 행을 잠근 트랜잭션에서만).
     *
     * @param expectedEndDate 종료 예정일(그날 포함). null이면 무기한
     */
    List<ClosureTarget> read(long storeId, LocalDate startDate, LocalDate expectedEndDate, Instant now, boolean lock) {
        return read(storeId, List.of(new ClosureRange(startDate, expectedEndDate)), now, lock);
    }

    /**
     * 여러 날짜 범위의 대상을 한 번에(ID 오름차순, 겹친 범위여도 한 번씩). 범위가 없으면 SQL 없이 빈 목록.
     * 앞뒤로 함께 넓힌 휴업처럼 두 범위여도 잠그는 읽기는 한 번이라 예약 잠금이 한 묶음으로 잡힌다.
     */
    List<ClosureTarget> read(long storeId, List<ClosureRange> ranges, Instant now, boolean lock) {
        if (ranges.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(List.of(storeId, ReservationStatus.CONFIRMED, utc(now)));
        List<String> conditions = new ArrayList<>();
        for (ClosureRange range : ranges) {
            args.add(utc(range.startDate().atStartOfDay(ServiceTime.ZONE).toInstant()));
            if (range.endDate() == null) {
                conditions.add("start_at >= ?");
            } else {
                conditions.add("(start_at >= ? AND start_at < ?)");
                args.add(utc(range.endDate().plusDays(1).atStartOfDay(ServiceTime.ZONE).toInstant()));
            }
        }
        String sql = TARGET_COLUMNS + " AND (" + String.join(" OR ", conditions) + ")";
        sql += " ORDER BY id" + (lock ? " FOR UPDATE" : "");
        List<Row> rows = jdbc.query(sql, (rs, n) -> new Row(rs.getLong("id"), rs.getString("reservation_no"),
                instant(rs.getObject("start_at", LocalDateTime.class)), rs.getInt("party_size"),
                rs.getInt("deposit_amount"), rs.getLong("customer_id")), args.toArray());
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> refunds = deposits.remaining(rows.stream().map(Row::id).toList(), lock);
        Map<Long, String> names = names(rows.stream().map(Row::customerId).distinct().toList());
        return rows.stream().map(r -> new ClosureTarget(r.id(), r.reservationNo(), r.startAt(), r.partySize(),
                NameMask.mask(names.get(r.customerId())), r.depositAmount(), refunds.getOrDefault(r.id(), 0L))).toList();
    }

    /**
     * 취소 전에 대상 예약에 걸린 쿠폰 → 행사 → 지갑(손님 → 기금)을 각각 ID 오름차순으로 한 행씩 잠근다(12-04 최종 계약 9장
     * 「기존 한 건 취소를 부르기 전에 필요한 잠금을 모아 잡음」). 한 건씩 취소하다 앞 건의 지갑을 쥔 채 다음 건의 쿠폰 · 행사를
     * 기다리는 교착을 막는다. 여러 행을 한 번에 FOR UPDATE하면 잠그는 순서가 인덱스 순서를 따라가므로 한 행씩 잠근다.
     * 예약 행은 이미 잠겨 있어야 한다(대상 예약에 새 쿠폰이 붙지 않는다).
     */
    void lockRelated(long storeId, Collection<Long> reservationIds, Collection<Long> memberCustomerIds) {
        if (reservationIds.isEmpty()) {
            return;
        }
        String in = String.join(",", Collections.nCopies(reservationIds.size(), "?"));
        List<Long> couponIds = jdbc.queryForList("SELECT id FROM coupon WHERE reservation_id IN (" + in + ")",
                Long.class, reservationIds.toArray());
        for (Long id : new TreeSet<>(couponIds)) {
            jdbc.queryForList("SELECT id FROM coupon WHERE id = ? FOR UPDATE", Long.class, id);
        }
        List<Long> eventIds = couponIds.isEmpty() ? List.of() : jdbc.queryForList(
                "SELECT DISTINCT association_event_id FROM coupon WHERE association_event_id IS NOT NULL AND id IN ("
                        + String.join(",", Collections.nCopies(couponIds.size(), "?")) + ")", Long.class, couponIds.toArray());
        for (Long id : new TreeSet<>(eventIds)) {
            jdbc.queryForList("SELECT id FROM association_coupon_event WHERE id = ? FOR UPDATE", Long.class, id);
        }
        for (Long customerId : new TreeSet<>(memberCustomerIds)) {
            lockWallet(WalletOwner.customer(customerId));
        }
        if (!eventIds.isEmpty()) {
            // 예산을 돌려준 상인회 행사 쿠폰이면 취소 때 기금 지갑에 센 금액을 돌려준다(FundBudgetService.returnCountedOnCancel)
            lockWallet(WalletOwner.fund(StoreRegion.of(jdbc, storeId)));
        }
    }

    /** 대상 손님 중 회원(지갑이 있는 손님) ID */
    List<Long> memberCustomers(Collection<Long> customerIds) {
        if (customerIds.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("SELECT id FROM customer WHERE type = 'member' AND id IN ("
                + String.join(",", Collections.nCopies(customerIds.size(), "?")) + ")", Long.class, customerIds.toArray());
    }

    /** 대상 예약의 손님 ID. 이미 잠근 예약 행을 다시 잠그는 읽기로 읽어 최신 커밋을 본다(TiDB 일반 읽기는 시작 시점 스냅숏) */
    Map<Long, Long> customersOf(Collection<Long> reservationIds) {
        Map<Long, Long> out = new HashMap<>();
        if (reservationIds.isEmpty()) {
            return out;
        }
        jdbc.query("SELECT id, customer_id FROM reservation WHERE id IN ("
                + String.join(",", Collections.nCopies(reservationIds.size(), "?")) + ") FOR UPDATE",
                rs -> {
                    out.put(rs.getLong("id"), rs.getLong("customer_id"));
                }, reservationIds.toArray());
        return out;
    }

    private void lockWallet(WalletOwner owner) {
        // 지갑이 아직 없으면 잠글 행이 없다. 환불 때 WalletService가 만든다(그 손님 지갑은 이 트랜잭션만 만든다)
        jdbc.queryForList("SELECT id FROM wallet WHERE owner_type = ? AND owner_id = ? FOR UPDATE", Long.class,
                owner.type(), owner.id());
    }

    private Map<Long, String> names(List<Long> customerIds) {
        Map<Long, String> out = new HashMap<>();
        jdbc.query("SELECT id, name FROM customer WHERE id IN ("
                + String.join(",", Collections.nCopies(customerIds.size(), "?")) + ")",
                rs -> {
                    out.put(rs.getLong("id"), rs.getString("name"));
                }, customerIds.toArray());
        return out;
    }

    private record Row(long id, String reservationNo, Instant startAt, int partySize, int depositAmount, long customerId) {
    }
}

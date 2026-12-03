package com.alleycrm.settlement;

import static com.alleycrm.common.time.ServiceTime.instant;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.reservation.SettlementMonth;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상인회 월 정산 조회 · 확정(D17, FR-STL-05). 정산 달 = 방문 처리된 달(D15가 수수료에 남김). 방문 전에 취소된 예약은 수수료가
 * 없으므로 자동으로 빠진다. 확정은 확인 기록이며 잔액 · 수수료를 바꾸지 않는다(11-24). 가게 단위 묶음 숫자만 다룬다(FR-ANL-05).
 */
@Service
class SettlementService {

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final SettlementLock locks;

    SettlementService(JdbcTemplate jdbc, Clock clock, SettlementLock locks) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.locks = locks;
    }

    /** 그 권역 · 그 달의 정산 요약(화면 응답 그대로) */
    @Transactional(readOnly = true)
    Map<String, Object> summary(long regionId, String m) {
        List<StoreRow> stores = jdbc.query("""
                SELECT s.id, s.name, COUNT(*) AS cnt, SUM(f.fee_amount) AS fee, ROUND(AVG(f.fee_base)) AS avg_base,
                       SUM(f.coupon_cost) AS coupon_cost, COALESCE(SUM(d.diff), 0) AS fee_difference
                FROM referral_fee f JOIN store s ON s.id = f.receiving_store_id
                LEFT JOIN %s d ON d.reservation_id = f.reservation_id
                WHERE s.region_id = ? AND f.settlement_month = ?
                GROUP BY s.id, s.name
                ORDER BY s.name, s.id
                """.formatted(FeeDifference.BY_RESERVATION), (rs, i) -> new StoreRow(
                String.valueOf(rs.getLong("id")),
                rs.getString("name"),
                rs.getInt("cnt"),
                rs.getLong("fee") + rs.getLong("fee_difference"),
                rs.getLong("fee_difference"),
                rs.getLong("avg_base"),
                rs.getLong("coupon_cost")), regionId, m);
        List<Map<String, Object>> row = jdbc.queryForList(
                "SELECT status, confirmed_at FROM settlement WHERE region_id = ? AND month = ?", regionId, m);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("month", m);
        out.put("status", row.isEmpty() ? "aggregated" : row.get(0).get("status"));
        out.put("confirmedAt", row.isEmpty() ? null : instant((LocalDateTime) row.get(0).get("confirmed_at")));
        int unprocessed = unprocessedReports(regionId, m);
        out.put("confirmableAt", SettlementLock.confirmableAt(m));
        out.put("canConfirm", row.isEmpty() && graceOver(m) && unprocessed == 0);
        out.put("unprocessedReportCount", unprocessed);
        out.put("count", stores.stream().mapToInt(StoreRow::count).sum());
        out.put("totalFee", stores.stream().mapToLong(StoreRow::totalFee).sum());
        out.put("stores", stores);
        return out;
    }

    /**
     * 확정(FR-STL-05 #4): 그 달이 끝났고, 처리되지 않은 신고가 없어야 한다(#5, 11-25 (5)). 이미 확정이면 conflict.
     * 그 달 수수료 행에 정산 id를 단다. 잔액은 바꾸지 않는다.
     */
    // READ COMMITTED: 권역 잠금을 얻은 뒤의 미처리 신고 수 조회가, 잠금을 기다리는 사이 커밋된 신고 접수를 본다
    @Transactional(isolation = Isolation.READ_COMMITTED)
    void confirm(long regionId, String m) {
        locks.lockRegion(regionId); // 같은 권역의 정정 · 늦은 방문 처리와 차례로
        if (!graceOver(m) || unprocessedReports(regionId, m) > 0) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        LocalDateTime now = ServiceTime.utc(Instant.now(clock));
        // 같은 달을 동시에 확정해도 uk_settlement_month가 한 행만 남긴다
        int inserted = jdbc.update("""
                INSERT IGNORE INTO settlement (region_id, month, status, confirmed_at) VALUES (?, ?, 'confirmed', ?)
                """, regionId, m, now);
        if (inserted == 0) {
            throw new ApiException(ErrorCode.CONFLICT); // 이미 확정
        }
        long settlementId = jdbc.queryForObject("SELECT id FROM settlement WHERE region_id = ? AND month = ?",
                Long.class, regionId, m);
        jdbc.update("""
                UPDATE referral_fee f JOIN store s ON s.id = f.receiving_store_id
                SET f.settlement_id = ?
                WHERE s.region_id = ? AND f.settlement_month = ?
                """, settlementId, regionId, m);
    }

    /** 그 달에 걸린 미처리 신고 수. 신고의 달은 예약의 귀속 월이다(SettlementMonth, 12-01) */
    private int unprocessedReports(long regionId, String month) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM visit_report v
                JOIN reservation r ON r.id = v.reservation_id
                JOIN store s ON s.id = r.store_id
                WHERE s.region_id = ? AND v.status <> 'done'
                  AND\s""" + SettlementMonth.SQL + " = ?", Integer.class, regionId, month);
        return n == null ? 0 : n;
    }

    /** 신고 유예기간(다음 달 1 ~ 7일)이 끝났는지 = 다음 달 8일 00:00(Asia/Seoul)이 지났는지 */
    private boolean graceOver(String month) {
        return !Instant.now(clock).isBefore(SettlementLock.confirmableAt(month));
    }

    /** 가게별 정산 한 줄. avgVisitAmount = 소개 건 평균 방문 금액(쿠폰 할인 후, 원 단위 반올림). 낮은지 판단하지 않는다 */
    record StoreRow(String storeId, String storeName, int count, long totalFee, long feeDifference, long avgVisitAmount,
            long couponCost) {
    }
}

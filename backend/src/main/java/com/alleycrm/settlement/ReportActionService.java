package com.alleycrm.settlement;

import static com.alleycrm.common.time.ServiceTime.instant;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.reservation.SettlementMonth;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.visitreport.VisitReport;
import com.alleycrm.visitreport.VisitReportService;
import com.alleycrm.visitreport.VisitReportService.Actionable;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 인정된 신고의 상인회 대리 처리(D25, 11-29 · 11-30 ① 상인회만, CONTRACTS_API 「D25」).
 * <ul>
 *   <li>잠금 순서: 권역(월 확정 · 신고 접수와 같은 잠금) → 조치 대기 신고(C24 findActionable) → 예약</li>
 *   <li>금액 신고: 인정 금액으로 금액 정정(D22). 지금 금액과 같으면 정정 · 거래 없이 완료(11-30 ③)</li>
 *   <li>미처리 신고: 인정 금액을 방문 금액으로 늦은 방문 처리(D23)</li>
 *   <li>처리에 성공한 같은 트랜잭션에서 신고를 끝낸다(C24 completeAction). 실패하면 통째로 되돌아가 조치 대기로 남는다</li>
 * </ul>
 */
@Service
public class ReportActionService {

    private final JdbcTemplate jdbc;
    private final SettlementLock locks;
    private final VisitReportService reports;
    private final VisitAmountCorrectionService corrections;
    private final ReservationStateService states;
    private final Clock clock;

    ReportActionService(JdbcTemplate jdbc, SettlementLock locks, VisitReportService reports,
            VisitAmountCorrectionService corrections, ReservationStateService states, Clock clock) {
        this.jdbc = jdbc;
        this.locks = locks;
        this.reports = reports;
        this.corrections = corrections;
        this.states = states;
        this.clock = clock;
    }

    // READ COMMITTED: 권역 잠금을 얻은 뒤의 조회(신고 상태 · 확정 여부 · 금액)가 잠금을 기다리는 사이 커밋된 확정 · 처리를 본다
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Result act(long regionId, long reportId) {
        // 신고가 이 권역 가게 예약의 것인지(다른 권역 · 없음 = 404). 잠그기 전 확인이라 잠근 뒤 다시 본다
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.id AS reservation_id, r.store_id, r.start_at, s.region_id
                FROM visit_report v JOIN reservation r ON r.id = v.reservation_id JOIN store s ON s.id = r.store_id
                WHERE v.id = ?
                """, reportId);
        if (rows.isEmpty() || ((Number) rows.get(0).get("region_id")).longValue() != regionId) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        long storeId = ((Number) rows.get(0).get("store_id")).longValue();
        Instant startAt = instant((LocalDateTime) rows.get(0).get("start_at"));

        locks.lockRegion(regionId);
        Actionable a = reports.findActionable(reportId).orElseThrow(() -> new ApiException(ErrorCode.CONFLICT));

        Result result;
        if (VisitReport.TYPE_AMOUNT.equals(a.type())) {
            int current = currentAmount(a.reservationId());
            if (current == a.acceptedAmount()) {
                String month = jdbc.queryForObject("SELECT " + SettlementMonth.SQL + " FROM reservation r WHERE r.id = ?",
                        String.class, a.reservationId());
                locks.requireOpen(regionId, month);
                result = new Result(reportId, a, current, a.acceptedAmount(), 0, month);
            } else {
                VisitAmountCorrectionService.Correction c =
                        corrections.correct(storeId, a.reservationId(), a.acceptedAmount(), reportId);
                result = new Result(reportId, a, c.originalAmount(), c.correctedAmount(), c.feeDifference(),
                        c.settlementMonth());
            }
        } else {
            states.lateVisit(storeId, a.reservationId(), a.acceptedAmount());
            result = new Result(reportId, a, null, a.acceptedAmount(), 0, ServiceTime.month(startAt));
        }
        if (!reports.completeAction(reportId)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        return result.completedAt(Instant.now(clock));
    }

    /** 지금 방문 금액 = 마지막 정정 금액, 정정이 없으면 방문 처리 금액. 방문이 아니면 409 */
    private int currentAmount(long reservationId) {
        List<Map<String, Object>> r = jdbc.queryForList(
                "SELECT status, visit_amount FROM reservation WHERE id = ? FOR UPDATE", reservationId);
        if (r.isEmpty() || !"visited".equals(r.get(0).get("status"))) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        List<Integer> last = jdbc.queryForList(
                "SELECT corrected_amount FROM visit_amount_correction WHERE reservation_id = ? ORDER BY id DESC LIMIT 1",
                Integer.class, reservationId);
        return last.isEmpty() ? ((Number) r.get(0).get("visit_amount")).intValue() : last.get(0);
    }

    /** 응답(CONTRACTS_API 「D25」). beforeAmount는 늦은 방문 처리면 null */
    public record Result(String reportId, String reservationId, String type, String status, Integer beforeAmount,
            int afterAmount, int feeDifference, String settlementMonth, Instant actionCompletedAt) {

        Result(long reportId, Actionable a, Integer before, int after, int feeDifference, String month) {
            this(String.valueOf(reportId), String.valueOf(a.reservationId()), a.type(), "done", before, after,
                    feeDifference, month, null);
        }

        Result completedAt(Instant at) {
            return new Result(reportId, reservationId, type, status, beforeAmount, afterAmount, feeDifference,
                    settlementMonth, at);
        }
    }
}

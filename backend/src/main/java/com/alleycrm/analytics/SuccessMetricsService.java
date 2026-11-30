package com.alleycrm.analytics;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.setting.SettingKey;
import com.alleycrm.setting.SettingService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상인회 성공 지표(A-01, FR-ANL-06, C18): 코스 제안 수락률 · 재방문율(권역 · 가게) · 그 달 소개 수수료 총액.
 * 집계라 다른 도메인 표를 네이티브 SQL로 읽기만 한다. 재방문율은 사람 묶음이라 5명 미만이면 숨긴다(FR-ANL-05).
 */
@Service
public class SuccessMetricsService {

    /** 분모: 권역 가게 예약에 표시된 정식 코스 제안(조합당 1행). 분자: 그중 소개가 확정된(수수료가 생긴) 제안, 제안당 1 */
    private static final String ACCEPTANCE = """
            SELECT %s AS grp, COUNT(*) AS shown,
                   COUNT(DISTINCT CASE WHEN EXISTS (SELECT 1 FROM reservation cr JOIN referral_fee f ON f.reservation_id = cr.id
                                                     WHERE cr.course_proposal_id = p.id) THEN p.id END) AS accepted
            FROM course_proposal p
            JOIN reservation b ON b.id = p.base_reservation_id
            JOIN store s ON s.id = b.store_id
            WHERE s.region_id = ?
            GROUP BY grp
            """;

    /**
     * 손님 · 묶음(권역이면 0, 가게면 가게 ID)마다 방문한 날(예약 시작 시각, 운영 시간대)을 하루 한 번으로 줄이고,
     * 바로 앞 방문일과의 간격이 1 ~ N일인 날이 있으면 재방문한 손님이다(같은 날 두 번은 재방문이 아님).
     */
    private static final String REVISIT = """
            SELECT grp, COUNT(*) AS customers, SUM(revisited) AS revisited
            FROM (
                SELECT grp, customer_id, MAX(gap BETWEEN 1 AND ?) AS revisited
                FROM (
                    SELECT grp, customer_id,
                           DATEDIFF(day, LAG(day) OVER (PARTITION BY grp, customer_id ORDER BY day)) AS gap
                    FROM (
                        SELECT DISTINCT %s AS grp, r.customer_id, DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) AS day
                        FROM reservation r JOIN store s ON s.id = r.store_id
                        WHERE r.status = 'visited' AND s.region_id = ?
                    ) d
                ) g
                GROUP BY grp, customer_id
            ) c
            GROUP BY grp
            """;

    /**
     * 예약 · 방문 · 취소(사유별). 취소율 분모는 결과가 정해진 예약(방문 + 취소)이고, 신청 · 확정 중인 예약은 예약 수에만 든다.
     * 묶음(%s), 가게 조건, 예약 시작 시각 범위 [from, to)는 쓰는 쪽이 정한다(C18 권역 · C19 가게 · 사장님 분석).
     */
    private static final String RESERVATIONS = """
            SELECT %s AS grp, COUNT(*) AS total, COUNT(DISTINCT r.customer_id) AS people,
                   SUM(r.status = 'visited') AS visited, SUM(r.status = 'canceled') AS canceled,
                   SUM(r.status = 'canceled' AND r.cancel_reason = 'customer_canceled') AS customer_canceled,
                   SUM(r.status = 'canceled' AND r.cancel_reason = 'store_rejected') AS store_rejected,
                   SUM(r.status = 'canceled' AND r.cancel_reason = 'auto_canceled') AS auto_canceled
            FROM reservation r JOIN store s ON s.id = r.store_id
            WHERE s.region_id = ? AND (? IS NULL OR s.id = ?)
              AND (? IS NULL OR r.start_at >= ?) AND (? IS NULL OR r.start_at < ?)
            GROUP BY grp
            """;

    /** 그 달 수수료 합계 + 상인회가 '맞음'으로 기록한 금액 신고의 수수료 차액(월 정산 화면과 같은 기준) */
    private static final String FEE_TOTAL = """
            SELECT COALESCE(SUM(f.fee_amount), 0)
                   + COALESCE(SUM((SELECT COALESCE(SUM(x.fee_difference), 0) FROM visit_amount_correction x
                                   WHERE x.reservation_id = f.reservation_id)), 0)
            FROM referral_fee f JOIN store s ON s.id = f.receiving_store_id
            WHERE s.region_id = ? AND f.settlement_month = ?
            """;

    private final JdbcTemplate jdbc;
    private final SettingService settings;
    private final Clock clock;

    SuccessMetricsService(JdbcTemplate jdbc, SettingService settings, Clock clock) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.clock = clock;
    }

    /** @param month YYYY-MM, 없으면 이번 달(운영 시간대). 수수료 총액에만 쓴다 */
    @Transactional(readOnly = true)
    public Metrics metrics(AccountPrincipal me, String month) {
        me.requireRole(AccountRole.ASSOCIATION);
        long regionId = me.regionId();
        YearMonth ym = month(month);
        int revisitDays = settings.getInt(regionId, SettingKey.REVISIT_DAYS);

        Acceptance acceptance = acceptance("0", regionId).getOrDefault("0", Acceptance.EMPTY);
        Map<String, Rate> region = revisit("0", revisitDays, regionId);
        Map<String, Rate> byStore = revisitByStore(revisitDays, regionId);
        List<StoreRevisit> stores = jdbc.query("""
                SELECT id, name FROM store WHERE region_id = ? AND join_status IN ('approved', 'withdraw_requested')
                ORDER BY name, id
                """, (rs, i) -> {
            String id = String.valueOf(rs.getLong("id"));
            return new StoreRevisit(id, rs.getString("name"), byStore.getOrDefault(id, Rate.EMPTY));
        }, regionId);

        Long feeTotal = jdbc.queryForObject(FEE_TOTAL, Long.class, regionId, ym.toString());
        Reservations cancellation = reservations("0", regionId, null, null, null, true).getOrDefault("0", Reservations.EMPTY);
        return new Metrics(acceptance, new RevisitSummary(revisitDays, region.getOrDefault("0", Rate.EMPTY), stores),
                new FeeTotal(ym.toString(), feeTotal), cancellation);
    }

    /**
     * 묶음 → 예약 · 방문 · 취소. storeId가 있으면 그 가게만, from · to(UTC, [from, to))가 있으면 예약 시작 시각으로 거른다.
     * mask면 묶음의 고유 손님이 1 ~ 4명일 때 숨긴다(상인회 화면).
     */
    Map<String, Reservations> reservations(String group, long regionId, Long storeId, Instant from, Instant to,
            boolean mask) {
        LocalDateTime f = from == null ? null : LocalDateTime.ofInstant(from, ZoneOffset.UTC);
        LocalDateTime t = to == null ? null : LocalDateTime.ofInstant(to, ZoneOffset.UTC);
        Map<String, Reservations> out = new HashMap<>();
        jdbc.query(RESERVATIONS.formatted(group), rs -> {
            if (mask && MinimumGroup.mask(rs.getLong("total"), rs.getLong("people")).belowMinimum()) {
                out.put(rs.getString("grp"), Reservations.HIDDEN);
                return;
            }
            long canceled = rs.getLong("canceled");
            long decided = rs.getLong("visited") + canceled;
            CancelCounts counts = new CancelCounts(rs.getLong("customer_canceled"), rs.getLong("store_rejected"),
                    rs.getLong("auto_canceled"));
            out.put(rs.getString("grp"), new Reservations(rs.getLong("total"), rs.getLong("visited"), canceled,
                    rate(canceled, decided),
                    new CancelRates(rate(counts.customerCanceled(), decided), rate(counts.storeRejected(), decided),
                            rate(counts.autoCanceled(), decided)),
                    counts, false));
        }, regionId, storeId, storeId, f, f, t, t);
        return out;
    }

    /** 가게 ID → 그 가게 예약에 표시된 제안의 수락률(가게 성과 비교 C19) */
    Map<String, Acceptance> acceptanceByStore(long regionId) {
        return acceptance("b.store_id", regionId);
    }

    /** 가게 ID → 그 가게만 센 재방문율(가게 성과 비교 C19) */
    Map<String, Rate> revisitByStore(int days, long regionId) {
        return revisit("r.store_id", days, regionId);
    }

    private Map<String, Acceptance> acceptance(String group, long regionId) {
        Map<String, Acceptance> out = new HashMap<>();
        jdbc.query(ACCEPTANCE.formatted(group), rs -> {
            long shown = rs.getLong("shown");
            long accepted = rs.getLong("accepted");
            out.put(rs.getString("grp"), new Acceptance(shown, accepted, rate(accepted, shown)));
        }, regionId);
        return out;
    }

    /** 묶음 → 재방문율. 방문한 손님이 1 ~ 4명이면 숨긴다 */
    private Map<String, Rate> revisit(String group, int days, long regionId) {
        Map<String, Rate> out = new HashMap<>();
        jdbc.query(REVISIT.formatted(group), rs -> {
            long customers = rs.getLong("customers");
            long revisited = rs.getLong("revisited");
            out.put(rs.getString("grp"), MinimumGroup.mask(customers, customers).belowMinimum()
                    ? new Rate(null, null, null, true)
                    : new Rate(customers, revisited, rate(revisited, customers), false));
        }, days, regionId);
        return out;
    }

    private YearMonth month(String month) {
        if (month == null) {
            return YearMonth.from(Instant.now(clock).atZone(ServiceTime.ZONE));
        }
        try {
            return YearMonth.parse(month);
        } catch (DateTimeParseException e) {
            throw new ApiException(ErrorCode.INVALID);
        }
    }

    /** 소수 넷째 자리까지(0.15 = 15%). 분모가 0이면 null(표시하지 않음) */
    static Double rate(long numerator, long denominator) {
        return denominator == 0 ? null : Math.round(numerator * 10_000.0 / denominator) / 10_000.0;
    }

    /** @param rate 분모가 0이면 null(표시하지 않음, FR-ANL-06 #3) */
    public record Acceptance(long shownProposals, long acceptedProposals, Double rate) {
        static final Acceptance EMPTY = new Acceptance(0, 0, null);
    }

    /** 방문한 손님 수 · 재방문한 손님 수 · 비율. 숨기면(belowMinimum) 숫자는 모두 null, 방문이 없으면 0 · 0 · null */
    public record Rate(Long customers, Long revisitedCustomers, Double rate, boolean belowMinimum) {
        static final Rate EMPTY = new Rate(0L, 0L, null, false);
    }

    public record StoreRevisit(String storeId, String storeName, Rate revisit) {
    }

    public record RevisitSummary(int revisitDays, Rate region, List<StoreRevisit> stores) {
    }

    public record FeeTotal(String month, long amount) {
    }

    /** @param cancellation 권역 전체 예약 · 취소(전체 기간, A-01) */
    public record Metrics(Acceptance acceptance, RevisitSummary revisit, FeeTotal referralFee, Reservations cancellation) {
    }

    /** 사유별 취소율. 분모는 전체 취소율과 같다 */
    public record CancelRates(Double customerCanceled, Double storeRejected, Double autoCanceled) {
    }

    /** 사유별 취소 건수 */
    public record CancelCounts(Long customerCanceled, Long storeRejected, Long autoCanceled) {
    }

    /**
     * 예약 · 방문 · 취소(C18 권역 · C19 가게 · 사장님 분석이 같은 모양). 숨기면(belowMinimum) 숫자는 모두 null.
     *
     * @param total 모든 상태의 예약 수
     * @param cancelRate 취소 ÷ (방문 + 취소). 분모가 0이면 null
     */
    public record Reservations(Long total, Long visited, Long canceled, Double cancelRate, CancelRates cancelRateByReason,
            CancelCounts canceledByReason, boolean belowMinimum) {
        static final Reservations EMPTY = new Reservations(0L, 0L, 0L, null, new CancelRates(null, null, null),
                new CancelCounts(0L, 0L, 0L), false);
        static final Reservations HIDDEN = new Reservations(null, null, null, null, null, null, true);
    }
}

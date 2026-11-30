package com.alleycrm.analytics;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.analytics.SuccessMetricsService.Rate;
import com.alleycrm.analytics.SuccessMetricsService.Reservations;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.setting.SettingKey;
import com.alleycrm.setting.SettingService;
import com.alleycrm.store.StoreService;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사장님 예약 · 취소 분석(O-14, FR-ANL-06 · 07). 이번 주(월요일 시작) · 이번 달의 우리 가게 예약 · 방문 · 사유별 취소와,
 * 전체 기간 60일 재방문율. 기간은 예약 시작 시각, 운영 시간대(Asia/Seoul) 날짜로 정한다. 계산은 C18 · C19와 같다.
 */
@Service
public class ReservationStatsService {

    private final SuccessMetricsService metrics;
    private final SettingService settings;
    private final StoreService stores;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    ReservationStatsService(SuccessMetricsService metrics, SettingService settings, StoreService stores, JdbcTemplate jdbc,
            Clock clock) {
        this.metrics = metrics;
        this.settings = settings;
        this.stores = stores;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** @param period {@code week} · {@code month}(기본) */
    @Transactional(readOnly = true)
    public Stats stats(AccountPrincipal me, String period) {
        long storeId = stores.requireApprovedOwnStore(me);
        LocalDate today = Instant.now(clock).atZone(ServiceTime.ZONE).toLocalDate();
        LocalDate from;
        LocalDate to;
        if ("week".equals(period)) {
            from = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            to = from.plusDays(6);
        } else if (period == null || "month".equals(period)) {
            from = today.withDayOfMonth(1);
            to = today.with(TemporalAdjusters.lastDayOfMonth());
        } else {
            throw new ApiException(ErrorCode.INVALID);
        }
        long regionId = jdbc.queryForObject("SELECT region_id FROM store WHERE id = ?", Long.class, storeId);
        // 우리 가게 숫자라 숨기지 않는다. 재방문율은 C19 가게 단위와 같은 값(1 ~ 4명이면 숨김)
        Reservations reservations = metrics.reservations("r.store_id", regionId, storeId,
                from.atStartOfDay(ServiceTime.ZONE).toInstant(), to.plusDays(1).atStartOfDay(ServiceTime.ZONE).toInstant(),
                false).getOrDefault(String.valueOf(storeId), Reservations.EMPTY);
        int revisitDays = settings.getInt(regionId, SettingKey.REVISIT_DAYS);
        Rate revisit = metrics.revisitByStore(revisitDays, regionId).getOrDefault(String.valueOf(storeId), Rate.EMPTY);
        return new Stats(period == null ? "month" : period, from.toString(), to.toString(), reservations, revisitDays,
                revisit);
    }

    /**
     * @param from · to 기간의 첫날 · 마지막 날(둘 다 포함, YYYY-MM-DD, 운영 시간대)
     * @param revisit 기간과 관계없는 전체 기간 재방문율
     */
    public record Stats(String period, String from, String to, Reservations reservations, int revisitDays, Rate revisit) {
    }
}

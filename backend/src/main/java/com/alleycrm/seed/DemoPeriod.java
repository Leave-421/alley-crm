package com.alleycrm.seed;

import com.alleycrm.settlement.SettlementLock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;

/**
 * 가상 데이터의 기간(#315). 시드를 돌린 날(운영 시간대)을 '오늘'로 두고, 지난 기록은 어제까지 91일, 다가올 예약은 오늘부터 만든다.
 * 고정 날짜를 쓰지 않으므로 언제 시드를 돌려도 지난 기록이 미래에 있거나, 다가올 예약이 없는 일이 생기지 않는다.
 *
 * @param today 시드를 돌린 날(운영 시간대)
 * @param start 지난 기록의 첫날
 * @param end 지난 기록의 마지막 날(어제)
 */
public record DemoPeriod(LocalDate today, LocalDate start, LocalDate end) {

    /** 지난 기록 일수(학기 한 철, NFR-07). */
    static final int HISTORY_DAYS = 91;
    /** 확정 가능 시각 뒤 상인회가 확정했다고 두는 간격(다음 달 8일 10:00 KST). */
    static final Duration CONFIRM_AFTER_OPEN = Duration.ofHours(10);

    public DemoPeriod {
        if (start.isAfter(end) || !end.isBefore(today)) {
            throw new IllegalArgumentException("가상 데이터 기간이 맞지 않습니다: " + start + " ~ " + end + ", 오늘 " + today);
        }
    }

    /** 오늘 기준 기간: 어제까지 {@link #HISTORY_DAYS}일. */
    public static DemoPeriod endingBefore(LocalDate today) {
        LocalDate end = today.minusDays(1);
        return new DemoPeriod(today, end.minusDays(HISTORY_DAYS - 1), end);
    }

    /** 서버 시각 기준 기간(오늘 = 그 시각의 운영 시간대 날짜). */
    public static DemoPeriod at(Instant now) {
        return endingBefore(LocalDate.ofInstant(now, DemoReservationPlanner.SERVICE_ZONE));
    }

    /** 지난 기록의 일수. */
    int days() {
        return (int) (end.toEpochDay() - start.toEpochDay()) + 1;
    }

    /** 지난 기록의 끝: 오늘 00:00(운영 시간대). */
    Instant historyEnd() {
        return today.atStartOfDay(DemoReservationPlanner.SERVICE_ZONE).toInstant();
    }

    /**
     * 지난 기록 기간에 상인회가 이미 확정한 것으로 두는 마지막 달. 확정 가능 시각(다음 달 8일 00:00 KST,
     * {@link SettlementLock#confirmableAt})이 오늘 00:00(운영 시간대) 이전이거나 같은 달까지다. 다음 달 1 ~ 7일은 신고 유예기간이라
     * 그 달은 아직 집계 중으로 둔다(11-29 정책 결정 5). 시드가 정산을 자동 확정하는 정책이 아니라, 시연 시점에 이미 지난 확정을 만드는 것이다.
     */
    YearMonth lastConfirmedMonth() {
        YearMonth month = YearMonth.from(end);
        while (SettlementLock.confirmableAt(month.toString()).isAfter(historyEnd())) {
            month = month.minusMonths(1);
        }
        return month;
    }

    /**
     * 확정한 것으로 두는 달의 확정 시각: 확정 가능 시각 10시간 뒤(상인회 업무 시간). 그 시각이 오늘 00:00보다 늦으면(오늘이 바로
     * 그 8일) 확정 가능 시각 그대로 — 미래 시각의 확정 기록을 만들지 않고, 유예기간 안의 시각도 쓰지 않는다.
     */
    Instant confirmedAt(YearMonth month) {
        Instant confirmable = SettlementLock.confirmableAt(month.toString());
        Instant businessHours = confirmable.plus(CONFIRM_AFTER_OPEN);
        return businessHours.isAfter(historyEnd()) ? confirmable : businessHours;
    }
}

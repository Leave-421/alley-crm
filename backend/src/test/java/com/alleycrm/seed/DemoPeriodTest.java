package com.alleycrm.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.settlement.SettlementLock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;

/**
 * 시드의 월 정산 확정(11-29 정책 결정 5): 다음 달 1 ~ 7일은 신고 유예기간, 8일 00:00(KST)부터 확정 가능. 시드는 그 시점이 이미 지난 달만
 * 확정해 두고, 확정 시각은 확정 가능 시각 이후 · 시드 시점(오늘 00:00 KST) 이전이다.
 */
class DemoPeriodTest {

    @Test
    void 다음_달_7일까지는_전달을_확정하지_않고_8일부터_확정한다() {
        assertThat(DemoPeriod.endingBefore(LocalDate.of(2026, 12, 1)).lastConfirmedMonth()).isEqualTo(YearMonth.of(2026, 10));
        assertThat(DemoPeriod.endingBefore(LocalDate.of(2026, 12, 2)).lastConfirmedMonth()).isEqualTo(YearMonth.of(2026, 10));
        assertThat(DemoPeriod.endingBefore(LocalDate.of(2026, 12, 7)).lastConfirmedMonth()).isEqualTo(YearMonth.of(2026, 10));
        assertThat(DemoPeriod.endingBefore(LocalDate.of(2026, 12, 8)).lastConfirmedMonth()).isEqualTo(YearMonth.of(2026, 11));
        assertThat(DemoPeriod.endingBefore(LocalDate.of(2026, 12, 9)).lastConfirmedMonth()).isEqualTo(YearMonth.of(2026, 11));
        // 해 넘김
        assertThat(DemoPeriod.endingBefore(LocalDate.of(2027, 1, 7)).lastConfirmedMonth()).isEqualTo(YearMonth.of(2026, 11));
        assertThat(DemoPeriod.endingBefore(LocalDate.of(2027, 1, 8)).lastConfirmedMonth()).isEqualTo(YearMonth.of(2026, 12));
    }

    @Test
    void 확정_시각은_확정_가능_시각_이후이고_미래가_아니다() {
        for (LocalDate today : new LocalDate[] {LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 8),
                LocalDate.of(2026, 12, 9), LocalDate.of(2027, 1, 8)}) {
            DemoPeriod period = DemoPeriod.endingBefore(today);
            Instant todayStart = period.historyEnd();
            for (YearMonth m = period.lastConfirmedMonth(); !m.isBefore(YearMonth.from(period.start())); m = m.minusMonths(1)) {
                Instant at = period.confirmedAt(m);
                assertThat(at).as("%s 시드의 %s 확정", today, m)
                        .isAfterOrEqualTo(SettlementLock.confirmableAt(m.toString()))
                        .isBeforeOrEqualTo(todayStart);
            }
        }
        // 지난 달은 8일 10:00 KST(업무 시간)
        assertThat(DemoPeriod.endingBefore(LocalDate.of(2026, 12, 1)).confirmedAt(YearMonth.of(2026, 10)))
                .isEqualTo(Instant.parse("2026-11-08T01:00:00Z"));
        // 시드 날이 바로 8일이면 그날 00:00 KST(10:00은 아직 오지 않았을 수 있다)
        assertThat(DemoPeriod.endingBefore(LocalDate.of(2026, 12, 8)).confirmedAt(YearMonth.of(2026, 11)))
                .isEqualTo(Instant.parse("2026-12-07T15:00:00Z"));
    }
}

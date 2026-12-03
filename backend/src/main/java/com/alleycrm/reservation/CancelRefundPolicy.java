package com.alleycrm.reservation;

import com.alleycrm.setting.SettingKey;
import com.alleycrm.setting.SettingService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 손님 취소 환불 규칙(D6, FR-RSV-06). 손님 취소 · 예약 변경 마감 판단 · 내 예약 안내가 같이 쓴다 */
@Component
class CancelRefundPolicy {

    private final JdbcTemplate jdbc;
    private final SettingService settings;

    CancelRefundPolicy(JdbcTemplate jdbc, SettingService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    /**
     * 지금 손님이 취소하면 돌려받을 예약금(D6 규칙). 마감이 지나 취소할 수 없으면 null.
     * 내 예약 목록(D13)이 '취소할 때 환불 금액' 안내에 같이 쓴다. 상태는 보지 않는다(부르는 쪽이 신청 · 확정만).
     */
    Integer customerCancelRefund(long storeId, Instant startAt, int depositAmount, Instant now) {
        if (!now.isAfter(startAt.minus(Duration.ofHours(24)))) {
            return depositAmount;
        }
        Map<String, Object> s = jdbc.queryForMap(
                "SELECT region_id, cancel_deadline_hours, late_cancel_refund_rate FROM store WHERE id = ?", storeId);
        Instant deadline = startAt.minus(Duration.ofHours(((Number) s.get("cancel_deadline_hours")).longValue()));
        if (!now.isBefore(deadline)) {
            return null;
        }
        BigDecimal rate = s.get("late_cancel_refund_rate") != null
                ? (BigDecimal) s.get("late_cancel_refund_rate")
                : settings.getDecimal(((Number) s.get("region_id")).longValue(),
                        SettingKey.LATE_CANCEL_REFUND_RATE);
        return rate.multiply(BigDecimal.valueOf(depositAmount))
                .setScale(0, RoundingMode.DOWN).intValueExact();
    }
}

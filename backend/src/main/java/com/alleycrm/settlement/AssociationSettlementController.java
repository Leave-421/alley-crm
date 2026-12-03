package com.alleycrm.settlement;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 상인회 월 정산 화면(D17, FR-STL-05, A-04). 권역은 로그인한 상인회 계정으로 정한다. 계산 · 확정은 {@link SettlementService}.
 */
@RestController
class AssociationSettlementController {

    private final JdbcTemplate jdbc;
    private final SettlementService settlements;

    AssociationSettlementController(JdbcTemplate jdbc, SettlementService settlements) {
        this.jdbc = jdbc;
        this.settlements = settlements;
    }

    @GetMapping("/api/v1/association/settlements/{month}")
    Map<String, Object> get(@PathVariable String month, Authentication auth) {
        return settlements.summary(regionOf(auth), month(month));
    }

    /**
     * 확정(FR-STL-05 #4): 그 달이 끝났고, 처리되지 않은 신고가 없어야 한다(#5, 11-25 (5)). 이미 확정이면 conflict.
     * 확정 뒤 그 달 요약을 돌려준다.
     */
    @PostMapping("/api/v1/association/settlements/{month}/confirm")
    Map<String, Object> confirm(@PathVariable String month, Authentication auth) {
        long regionId = regionOf(auth);
        String m = month(month);
        settlements.confirm(regionId, m);
        return settlements.summary(regionId, m);
    }

    private long regionOf(Authentication auth) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT role, region_id FROM account WHERE login_id = ?", auth.getName());
        if (rows.isEmpty()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
        Map<String, Object> a = rows.get(0);
        if (!"association".equals(a.get("role")) || a.get("region_id") == null) {
            throw new ApiException(ErrorCode.FORBIDDEN_ROLE);
        }
        return ((Number) a.get("region_id")).longValue();
    }

    private static String month(String value) {
        try {
            return YearMonth.parse(value).toString();
        } catch (DateTimeParseException e) {
            throw new ApiException(ErrorCode.INVALID);
        }
    }
}

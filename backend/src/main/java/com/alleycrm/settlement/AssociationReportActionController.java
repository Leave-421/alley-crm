package com.alleycrm.settlement;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** 상인회 대리 처리(D25, A-11). 본문 없음 — 금액은 판정 때 남긴 인정 금액 */
@RestController
class AssociationReportActionController {

    private final ReportActionService actions;
    private final JdbcTemplate jdbc;

    AssociationReportActionController(ReportActionService actions, JdbcTemplate jdbc) {
        this.actions = actions;
        this.jdbc = jdbc;
    }

    @PostMapping("/api/v1/association/visit-reports/{reportId}/action")
    ReportActionService.Result act(@PathVariable String reportId, Authentication auth) {
        long region = regionOf(auth);
        if (!reportId.matches("[0-9]{1,18}")) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return actions.act(region, Long.parseLong(reportId));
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
}

package com.alleycrm.analytics;

import com.alleycrm.account.AccountPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 사장님 예약 · 취소 분석(O-14). 가게는 세션 계정에서만 정한다. */
@RestController
class ReservationStatsController {

    private final ReservationStatsService service;

    ReservationStatsController(ReservationStatsService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/owner/reservation-stats")
    ReservationStatsService.Stats stats(@RequestParam(required = false) String period,
            @AuthenticationPrincipal AccountPrincipal me) {
        return service.stats(me, period);
    }
}

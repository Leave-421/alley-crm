package com.alleycrm.store;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.store.StoreClosureService.ClosurePreviewRequest;
import com.alleycrm.store.StoreClosureService.ClosurePreviewResponse;
import com.alleycrm.store.StoreClosureService.ClosureStatusResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 사장님 휴업 일정 · 공지 API(C26 #490, 12-04 최종 계약 1-5). 쓰기(POST · PUT · DELETE)는 전역 CSRF 검사를 받는다. */
@RestController
class OwnerClosureController {

    private final StoreClosureService closures;

    OwnerClosureController(StoreClosureService closures) {
        this.closures = closures;
    }

    @GetMapping("/api/v1/owner/store/closure")
    ClosureStatusResponse get(@AuthenticationPrincipal AccountPrincipal me) {
        return closures.get(me);
    }

    @PostMapping("/api/v1/owner/store/closure/preview")
    ClosurePreviewResponse preview(@AuthenticationPrincipal AccountPrincipal me, @RequestBody ClosurePreviewRequest body) {
        return closures.preview(me, body);
    }
}

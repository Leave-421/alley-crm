package com.alleycrm.coupon.controller;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.coupon.domain.CouponIssuer;
import com.alleycrm.coupon.domain.CouponStatus;
import com.alleycrm.coupon.dto.MyCouponsResponse;
import com.alleycrm.coupon.service.MyCouponService;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원 쿠폰 목록(E24 #403, CONTRACTS_API 「회원 쿠폰 목록」). 회원은 로그인한 계정으로만 정하고 손님 ID를 받지 않는다.
 */
@RestController
class MyCouponController {

    private final MyCouponService service;

    MyCouponController(MyCouponService service) {
        this.service = service;
    }

    /**
     * 회원 손님만. 비로그인 401, 그 밖의 역할 403(비회원 제한 세션은 보안 설정에서 403). {@code status} · {@code issuerKind}는
     * 쉼표로 여러 값을 줄 수 있고, 모르는 값 · 빈 값이면 400.
     */
    @GetMapping("/api/v1/coupons/mine")
    ResponseEntity<MyCouponsResponse> mine(@AuthenticationPrincipal AccountPrincipal me,
            @RequestParam(required = false) String status, @RequestParam(required = false) String issuerKind) {
        if (me == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
        me.requireRole(AccountRole.CUSTOMER);
        Set<CouponStatus> statuses = parse(status, CouponStatus.class, CouponStatus::fromCode);
        Set<CouponIssuer> issuerKinds = parse(issuerKind, CouponIssuer.class, CouponIssuer::fromCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.list(me.id(), statuses, issuerKinds));
    }

    /** 없으면 빈 집합(필터 없음). 쉼표로 나눈 값 중 하나라도 모르는 값이거나 비었으면 400. */
    private static <E extends Enum<E>> Set<E> parse(String raw, Class<E> type, Function<String, Optional<E>> fromCode) {
        Set<E> values = EnumSet.noneOf(type);
        if (raw == null) {
            return values;
        }
        for (String code : Arrays.asList(raw.split(",", -1))) {
            values.add(fromCode.apply(code.strip()).orElseThrow(() -> new ApiException(ErrorCode.INVALID)));
        }
        return values;
    }
}

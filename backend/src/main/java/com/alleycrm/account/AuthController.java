package com.alleycrm.account;

import com.alleycrm.customer.CustomerService;
import com.alleycrm.recommend.visitor.VisitorService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.authentication.logout.CookieClearingLogoutHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 회원가입 · 로그인 · 로그아웃 · 내 계정. 계약: CONTRACTS_API 1절 (C2). */
@RestController
class AuthController {

    /** 서블릿 세션 쿠키 이름(application.yml에서 바꾸지 않음) */
    private static final String SESSION_COOKIE = "JSESSIONID";

    private final AccountService accountService;
    private final CustomerService customerService;
    private final VisitorService visitors;

    AuthController(AccountService accountService, CustomerService customerService, VisitorService visitors) {
        this.accountService = accountService;
        this.customerService = customerService;
        this.visitors = visitors;
    }

    @PostMapping("/api/v1/auth/signup")
    @ResponseStatus(HttpStatus.CREATED)
    AccountResponse signup(@Valid @RequestBody SignupRequest body) {
        return AccountResponse.from(accountService.signupCustomer(
                body.loginId(), body.password(), body.name(), body.gender(), body.ageGroup()));
    }

    @PostMapping("/api/v1/auth/login")
    AccountResponse login(@Valid @RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
        AccountPrincipal me = accountService.authenticate(body.loginId(), body.password());
        SessionStarter.start(me, me.role(), request, response);
        // 로그인 전 이 브라우저의 탐색 기록을 회원 손님에 잇는다(3.3 「방문자를 손님에 잇기」, FR-CRS-07 #2). 사장님 · 상인회는 손님이 없다
        if (AccountRole.CUSTOMER.equals(me.role())) {
            customerService.findMemberCustomerId(me.id()).ifPresent(visitors::linkCurrentBrowser);
        }
        return AccountResponse.from(me);
    }

    @PostMapping("/api/v1/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        new SecurityContextLogoutHandler().logout(request, response, authentication);
        // 무효화된 세션 ID가 브라우저에 남지 않게 쿠키도 만료시킨다(#435)
        new CookieClearingLogoutHandler(SESSION_COOKIE).logout(request, response, authentication);
        visitors.forgetCurrentBrowser(); // 이후 탐색은 새 익명 방문자로(3.3)
    }

    @GetMapping("/api/v1/auth/me")
    AccountResponse me(@AuthenticationPrincipal AccountPrincipal me) {
        return AccountResponse.from(me);
    }

    @GetMapping("/api/v1/auth/me/profile")
    ProfileResponse profile(@AuthenticationPrincipal AccountPrincipal me) {
        me.requireRole(AccountRole.CUSTOMER);
        return ProfileResponse.of(me, customerService.memberInfo(me.id()));
    }

    @PutMapping("/api/v1/auth/me/profile")
    ProfileResponse updateProfile(@AuthenticationPrincipal AccountPrincipal me, @Valid @RequestBody ProfileRequest body) {
        me.requireRole(AccountRole.CUSTOMER);
        return ProfileResponse.of(me, customerService.updateMemberInfo(me.id(), body.name(), body.gender(), body.ageGroup()));
    }
}

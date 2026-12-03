package com.alleycrm.config;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.store.StoreService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * F7: 사장님 기능에 공통 참여 상태 검증을 적용한다. 인증·CSRF는 SecurityConfig가 먼저 처리하고,
 * 가게 소유권·개별 업무 조건은 기존 Controller/Service에서 계속 검사한다.
 * 가입 상태·재신청·계정·알림함은 계약상 공용 경로이므로 여기서 제한하지 않는다.
 */
@Configuration
public class OwnerAccessConfig implements WebMvcConfigurer {
    private final AccountService accounts;
    private final StoreService stores;

    OwnerAccessConfig(AccountService accounts, StoreService stores) {
        this.accounts = accounts;
        this.stores = stores;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(guard(true)).addPathPatterns(
                "/api/v1/owner/**", "/api/v1/coupon-events", "/api/v1/coupon-events/**");
        // 같은 지갑 API를 쓰는 손님·상인회는 기존 계약을 유지한다.
        registry.addInterceptor(guard(false)).addPathPatterns("/api/v1/wallets/me", "/api/v1/wallets/me/**");
    }

    private HandlerInterceptor guard(boolean ownerOnly) {
        return new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (!(handler instanceof HandlerMethod)) return true;
                Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
                if (authentication == null || !authentication.isAuthenticated()) {
                    throw new ApiException(ErrorCode.UNAUTHORIZED);
                }
                // 로그인한 뒤 상태가 바뀌어도 다음 요청부터 반영한다. 기존 Authentication 기반 API도 함께 보호한다.
                AccountPrincipal me = accounts.getByLoginId(authentication.getName());
                if (ownerOnly || AccountRole.OWNER.equals(me.role())) {
                    stores.requireApprovedOwnStore(me);
                }
                return true;
            }
        };
    }
}

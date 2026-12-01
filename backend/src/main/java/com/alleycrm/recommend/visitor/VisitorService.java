package com.alleycrm.recommend.visitor;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.customer.CustomerService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 익명 방문자(FR-CRS-07, CONTRACTS_API 3.3). 로그인 전 탐색 기록은 브라우저의 방문자 ID로 남기고,
 * 같은 브라우저에서 로그인하거나 예약을 하면 그 손님에 잇는다. 다른 기기는 잇지 않는다.
 *
 * <p>쿠키는 이 서비스가 현재 HTTP 요청 · 응답에서 직접 읽고 쓴다. 부르는 쪽(C2 로그인 · 로그아웃,
 * C4 신청 단계 20, 탐색 기록)은 손님 ID만 넘긴다.
 */
@Service
public class VisitorService {

    private static final String ISSUED_IN_THIS_REQUEST = VisitorService.class.getName() + ".issuedAnonId";

    private final VisitorRepository visitors;
    private final VisitorCookie cookie;
    private final CustomerService customers;
    private final Clock clock;

    public VisitorService(VisitorRepository visitors, VisitorCookie cookie, CustomerService customers, Clock clock) {
        this.visitors = visitors;
        this.cookie = cookie;
        this.customers = customers;
        this.clock = clock;
    }

    /**
     * 이 브라우저의 방문자 ID(표 visitor의 id). 쿠키가 없거나 서버에 없는 ID면 새 방문자를 만들고
     * 응답에 쿠키를 싣는다. 탐색 기록을 남길 때 부른다.
     *
     * <p>새로 만들 때 이 요청이 로그인한 회원 손님이면 그 손님에 이어서 만든다. 쿠키 없이 로그인하면(새 브라우저 · 로그아웃 뒤 다시
     * 로그인) 로그인 때 이을 방문자가 없어, 이렇게 하지 않으면 로그인한 뒤의 탐색이 다음 로그인 · 예약 때까지 익명으로 남는다.
     * 회원은 인증된 세션에서만 정하고 요청 값으로 받지 않는다. 비회원 제한 세션 · 사장님 · 상인회는 잇지 않는다(비회원은 예약 신청 때 잇는다).
     * 이미 있는 방문자의 연결은 여기서 바꾸지 않는다(로그인 · 예약 신청이 정한다).
     */
    @Transactional
    public long currentVisitorId() {
        ServletRequestAttributes http = currentHttp();
        Optional<VisitorRepository.Visitor> known = currentAnonId(http).flatMap(visitors::findByAnonId);
        if (known.isPresent()) {
            return known.get().id();
        }
        return issue(http, loggedInMemberCustomerId().orElse(null));
    }

    /** 이 요청의 인증된 세션이 회원 손님이면 그 손님 ID. */
    private Optional<Long> loggedInMemberCustomerId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AccountPrincipal me && AccountRole.CUSTOMER.equals(me.role())) {
            return customers.findMemberCustomerId(me.id());
        }
        return Optional.empty();
    }

    /**
     * 이 브라우저의 방문자 ID. 쿠키가 없거나 서버에 없는 ID면 비어 있고, 새로 발급하지 않는다.
     * 기록을 남기지 않고 "이 브라우저의 것인지"만 확인할 때 부른다(쿠폰 다운로드의 노출 확인, 3.4).
     */
    @Transactional(readOnly = true)
    public Optional<Long> knownCurrentVisitorId() {
        return currentAnonId(currentHttp()).flatMap(visitors::findByAnonId).map(VisitorRepository.Visitor::id);
    }

    /**
     * 이 브라우저의 방문자를 손님에 잇는다(로그인 성공 · 예약 신청 뒤).
     * 쿠키가 없거나 모르는 ID면 이을 기록이 없으니 아무것도 하지 않는다.
     * 다른 손님에 이미 이어진 방문자면 기존 연결은 두고 새 방문자 ID를 발급해 이 손님에 잇는다.
     */
    @Transactional
    public void linkCurrentBrowser(long customerId) {
        ServletRequestAttributes http = currentHttp();
        Optional<UUID> anonId = currentAnonId(http);
        if (anonId.isEmpty()) {
            return;
        }
        Optional<VisitorRepository.Visitor> visitor = visitors.findByAnonId(anonId.get());
        if (visitor.isEmpty()) {
            return;
        }
        Long linkedTo = visitor.get().customerId();
        if (linkedTo == null) {
            if (visitors.linkIfUnlinked(visitor.get().id(), customerId, now()) == 1) {
                return;
            }
            // 동시에 다른 요청이 먼저 이었다. 누구에게 이어졌는지 다시 본다.
            linkedTo = visitors.findByAnonId(anonId.get()).map(VisitorRepository.Visitor::customerId).orElse(null);
        }
        if (linkedTo != null && linkedTo == customerId) {
            return;
        }
        issue(http, customerId);
    }

    /** 이 브라우저의 방문자 쿠키를 지운다(로그아웃). 다음 탐색은 새 익명 방문자로 기록된다. */
    public void forgetCurrentBrowser() {
        cookie.clear(currentHttp().getResponse());
    }

    /**
     * 새 방문자를 만들고 응답에 쿠키를 싣는다. 같은 요청 안에서 다시 부르면 이 방문자를 쓰도록 요청 속성에도 둔다
     * (브라우저는 다음 요청부터 새 쿠키를 보낸다).
     */
    private long issue(ServletRequestAttributes http, Long customerId) {
        UUID anonId = UUID.randomUUID();
        long id = visitors.insert(anonId, customerId, customerId == null ? null : now());
        cookie.write(http.getResponse(), anonId);
        http.getRequest().setAttribute(ISSUED_IN_THIS_REQUEST, anonId);
        return id;
    }

    /** 이 요청에서 발급한 방문자가 있으면 그것, 없으면 쿠키의 방문자. */
    private Optional<UUID> currentAnonId(ServletRequestAttributes http) {
        if (http.getRequest().getAttribute(ISSUED_IN_THIS_REQUEST) instanceof UUID issued) {
            return Optional.of(issued);
        }
        return cookie.read(http.getRequest());
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private static ServletRequestAttributes currentHttp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes http)
                || http.getResponse() == null) {
            throw new IllegalStateException("방문자 쿠키는 HTTP 요청 안에서만 다룰 수 있습니다.");
        }
        return http;
    }
}

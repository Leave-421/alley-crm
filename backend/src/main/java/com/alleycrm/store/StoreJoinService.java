package com.alleycrm.store;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.coupon.service.CouponStatusService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 가게 가입 신청 · 재신청 · 상인회 승인 · 거절(FR-STO-01, FR-AUTH-04), 탈퇴 신청 · 처리(FR-STO-03). */
@Service
public class StoreJoinService {

    private final StoreRepository stores;
    private final AccountService accountService;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final CouponStatusService coupons;
    private final Clock clock;

    StoreJoinService(StoreRepository stores, AccountService accountService, JdbcTemplate jdbc,
            ApplicationEventPublisher events, CouponStatusService coupons, Clock clock) {
        this.stores = stores;
        this.accountService = accountService;
        this.jdbc = jdbc;
        this.events = events;
        this.coupons = coupons;
        this.clock = clock;
    }

    /** 가게(requested)와 사장님 계정을 한 트랜잭션에서 만든다. 아이디가 겹치면 가게도 남지 않는다. */
    @Transactional
    public Store apply(long regionId, StoreJoinInfo info, String loginId, String rawPassword) {
        info.check();
        Integer regions = jdbc.queryForObject("SELECT COUNT(*) FROM region WHERE id = ?", Integer.class, regionId);
        if (regions == null || regions == 0) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        Store store = stores.saveAndFlush(Store.requested(regionId, info));
        accountService.createOwner(store.getId(), loginId, rawPassword);
        return store;
    }

    /** 사장님 본인 가게의 가입 상태(승인 전 · 거절 포함) */
    @Transactional(readOnly = true)
    public Store mine(AccountPrincipal me) {
        me.requireRole(AccountRole.OWNER);
        return stores.findById(me.storeId()).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    /** 거절된 가입만 고친 정보로 다시 신청한다. 받아들일지는 상인회가 정한다. */
    @Transactional
    public Store reapply(AccountPrincipal me, StoreJoinInfo info) {
        info.check();
        Store store = mine(me);
        if (!StoreJoinStatus.REJECTED.equals(store.getJoinStatus())) {
            throw new ApiException(ErrorCode.CONFLICT, "거절된 가입만 다시 신청할 수 있습니다.");
        }
        store.reapply(info);
        return store;
    }

    /** 상인회: 자기 권역의 가입 목록, 오래된 신청부터 */
    @Transactional(readOnly = true)
    public Page<Store> list(AccountPrincipal me, String status, int page, int size) {
        me.requireRole(AccountRole.ASSOCIATION);
        return stores.findByRegionIdAndJoinStatusOrderByIdAsc(me.regionId(), status, PageRequest.of(page, size));
    }

    /** 상인회: 자기 권역의 신청 중인 가입을 승인 · 거절. 다른 권역 가게는 404. */
    @Transactional
    public Store decide(AccountPrincipal me, long storeId, boolean approve) {
        me.requireRole(AccountRole.ASSOCIATION);
        Store store = stores.findById(storeId)
                .filter(s -> s.getRegionId().equals(me.regionId()))
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!StoreJoinStatus.REQUESTED.equals(store.getJoinStatus())) {
            throw new ApiException(ErrorCode.CONFLICT, "신청 상태인 가입만 승인 · 거절할 수 있습니다.");
        }
        store.decide(approve ? StoreJoinStatus.APPROVED : StoreJoinStatus.REJECTED);
        events.publishEvent(new StoreJoinDecidedEvent(store.getId(), store.getJoinStatus()));
        return store;
    }

    /**
     * 사장님: 탈퇴 신청. 승인된 가게만. 남은 예약 · 정산은 최종 처리에서만 본다(#401). 상인회가 처리하기 전까지
     * 사장님 기능과 기존 예약은 그대로이고, 새 예약 · 예약 변경(D25) · 추천 · 새 쿠폰 발급(E)은 받지 않는다.
     */
    @Transactional
    public Store requestWithdrawal(AccountPrincipal me) {
        Store store = mine(me);
        if (!StoreJoinStatus.APPROVED.equals(store.getJoinStatus())) {
            throw new ApiException(ErrorCode.CONFLICT, "승인된 가게만 탈퇴를 신청할 수 있습니다.");
        }
        store.requestWithdrawal(Instant.now(clock));
        return store;
    }

    /**
     * 상인회: 자기 권역의 탈퇴 신청을 처리한다. 남은 신청 · 확정 예약이 없고 예약이 있는 모든 달의 정산이 확정돼야 한다
     * (FR-STO-03 #1, 11-30 #329). 그래야 탈퇴 뒤에 신고 · 정정 · 늦은 방문이 생기지 않는다. 같은 트랜잭션에서
     * 그 가게 미사용 쿠폰을 적용 취소한다(FR-CPN-07 #4). 다른 권역 가게는 404.
     */
    @Transactional
    public Store withdraw(AccountPrincipal me, long storeId) {
        me.requireRole(AccountRole.ASSOCIATION);
        Store store = stores.findById(storeId)
                .filter(s -> s.getRegionId().equals(me.regionId()))
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!StoreJoinStatus.WITHDRAW_REQUESTED.equals(store.getJoinStatus())) {
            throw new ApiException(ErrorCode.CONFLICT, "탈퇴 신청 중인 가게만 탈퇴 처리할 수 있습니다.");
        }
        Withdrawal w = withdrawal(store);
        if (w.openReservationCount() > 0) {
            throw new ApiException(ErrorCode.CONFLICT, "끝나지 않은 신청 · 확정 예약이 있습니다.");
        }
        if (w.items().stream().anyMatch(m -> !m.confirmed())) {
            throw new ApiException(ErrorCode.CONFLICT, "정산이 확정되지 않은 달이 있습니다.");
        }
        store.withdraw(Instant.now(clock));
        coupons.cancelUnusedForStore(store.getId());
        return store;
    }

    /** 사장님: 내 가게의 남은 예약 수와 예약이 있는 달별 수수료 · 확정 여부(O-16) */
    @Transactional(readOnly = true)
    public Withdrawal myWithdrawal(AccountPrincipal me) {
        return withdrawal(mine(me));
    }

    /** 상인회: 자기 권역 가게의 남은 예약 수와 달별 수수료 · 확정 여부(A-09). 다른 권역 가게는 404 */
    @Transactional(readOnly = true)
    public Withdrawal withdrawal(AccountPrincipal me, long storeId) {
        me.requireRole(AccountRole.ASSOCIATION);
        Store store = stores.findById(storeId)
                .filter(s -> s.getRegionId().equals(me.regionId()))
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        return withdrawal(store);
    }

    /**
     * 최종 탈퇴 조건 두 가지: 남은 신청 · 확정 예약 수, 그 가게 예약이 있는 달(+ 수수료 달)마다 수수료 합계(정정 차액 포함,
     * 월 정산과 같은 금액, 없으면 0)와 그 권역 정산 확정 여부. 달 순.
     */
    private Withdrawal withdrawal(Store store) {
        Integer open = jdbc.queryForObject(
                "SELECT COUNT(*) FROM reservation WHERE store_id = ? AND status IN ('requested', 'confirmed')",
                Integer.class, store.getId());
        List<MonthFee> months = jdbc.query("""
                SELECT m.month,
                       COALESCE((SELECT SUM(f.fee_amount + COALESCE((SELECT SUM(x.fee_difference) FROM visit_amount_correction x
                                                                    WHERE x.reservation_id = f.reservation_id), 0))
                                 FROM referral_fee f
                                 WHERE f.receiving_store_id = ? AND f.settlement_month = m.month), 0) AS fee,
                       EXISTS (SELECT 1 FROM settlement s
                               WHERE s.region_id = ? AND s.month = m.month AND s.status = 'confirmed') AS confirmed
                FROM (SELECT\s""" + RESERVATION_MONTH + """
                       AS month FROM reservation r WHERE r.store_id = ?
                      UNION
                      SELECT f.settlement_month FROM referral_fee f WHERE f.receiving_store_id = ?) m
                ORDER BY m.month
                """, (rs, i) -> new MonthFee(rs.getString("month"), rs.getLong("fee"), rs.getBoolean("confirmed")),
                store.getId(), store.getRegionId(), store.getId(), store.getId());
        return new Withdrawal(open == null ? 0 : open, months);
    }

    /** 예약의 귀속 달(운영 시간대). shortcut: 예약 시작 달, D #427(settlement_month) 머지 뒤 공용 식으로 바꾼다 */
    private static final String RESERVATION_MONTH = "DATE_FORMAT(DATE_ADD(r.start_at, INTERVAL 9 HOUR), '%Y-%m')";

    public record Withdrawal(int openReservationCount, List<MonthFee> items) {
    }

    public record MonthFee(String month, long fee, boolean confirmed) {
    }
}

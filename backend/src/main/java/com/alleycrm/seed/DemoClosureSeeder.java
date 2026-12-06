package com.alleycrm.seed;

import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.coupon.service.CouponApplyService;
import com.alleycrm.reservation.ClosureCancelResult;
import com.alleycrm.reservation.ClosureRange;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.store.StoreClosureService;
import com.alleycrm.store.StoreClosureService.ClosurePreviewRequest;
import com.alleycrm.store.StoreClosureService.ClosurePutRequest;
import com.alleycrm.store.StoreClosureService.ClosureWriteResponse;
import com.alleycrm.store.StoreService;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 휴업 · 운영 중단 시연 사례(E30 #496 최종 시드, 12-04 최종 계약 7장 「최종 시드 사례」 · C26 #490 · D30 #491 · E28 #492 · E32 #534).
 * 다른 시드를 모두 넣은 뒤 <b>실제 서비스 경로</b>(휴업 PUT · resume, 상태 API, 쿠폰 적용)로 만든다. 그래서 휴업 취소 · 전액 환불 ·
 * 쿠폰 되돌림 · 비영업 구간 · 손님 알림이 운영과 같은 규칙으로 남는다.
 * <p>
 * 가게 배정(기존 시연과 겹치지 않게 고름 — S01 demoowner는 휴업 관리 시연용으로 정상 영업, S05 · S08 쿠폰 행사와 대표 메뉴 사진 가게 S13은 그대로 쓴다):
 * <ul>
 *   <li>S12 휴업 예정: 오늘 + 3 ~ + 5일, 공지 있음. 쿠폰 행사 C4는 시작 전까지 발급된다</li>
 *   <li>S13 유한 휴업 중: 오늘 ~ + 2일. 사진 메뉴 + 휴업 공지 + 종료 다음 날부터 예약 가능(reservable)</li>
 *   <li>S11 무기한 휴업: 오늘부터. 예약 가능 기간(7일)보다 먼 장기 확정 예약(+ 20일, 예약금 납부)을 휴업 취소 · 전액 환불</li>
 *   <li>재개 지연: 어제 하루 휴업 일정이 지났는데 재개하지 않은 가게({@link #OVERDUE_CANDIDATES} 순서로 어제 · 오늘 지난 예약이 없는 첫 가게)</li>
 *   <li>S14 운영 중단: 상태 API로 전환. 예약에 이어지지 않은 미사용 가게 쿠폰은 적용 취소, 확정 예약에 적용된 쿠폰은 그대로</li>
 *   <li>S15 직접 영업 재개: 오늘 ~ + 1일 휴업으로 예약(가게 쿠폰 적용 · 예약금 납부)이 휴업 취소 · 환불되고 쿠폰이 되돌아온 뒤 재개,
 *       같은 쿠폰을 + 3일 새 예약에 다시 적용(적용 이력 2건)</li>
 * </ul>
 * 사례 손님은 시연 손님 계정({@code democustomer})이 있으면 그 계정, 없으면 첫 시연 회원이다. 다른 가게에는 사장님 계정이 없으므로,
 * 휴업 · 상태 쓰기는 그 가게 사장님 권한의 시드 전용 주체로 부른다(계정 행을 만들지 않는다).
 */
@Component
class DemoClosureSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoClosureSeeder.class);

    static final String SCHEDULED = "S12";
    static final String ACTIVE = "S13";
    static final String INDEFINITE = "S11";
    /**
     * 재개 지연 후보. 어제 00:00부터 지금까지 지난 예약이 있으면 휴업 구간과 이력이 어긋나 건너뛴다.
     * 시드의 지난 기록은 요일마다 같은 꼴이라 S10 · S09 · S06만으로는 일 · 월요일에 시드하면 모두 예약이 있어 사례가 빠졌다
     * (어제가 토 · 일). 그래서 일요일 휴무인 S02 · S03, 월요일 휴무인 S04, 휴무 없는 S07을 뒤에 더한다. 앞 세 곳의 순서는 그대로라
     * 화 ~ 토 시드의 결과는 바뀌지 않는다. S01(demoowner 정상 영업), 쿠폰 행사 가게 S05 · S08, 다른 휴업 사례 S11 ~ S15는 넣지 않는다.
     */
    static final List<String> OVERDUE_CANDIDATES = List.of("S10", "S09", "S06", "S02", "S03", "S04", "S07");
    static final String CLOSED = "S14";
    static final String RESUMED = "S15";
    static final int DEPOSIT = 20_000;
    private static final LocalTime NOON = LocalTime.of(12, 0);

    private final StoreClosureService closures;
    private final StoreService stores;
    private final ReservationStateService reservations;
    private final CouponApplyService couponApply;
    private final WalletService wallets;
    private final JdbcTemplate jdbc;
    private int reservationSeq;
    private int policies;
    private int couponCount;
    private int canceledCount;
    private long refundTotal;
    private Instant now;

    DemoClosureSeeder(StoreClosureService closures, StoreService stores, ReservationStateService reservations,
            CouponApplyService couponApply, WalletService wallets, JdbcTemplate jdbc) {
        this.closures = closures;
        this.stores = stores;
        this.reservations = reservations;
        this.couponApply = couponApply;
        this.wallets = wallets;
        this.jdbc = jdbc;
    }

    /**
     * @param cases 사례 이름 → 가게 코드(못 만든 사례는 빠진다)
     * @param reservationsAdded 이 사례들이 새로 넣은 예약 수(그중 일부는 곧바로 휴업 취소된다)
     * @param couponPolicies 새로 넣은 가게 쿠폰 행사 수 · @param coupons 새로 넣은 쿠폰 수
     * @param canceled 휴업으로 취소된 예약 수(재개 지연 포함) · @param refunded 실제 환불 합
     */
    record Result(Map<String, String> cases, int reservationsAdded, int couponPolicies, int coupons, int canceled, long refunded,
            int closedCouponsCanceled, String overdueStore) {
    }

    Result insert(RegionStoreSeeder.Result regionStores, Instant now) {
        this.now = now;
        reservationSeq = 0;
        policies = 0;
        couponCount = 0;
        canceledCount = 0;
        refundTotal = 0;
        Map<String, Long> ids = regionStores.storeIdsByCode();
        long regionId = regionStores.regionId();
        LocalDate today = LocalDate.ofInstant(now, ServiceTime.ZONE);
        Map<String, String> cases = new LinkedHashMap<>();
        List<ClosureWriteResponse> written = new ArrayList<>();
        Optional<Long> customer = demoCustomer();

        if (ids.containsKey(SCHEDULED)) {
            written.add(put(ids.get(SCHEDULED), regionId, today.plusDays(3), today.plusDays(5), "내부 공사로 사흘 쉬어요. 12시부터 다시 열어요."));
            cases.put("휴업 예정", SCHEDULED);
        }
        if (ids.containsKey(ACTIVE)) {
            written.add(put(ids.get(ACTIVE), regionId, today, today.plusDays(2), "재료 준비로 잠시 쉬어요.\n예약은 종료 예정일 다음 날부터 받아요."));
            cases.put("유한 휴업 중", ACTIVE);
        }
        if (ids.containsKey(INDEFINITE)) {
            long store = ids.get(INDEFINITE);
            customer.ifPresent(c -> paidReservation(store, c, today.plusDays(20), DEPOSIT)); // 예전 30일 설정으로 받은 장기 예약
            written.add(put(store, regionId, today, null, "재정비 후 다시 열어요. 다시 여는 날은 공지할게요."));
            cases.put("무기한 휴업", INDEFINITE);
        }
        String overdue = overdue(ids, regionId, today, now);
        if (overdue != null) {
            cases.put("재개 지연", overdue);
        }
        int closedCanceled = 0;
        if (ids.containsKey(CLOSED)) {
            closedCanceled = closed(ids.get(CLOSED), regionId, today, customer);
            cases.put("운영 중단", CLOSED);
        }
        if (ids.containsKey(RESUMED) && customer.isPresent()) {
            written.add(resumedWithCouponReuse(ids.get(RESUMED), regionId, today, customer.get()));
            cases.put("직접 영업 재개 · 쿠폰 되돌림 후 재적용", RESUMED);
        }
        canceledCount += written.stream().mapToInt(ClosureWriteResponse::canceledCount).sum();
        refundTotal += written.stream().mapToLong(ClosureWriteResponse::totalRefund).sum();
        return new Result(cases, reservationSeq, policies, couponCount, canceledCount, refundTotal, closedCanceled, overdue);
    }

    /** 휴업 PUT: 미리보기 버전으로 저장(취소 · 환불 · 쿠폰 되돌림 · 구간까지 운영과 같은 경로) */
    private ClosureWriteResponse put(long storeId, long regionId, LocalDate start, LocalDate end, String notice) {
        AccountPrincipal owner = ownerOf(storeId, regionId);
        String version = closures.preview(owner, new ClosurePreviewRequest(start.toString(), end == null ? null : end.toString()))
                .targetsVersion();
        return closures.put(owner, new ClosurePutRequest(start.toString(), end == null ? null : end.toString(), notice, version));
    }

    /**
     * 재개 지연: 종료 예정일이 어제로 지났는데 직접 재개하지 않은 가게. 지난 날짜로는 API로 일정을 만들 수 없으므로(과거 시작일 400)
     * "어제 휴업을 저장하고 그대로 둔" 상태를 직접 만든다: 일정 [어제, 어제] · 어제 00:00부터 열린 휴업 구간, 그리고 그때 저장했으면 취소됐을
     * 오늘 이후 확정 예약을 D30 공통 취소로 처리한다. 어제 · 오늘 지난 예약이 있는 가게는 이력과 어긋나므로 고르지 않는다.
     */
    private String overdue(Map<String, Long> ids, long regionId, LocalDate today, Instant now) {
        LocalDate yesterday = today.minusDays(1);
        Instant from = yesterday.atStartOfDay(ServiceTime.ZONE).toInstant();
        for (String code : OVERDUE_CANDIDATES) {
            Long storeId = ids.get(code);
            if (storeId == null) {
                continue;
            }
            Integer past = jdbc.queryForObject("SELECT COUNT(*) FROM reservation WHERE store_id = ? AND start_at >= ? AND start_at < ?",
                    Integer.class, storeId, utc(from), utc(now));
            if (past != null && past > 0) {
                continue;
            }
            ClosureCancelResult canceled = reservations.cancelForClosure(storeId, List.of(new ClosureRange(today, null)));
            canceledCount += canceled.reservationIds().size();
            refundTotal += canceled.totalRefund();
            jdbc.update("""
                    UPDATE store SET closure_start_date = ?, closure_expected_end_date = ?, closure_notice = ?,
                                     closure_version = closure_version + 1
                    WHERE id = ?
                    """, java.sql.Date.valueOf(yesterday), java.sql.Date.valueOf(yesterday), "하루만 쉬어 갈게요.", storeId);
            jdbc.update("INSERT INTO store_closure_period (store_id, type, start_at) VALUES (?, 'paused', ?)", storeId, utc(from));
            return code;
        }
        log.warn("[seed] 재개 지연 사례를 건너뜁니다: 후보 {} 모두 어제 · 오늘 지난 예약이 있습니다.", OVERDUE_CANDIDATES);
        return null;
    }

    /**
     * 운영 중단: 가게 쿠폰 행사 하나를 두고 미사용 쿠폰(예약에 이어지지 않음) 2장 + 확정 예약에 적용된 쿠폰 1장을 만든 뒤 상태 API로 전환한다.
     * 쿠폰 쪽 리스너가 미사용 쿠폰만 적용 취소하고 적용된 쿠폰은 보호한다(E28). 그 예약은 운영 중단 규칙대로 남는다.
     *
     * @return 운영 중단으로 적용 취소된 쿠폰 수
     */
    private int closed(long storeId, long regionId, LocalDate today, Optional<Long> customer) {
        List<Long> members = members(3);
        if (members.isEmpty()) {
            stores.changeStatus(ownerOf(storeId, regionId), "closed", true);
            return 0;
        }
        long policy = storePolicy(storeId, today);
        List<Long> unused = new ArrayList<>();
        unused.add(coupon(customer.orElse(members.get(0)), policy, storeId, today));
        if (members.size() > 1) {
            unused.add(coupon(members.get(1), policy, storeId, today));
        }
        long holder = members.get(members.size() - 1);
        long applied = coupon(holder, policy, storeId, today);
        long reservation = paidReservation(storeId, holder, today.plusDays(2), 0);
        couponApply.applyToReservation(holder, applied, reservation);

        stores.changeStatus(ownerOf(storeId, regionId), "closed", true);
        return jdbc.queryForObject("SELECT COUNT(*) FROM coupon WHERE coupon_policy_id = ? AND status = 'apply_canceled'",
                Integer.class, policy);
    }

    /**
     * 직접 영업 재개 + 쿠폰 되돌림 후 재적용: 시연 손님의 확정 예약(+ 1일, 예약금 납부, 가게 쿠폰 적용)이 오늘 ~ + 1일 휴업으로 취소 · 전액 환불되고
     * 쿠폰이 같은 쿠폰으로 돌아온다(#541). 가게를 바로 재개하고, 그 쿠폰을 + 3일 새 확정 예약에 다시 적용한다(적용 이력 2건, 지표 applied 1).
     */
    private ClosureWriteResponse resumedWithCouponReuse(long storeId, long regionId, LocalDate today, long customer) {
        long policy = storePolicy(storeId, today);
        long coupon = coupon(customer, policy, storeId, today);
        long first = paidReservation(storeId, customer, today.plusDays(1), DEPOSIT / 2);
        couponApply.applyToReservation(customer, coupon, first);

        ClosureWriteResponse closure = put(storeId, regionId, today, today.plusDays(1), "오늘 내일 쉬어요.");
        closures.resume(ownerOf(storeId, regionId));

        long again = paidReservation(storeId, customer, today.plusDays(3), 0);
        couponApply.applyToReservation(customer, coupon, again);
        return closure;
    }

    /** 시드 전용 사장님 주체(계정 행 없음). 휴업 · 상태 서비스의 승인된 자기 가게 확인을 그대로 통과한다 */
    private static AccountPrincipal ownerOf(long storeId, long regionId) {
        return new AccountPrincipal(0L, "seed-owner-" + storeId, AccountRole.OWNER, storeId, regionId);
    }

    private Optional<Long> demoCustomer() {
        List<Long> demo = jdbc.queryForList("""
                SELECT c.id FROM customer c JOIN account a ON a.id = c.account_id
                WHERE a.login_id = ? AND c.type = 'member'
                """, Long.class, DemoAccountSeeder.CUSTOMER_LOGIN_ID);
        if (!demo.isEmpty()) {
            return Optional.of(demo.get(0));
        }
        return members(1).stream().findFirst();
    }

    /** 시연 회원(가상 데이터, 시연 손님 계정 제외) ID순 */
    private List<Long> members(int limit) {
        return jdbc.queryForList("""
                SELECT c.id FROM customer c LEFT JOIN account a ON a.id = c.account_id
                WHERE c.type = 'member' AND c.data_source = ? AND (a.login_id IS NULL OR a.login_id <> ?)
                ORDER BY c.id LIMIT ?
                """, Long.class, DemoReservationSeeder.DEMO, DemoAccountSeeder.CUSTOMER_LOGIN_ID, limit);
    }

    /** 확정 예약(그날 12:00 KST, 2명). 예약금이 있으면 회원 잔액을 충전하고 납부 거래를 남긴다(휴업 취소가 실제로 돌려줄 돈) */
    private long paidReservation(long storeId, long customerId, LocalDate day, int deposit) {
        Instant start = day.atTime(NOON).atZone(ServiceTime.ZONE).toInstant();
        Instant requestedAt = now.minusSeconds(2 * 86_400L); // 시드를 돌린 시각(서버 시계) 이틀 전에 신청 · 확정
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, confirmed_at,
                                         deposit_amount, data_source)
                VALUES (?, ?, ?, ?, 2, 'confirmed', ?, ?, ?, ?)
                """, "CL" + storeId + "-" + (++reservationSeq), storeId, customerId, utc(start), utc(requestedAt), utc(requestedAt), deposit,
                DemoReservationSeeder.DEMO);
        long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        if (deposit > 0) {
            wallets.post(WalletOwner.customer(customerId), WalletTxType.CHARGE, deposit, null);
            wallets.post(WalletOwner.customer(customerId), WalletTxType.DEPOSIT_PAID, -deposit, id);
        }
        return id;
    }

    /** 가게 쿠폰 행사(정액 3,000원, 기한 7일, 50장) */
    private long storePolicy(long storeId, LocalDate today) {
        jdbc.update("""
                INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, issued_count, confirmed_at)
                VALUES (?, 'fixed_discount', 3000, 7, 50, 0, ?)
                """, storeId, utc(today.minusDays(3).atStartOfDay(ServiceTime.ZONE).toInstant()));
        policies++;
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 다운로드된 가게 쿠폰(사흘 전 받음, 기한 7일) */
    private long coupon(long customerId, long policyId, long storeId, LocalDate today) {
        Instant downloaded = today.minusDays(3).atTime(NOON).atZone(ServiceTime.ZONE).toInstant();
        jdbc.update("""
                INSERT INTO coupon (customer_id, issuer_kind, coupon_policy_id, target_store_id, downloaded_at, expires_at, status, data_source)
                VALUES (?, 'store', ?, ?, ?, ?, 'downloaded', ?)
                """, customerId, policyId, storeId, utc(downloaded), utc(downloaded.plusSeconds(7 * 86_400L)), DemoReservationSeeder.DEMO);
        jdbc.update("UPDATE coupon_policy SET issued_count = issued_count + 1 WHERE id = ?", policyId);
        couponCount++;
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

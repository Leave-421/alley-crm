package com.alleycrm.seed;

import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.coupon.dto.AssociationCouponEventCreateRequest;
import com.alleycrm.coupon.service.AssociationCouponEventService;
import com.alleycrm.coupon.service.AssociationCouponOfferService;
import com.alleycrm.coupon.service.CouponOfferService;
import com.alleycrm.notification.NotificationService;
import com.alleycrm.notification.NotificationType;
import com.alleycrm.setting.SettingKey;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 시연 계정 화면이 비어 보이지 않게 채우는 사례(다른 시드를 모두 넣은 뒤 마지막에 넣는다).
 * <ul>
 *   <li>시연 손님 지난 방문 3건: 내 예약 지난 기록 · 방문 금액 알림 · '금액이 달라요' 신고 시연용. 음식점 3곳, 1 · 3 · 6일 전부터 영업일로 고른다.
 *       신고는 그 달 정산 확정 전까지라 시연(12-10) 기준 이번 달 안에 둔다. 어제 방문은 재개 지연 후보(어제 · 오늘 예약 없는 가게를 고름)가 아닌 S12에 둔다</li>
 *   <li>시연 손님 가게 쿠폰 다운로드: 발급 중인 가게 쿠폰 행사(S05 · S08)를 실제 다운로드 경로로 받는다 — 예약에 쿠폰을 적용하는 시연용</li>
 *   <li>상인회 쿠폰 행사 1건: 실제 생성 경로(기금 예산 확보 · 회원 알림)로 만들고 시연 손님이 1장 받는다. 기금이 모자라면 수량을 줄인다</li>
 *   <li>공동 기금 여유: 상인회 쿠폰 행사를 시연 화면에서 더 만들 수 있게, 행사 예산을 잡은 뒤에도 기금이 {@link #FUND_HEADROOM}원 이상 남도록
 *       기금의 유일한 수입원인 소개 수수료를 늘린다. 방문 기록을 새로 만들지 않고, 아직 확정되지 않은 달에 같은 손님이 같은 날 3시간 안에 두 가게를
 *       방문한 기존 기록을 '정식 코스 제안 → 다음 코스 예약'으로 잇고 수수료(받은 가게 → 기금)를 남긴다(DemoCourseSeeder와 같은 규칙)</li>
 *   <li>시연 손님 알림: 다가올 확정 예약의 확정 알림과 가장 최근 방문의 방문 금액 알림</li>
 * </ul>
 * 모든 날짜는 다른 시드와 같이 시드를 돌린 날(서버 시계)이 기준이다. 시연 손님 계정이 없으면 아무것도 넣지 않는다.
 * 다른 서비스가 실패하면 시드 트랜잭션 전체가 되돌아가므로, 실패할 수 있는 경로(다운로드 · 행사 예산)는 부르기 전에 조건을 확인한다.
 */
@Component
class DemoShowcaseSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoShowcaseSeeder.class);

    /** 지난 방문: 가게 코드 · 며칠 전부터 찾을지 · 시각 · 인원 · 결제 금액(할인 전) */
    record PastVisit(String storeCode, int daysAgo, LocalTime time, int partySize, int visitAmount) {
    }

    static final List<PastVisit> PAST_VISITS = List.of(
            new PastVisit("S12", 1, LocalTime.of(18, 30), 2, 38_000),
            new PastVisit("S06", 3, LocalTime.of(12, 30), 2, 14_000),
            new PastVisit("S09", 6, LocalTime.of(18, 0), 3, 32_000));
    static final List<String> COUPON_STORES = List.of("S05", "S08");
    static final String EVENT_TITLE = "겨울 골목 산책 쿠폰";
    static final int EVENT_DISCOUNT = 1_000;
    static final int EVENT_QUANTITY = 20;
    /** 기금이 모자라 수량을 줄일 때 이보다 적으면 행사를 만들지 않는다 */
    static final int EVENT_MIN_QUANTITY = 5;
    /** 시연 행사 예산을 잡은 뒤 기금에 남길 여유(원) */
    static final long FUND_HEADROOM = 80_000;

    /**
     * @param pastVisits 넣은 지난 방문 수 · @param storeCoupons 받은 가게 쿠폰 수
     * @param associationEvent 상인회 행사를 만들었는지 · @param notifications 넣은 알림 수
     */
    record Result(int pastVisits, int storeCoupons, boolean associationEvent, int notifications, int referralsAdded, long fundAdded) {
    }

    private final JdbcTemplate jdbc;
    private final CouponOfferService couponOffers;
    private final AssociationCouponEventService associationEvents;
    private final AssociationCouponOfferService associationOffers;
    private final NotificationService notifications;

    DemoShowcaseSeeder(JdbcTemplate jdbc, CouponOfferService couponOffers, AssociationCouponEventService associationEvents,
            AssociationCouponOfferService associationOffers, NotificationService notifications) {
        this.jdbc = jdbc;
        this.couponOffers = couponOffers;
        this.associationEvents = associationEvents;
        this.associationOffers = associationOffers;
        this.notifications = notifications;
    }

    Result insert(RegionStoreSeeder.Result regionStores, Instant now) {
        Optional<long[]> demo = demoCustomer(); // [accountId, customerId]
        if (demo.isEmpty()) {
            log.warn("[seed] 시연 손님 계정이 없어 시연 화면 보강을 건너뜁니다.");
            return new Result(0, 0, false, 0, 0, 0);
        }
        long accountId = demo.get()[0];
        long customerId = demo.get()[1];
        Map<String, Long> ids = regionStores.storeIdsByCode();
        LocalDate today = LocalDate.ofInstant(now, ServiceTime.ZONE);

        List<Long> visits = new ArrayList<>();
        for (PastVisit visit : PAST_VISITS) {
            Long storeId = ids.get(visit.storeCode());
            if (storeId != null) {
                visits.add(pastVisit(storeId, customerId, visit, today));
            }
        }
        if (!visits.isEmpty()) {
            jdbc.update("UPDATE customer SET last_visit_at = (SELECT MAX(visited_at) FROM reservation WHERE customer_id = ?) WHERE id = ?",
                    customerId, customerId);
        }

        int coupons = 0;
        for (String code : COUPON_STORES) {
            Long storeId = ids.get(code);
            if (storeId != null && canDownload(storeId, customerId, now)) {
                couponOffers.download(accountId, storeId);
                coupons++;
            }
        }

        long[] topUp = topUpFund(regionStores.regionId(), (long) EVENT_DISCOUNT * EVENT_QUANTITY + FUND_HEADROOM);
        boolean event = associationEvent(regionStores.regionId(), customerId, today);

        int notified = 0;
        for (Long reservationId : jdbc.queryForList("""
                SELECT id FROM reservation WHERE customer_id = ? AND status = 'confirmed' AND start_at >= ? ORDER BY start_at
                """, Long.class, customerId, utc(now))) {
            notifications.notifyAccount(accountId, NotificationType.RESERVATION_CONFIRMED, Map.of("reservationId", String.valueOf(reservationId)));
            notified++;
        }
        if (!visits.isEmpty()) {
            notifications.notifyAccount(accountId, NotificationType.VISIT_AMOUNT_RECORDED, visitAmountPayload(visits.get(0)));
            notified++;
        }
        return new Result(visits.size(), coupons, event, notified, (int) topUp[0], topUp[1]);
    }

    /** 방문 처리된 지난 예약(그 달이 귀속 월, 쿠폰 없음). 그 가게가 쉬는 요일이면 하루씩 더 앞으로 간다 */
    private long pastVisit(long storeId, long customerId, PastVisit visit, LocalDate today) {
        String closedDays = jdbc.queryForObject("SELECT COALESCE(closed_days, '') FROM store WHERE id = ?", String.class, storeId);
        LocalDate day = today.minusDays(visit.daysAgo());
        while (isClosedOn(closedDays, day)) {
            day = day.minusDays(1);
        }
        Instant start = day.atTime(visit.time()).atZone(ServiceTime.ZONE).toInstant();
        Instant requested = start.minusSeconds(2 * 86_400L);
        Instant visited = start.plusSeconds(3_600L);
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, confirmed_at,
                                         visited_at, deposit_amount, visit_amount, settlement_month, data_source)
                VALUES (?, ?, ?, ?, ?, 'visited', ?, ?, ?, 0, ?, ?, ?)
                """, "SH" + storeId + "-" + visit.daysAgo(), storeId, customerId, utc(start), visit.partySize(), utc(requested), utc(requested),
                utc(visited), visit.visitAmount(), ServiceTime.month(visited), DemoReservationSeeder.DEMO);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private static boolean isClosedOn(String closedDays, LocalDate day) {
        String code = day.getDayOfWeek().name().substring(0, 3).toLowerCase(Locale.ROOT);
        for (String part : closedDays.split(",")) {
            if (part.strip().equals(code)) {
                return true;
            }
        }
        return false;
    }

    /** 영업 중인 가게의 발급 중인 행사가 있고, 이 손님이 그 가게 쿠폰을 아직 갖고 있지 않을 때만 받는다(다운로드 실패로 시드 전체가 되돌아가지 않게) */
    private boolean canDownload(long storeId, long customerId, Instant now) {
        Integer open = jdbc.queryForObject("""
                SELECT COUNT(*) FROM store s JOIN coupon_policy p ON p.store_id = s.id
                WHERE s.id = ? AND s.business_status = 'open' AND s.closure_start_date IS NULL
                  AND p.confirmed_at IS NOT NULL AND p.stopped_at IS NULL AND p.issued_count < p.total_quantity
                """, Integer.class, storeId);
        Integer held = jdbc.queryForObject("""
                SELECT COUNT(*) FROM coupon WHERE customer_id = ? AND target_store_id = ? AND issuer_kind = 'store'
                  AND status IN ('downloaded', 'applied') AND expires_at > ?
                """, Integer.class, customerId, storeId, utc(now));
        return open != null && open > 0 && held != null && held == 0;
    }

    /**
     * 상인회 쿠폰 행사(정액 1,000원 × 최대 20장, 이틀 전부터 7일 뒤까지 받기, 14일 뒤까지 쓰기). 예산(수량 × 1,000원)은 공동 기금에서 잡으므로
     * 기금이 모자라면 들어가는 만큼으로 수량을 줄이고, 5장도 안 되면 만들지 않는다(예산 부족 409로 시드 전체가 되돌아가지 않게).
     */
    private boolean associationEvent(long regionId, long customerId, LocalDate today) {
        long fund = fundBalance(regionId);
        int quantity = (int) Math.min(EVENT_QUANTITY, fund / EVENT_DISCOUNT);
        if (quantity < EVENT_MIN_QUANTITY) {
            log.warn("[seed] 공동 기금 {}원으로는 상인회 쿠폰 행사 예산이 모자라 건너뜁니다.", fund);
            return false;
        }
        String issueStart = today.minusDays(2).atStartOfDay(ServiceTime.ZONE).toInstant().toString();
        String issueEnd = today.plusDays(7).atTime(23, 59).atZone(ServiceTime.ZONE).toInstant().toString();
        String validEnd = today.plusDays(14).atTime(23, 59).atZone(ServiceTime.ZONE).toInstant().toString();
        String eventId = associationEvents.create(regionId, new AssociationCouponEventCreateRequest(EVENT_TITLE, "fixed_discount",
                EVENT_DISCOUNT, null, null, "all", null, quantity, issueStart, issueEnd, issueStart, validEnd)).id();
        associationOffers.claim(Long.parseLong(eventId), customerId);
        return true;
    }

    /**
     * 기금이 target보다 적으면, 확정되지 않은 달의 '같은 손님 · 같은 날 · 3시간 안 · 다른 가게' 방문 쌍을 소개 방문으로 이어 수수료를 남긴다.
     * 소개 규칙(D12)대로 '기준 예약 신청 → 제안 표시 → 다음 예약 신청(기준 예약일 자정 전)' 순서가 맞는 쌍만 쓴다. 예약 시각은 바꾸지 않고
     * 제안 표시 시각만 두 신청 사이(기준 신청 뒤 최대 90분)에 둔다. 금액이 큰 방문부터 쓰고, 다음 예약 하나는 한 번만 쓴다. 이미 코스로 이어졌거나 수수료가 있는 예약은 건너뛴다.
     *
     * @return [이은 건수, 기금에 더한 금액]
     */
    private long[] topUpFund(long regionId, long target) {
        long fund = fundBalance(regionId);
        if (fund >= target) {
            return new long[] {0, 0};
        }
        BigDecimal rate = new BigDecimal(SettingKey.REFERRAL_FEE_RATE.defaultValue());
        List<Map<String, Object>> pairs = jdbc.queryForList("""
                SELECT b.id AS base_id, b.store_id AS sender_id,
                       TIMESTAMPADD(SECOND, LEAST(90 * 60, TIMESTAMPDIFF(SECOND, b.requested_at, n.requested_at) DIV 2), b.requested_at) AS shown_at,
                       n.id AS next_id, n.store_id AS receiving_id, n.visit_amount, n.visited_at, n.settlement_month
                FROM reservation b
                JOIN reservation n ON n.customer_id = b.customer_id AND n.store_id <> b.store_id
                     AND n.start_at > b.start_at AND n.start_at <= b.start_at + INTERVAL 3 HOUR
                     AND n.requested_at >= b.requested_at + INTERVAL 2 MINUTE
                     AND n.requested_at < TIMESTAMP(DATE(b.start_at + INTERVAL 9 HOUR) + INTERVAL 1 DAY) - INTERVAL 9 HOUR
                WHERE b.status = 'visited' AND n.status = 'visited' AND b.data_source = ? AND n.data_source = ?
                  AND b.course_root_id IS NULL AND n.course_root_id IS NULL AND n.course_proposal_id IS NULL
                  AND n.visit_amount > 0 AND n.settlement_month IS NOT NULL
                  AND n.settlement_month NOT IN (SELECT month FROM settlement WHERE region_id = ? AND status = 'confirmed')
                  AND NOT EXISTS (SELECT 1 FROM referral_fee f WHERE f.reservation_id = n.id)
                  AND NOT EXISTS (SELECT 1 FROM course_proposal p WHERE p.base_reservation_id = b.id AND p.recommended_store_id = n.store_id)
                ORDER BY n.visit_amount DESC, n.id
                """, DemoReservationSeeder.DEMO, DemoReservationSeeder.DEMO, regionId);
        long fundWallet = walletId("fund", regionId);
        java.util.Set<Long> used = new java.util.HashSet<>();
        int linked = 0;
        long added = 0;
        for (Map<String, Object> pair : pairs) {
            if (fund + added >= target) {
                break;
            }
            long baseId = ((Number) pair.get("base_id")).longValue();
            long nextId = ((Number) pair.get("next_id")).longValue();
            if (!used.add(nextId) || used.contains(baseId)) {
                continue;
            }
            used.add(baseId);
            long senderId = ((Number) pair.get("sender_id")).longValue();
            long receivingId = ((Number) pair.get("receiving_id")).longValue();
            int amount = ((Number) pair.get("visit_amount")).intValue();
            int fee = rate.multiply(BigDecimal.valueOf(amount)).setScale(0, RoundingMode.DOWN).intValueExact();
            Object visitedAt = pair.get("visited_at");
            jdbc.update("INSERT INTO course_proposal (base_reservation_id, recommended_store_id, first_shown_at, data_source) VALUES (?, ?, ?, ?)",
                    baseId, receivingId, pair.get("shown_at"), DemoReservationSeeder.DEMO);
            long proposalId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            jdbc.update("UPDATE reservation SET course_root_id = ?, course_proposal_id = ?, sender_store_id = ? WHERE id = ?",
                    baseId, proposalId, senderId, nextId);
            jdbc.update("""
                    INSERT INTO referral_fee (reservation_id, receiving_store_id, sender_store_id, visit_amount, coupon_discount, fee_base,
                                              fee_rate, fee_amount, coupon_cost, settlement_month, data_source, created_at)
                    VALUES (?, ?, ?, ?, 0, ?, ?, ?, 0, ?, ?, ?)
                    """, nextId, receivingId, senderId, amount, amount, rate, fee, pair.get("settlement_month"), DemoReservationSeeder.DEMO, visitedAt);
            if (fee > 0) {
                jdbc.update("INSERT INTO wallet_tx (wallet_id, type, amount, reservation_id, data_source, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                        walletId("store", receivingId), "referral_fee_charged", -fee, nextId, DemoReservationSeeder.DEMO, visitedAt);
                jdbc.update("INSERT INTO wallet_tx (wallet_id, type, amount, reservation_id, data_source, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                        fundWallet, "fund_deposited", fee, nextId, DemoReservationSeeder.DEMO, visitedAt);
            }
            linked++;
            added += fee;
        }
        jdbc.update("""
                UPDATE wallet w SET balance = (SELECT COALESCE(SUM(t.amount), 0) FROM wallet_tx t WHERE t.wallet_id = w.id)
                WHERE w.owner_type IN ('store', 'fund')
                """);
        if (fund + added < target) {
            log.warn("[seed] 소개 방문으로 이을 기록이 모자라 기금이 목표 {}원에 못 미칩니다({}원).", target, fund + added);
        }
        return new long[] {linked, added};
    }

    private long fundBalance(long regionId) {
        return jdbc.queryForList("SELECT balance FROM wallet WHERE owner_type = 'fund' AND owner_id = ?", Long.class, regionId)
                .stream().findFirst().orElse(0L);
    }

    private long walletId(String ownerType, long ownerId) {
        List<Long> found = jdbc.queryForList("SELECT id FROM wallet WHERE owner_type = ? AND owner_id = ?", Long.class, ownerType, ownerId);
        if (!found.isEmpty()) {
            return found.get(0);
        }
        jdbc.update("INSERT INTO wallet (owner_type, owner_id, balance) VALUES (?, ?, 0)", ownerType, ownerId);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** CONTRACTS_API 「방문 금액 알림」 payload(쿠폰 없는 방문이라 할인 0) */
    private Map<String, Object> visitAmountPayload(long reservationId) {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT r.store_id, s.name, r.visited_at, r.visit_amount FROM reservation r JOIN store s ON s.id = r.store_id WHERE r.id = ?
                """, reservationId);
        int amount = ((Number) row.get("visit_amount")).intValue();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reservationId", String.valueOf(reservationId));
        payload.put("storeId", String.valueOf(row.get("store_id")));
        payload.put("storeName", row.get("name"));
        payload.put("visitedAt", ((java.time.LocalDateTime) row.get("visited_at")).toInstant(java.time.ZoneOffset.UTC).toString());
        payload.put("visitAmount", amount);
        payload.put("couponDiscount", 0);
        payload.put("amountAfterDiscount", amount);
        return payload;
    }

    private Optional<long[]> demoCustomer() {
        List<long[]> rows = jdbc.query("""
                SELECT a.id, c.id FROM account a JOIN customer c ON c.account_id = a.id
                WHERE a.login_id = ? AND c.type = 'member'
                """, (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2)}, DemoAccountSeeder.CUSTOMER_LOGIN_ID);
        return rows.stream().findFirst();
    }
}

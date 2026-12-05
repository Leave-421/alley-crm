package com.alleycrm.coupon.service;

import com.alleycrm.coupon.domain.AssociationCouponEvent;
import com.alleycrm.coupon.domain.Coupon;
import com.alleycrm.coupon.domain.CouponIssuer;
import com.alleycrm.coupon.domain.CouponPolicy;
import com.alleycrm.coupon.domain.CouponStatus;
import com.alleycrm.coupon.domain.DownloadStatus;
import com.alleycrm.coupon.dto.MyCouponsResponse;
import com.alleycrm.coupon.dto.MyCouponsResponse.AssociationEventRef;
import com.alleycrm.coupon.dto.MyCouponsResponse.Item;
import com.alleycrm.coupon.dto.MyCouponsResponse.ReservationRef;
import com.alleycrm.coupon.dto.MyCouponsResponse.StoreDownload;
import com.alleycrm.coupon.dto.MyCouponsResponse.StoreRef;
import com.alleycrm.coupon.repository.AssociationCouponEventRepository;
import com.alleycrm.coupon.repository.CouponLimitRepository.PastDownload;
import com.alleycrm.coupon.repository.CouponLimitRepository.TargetStore;
import com.alleycrm.coupon.repository.CouponPolicyRepository;
import com.alleycrm.coupon.repository.CouponRepository;
import com.alleycrm.coupon.repository.MyCouponReader;
import com.alleycrm.coupon.repository.MyCouponReader.PastDownloadRow;
import com.alleycrm.coupon.repository.MyCouponReader.ReservationRow;
import com.alleycrm.coupon.repository.MyCouponReader.StoreRow;
import com.alleycrm.customer.CustomerService;
import com.alleycrm.store.StoreJoinStatus;
import com.alleycrm.store.StoreService;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원 쿠폰 목록(E24 #403, CONTRACTS_API 「회원 쿠폰 목록」). 본인 쿠폰을 상태와 상관없이 모아 준다. 읽기만 하고 저장값을 바꾸지 않는다.
 *
 * <ul>
 *   <li>기준 시각: 요청마다 서버 시계를 한 번 읽어 상태 · 재다운로드 판단에 같이 쓴다({@code serverTime}).</li>
 *   <li>상태: 저장값이 {@code downloaded}인데 기한이 지났으면 {@code expired}로 보인다(만료 작업 전이어도. 3.5 사용 가능 목록 ·
 *       3.4 {@code myCoupons}와 같은 판단, 만료 작업 {@link CouponExpiryService}는 {@code expiresAt ≤ 지금}을 만료한다).
 *       {@code applied}는 기한이 지나도 그대로다(FR-CPN-05 #3).</li>
 *   <li>필터는 이 화면 기준 상태 · 발급 주체로 건다. 재다운로드 판단({@code stores})은 필터와 상관없이 전체 쿠폰 · 전체 발급 이력으로
 *       한다.</li>
 *   <li>재다운로드: 3.4 쿠폰 상세와 같은 규칙({@link DownloadLimit}, 진행 중 행사 · 수량 · 가게 영업 · C26 실제 영업 상태 · 탈퇴 신청).
 *       상인회 쿠폰은 행사당 1장이라 넣지 않는다.</li>
 * </ul>
 * 쿼리는 쿠폰 수와 상관없이 고정이다: 쿠폰, 가게 행사, 상인회 행사, 가게, 예약, 진행 중 행사, 지난 다운로드, 실제 영업 상태 각 1번.
 */
@Service
public class MyCouponService {

    private static final String OPEN = "open";

    private final CouponRepository coupons;
    private final CouponPolicyRepository events;
    private final AssociationCouponEventRepository associationEvents;
    private final MyCouponReader reader;
    private final CustomerService customers;
    private final StoreService storeStatuses;
    private final Clock clock;

    public MyCouponService(CouponRepository coupons, CouponPolicyRepository events,
            AssociationCouponEventRepository associationEvents, MyCouponReader reader, CustomerService customers,
            StoreService storeStatuses, Clock clock) {
        this.coupons = coupons;
        this.events = events;
        this.associationEvents = associationEvents;
        this.reader = reader;
        this.customers = customers;
        this.storeStatuses = storeStatuses;
        this.clock = clock;
    }

    /**
     * @param statuses 화면 기준 상태 필터(비어 있으면 전부)
     * @param issuerKinds 발급 주체 필터(비어 있으면 전부)
     */
    @Transactional(readOnly = true)
    public MyCouponsResponse list(long memberAccountId, Set<CouponStatus> statuses, Set<CouponIssuer> issuerKinds) {
        long customerId = customers.identifyMember(memberAccountId);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<Coupon> all = coupons.findByCustomerIdOrderByDownloadedAtDescIdDesc(customerId);

        Map<Long, CouponPolicy> policies = byId(events.findAllById(ids(all, Coupon::getCouponPolicyId)), CouponPolicy::getId);
        Map<Long, AssociationCouponEvent> associations = byId(
                associationEvents.findAllById(ids(all, Coupon::getAssociationEventId)), AssociationCouponEvent::getId);
        Set<Long> storeIds = ids(all, Coupon::getTargetStoreId);
        Map<Long, StoreRow> stores = reader.stores(storeIds);
        Map<Long, ReservationRow> reservations = reader.reservations(customerId, ids(all, Coupon::getReservationId));

        List<Item> items = all.stream()
                .filter(c -> issuerKinds.isEmpty() || issuerKinds.contains(c.getIssuerKind()))
                .filter(c -> statuses.isEmpty() || statuses.contains(shownStatus(c, now)))
                .map(c -> item(c, now, policies, associations, stores, reservations))
                .toList();
        return new MyCouponsResponse(now, items, downloads(customerId, storeIds, stores, now));
    }

    /** 화면 기준 상태: 기한이 지난 다운로드됨은 만료(저장값은 만료 작업이 바꾼다). */
    static CouponStatus shownStatus(CouponStatus stored, Instant expiresAt, Instant now) {
        if (stored == CouponStatus.DOWNLOADED && !now.isBefore(expiresAt)) {
            return CouponStatus.EXPIRED;
        }
        return stored;
    }

    private static CouponStatus shownStatus(Coupon coupon, Instant now) {
        return shownStatus(coupon.getStatus(), coupon.getExpiresAt(), now);
    }

    private static Item item(Coupon c, Instant now, Map<Long, CouponPolicy> policies,
            Map<Long, AssociationCouponEvent> associations, Map<Long, StoreRow> stores,
            Map<Long, ReservationRow> reservations) {
        ReservationRef reservation = c.getReservationId() == null ? null : reservationRef(reservations.get(c.getReservationId()));
        if (c.getIssuerKind() == CouponIssuer.ASSOCIATION) {
            AssociationCouponEvent e = associations.get(c.getAssociationEventId());
            return new Item(String.valueOf(c.getId()), CouponIssuer.ASSOCIATION, null, String.valueOf(e.getId()), null, null,
                    new AssociationEventRef(String.valueOf(e.getId()), e.getTitle(), e.getValidStartAt(), e.getValidEndAt()),
                    shownStatus(c, now), e.getBenefitType(), e.getDiscountAmount(), e.getDiscountPercent(),
                    e.getMaxDiscountAmount(), null, null, c.getDownloadedAt(), c.getExpiresAt(), c.getUsedAt(),
                    c.getDiscountApplied(), reservation);
        }
        CouponPolicy p = policies.get(c.getCouponPolicyId());
        StoreRow s = stores.get(c.getTargetStoreId());
        return new Item(String.valueOf(c.getId()), CouponIssuer.STORE, String.valueOf(p.getId()), null,
                String.valueOf(c.getTargetStoreId()), new StoreRef(String.valueOf(s.id()), s.name(), s.joinStatus()), null,
                shownStatus(c, now), p.getBenefitType(), p.getDiscountAmount(), p.getDiscountPercent(),
                p.getMaxDiscountAmount(), p.getServiceName(), p.getConditions(), c.getDownloadedAt(), c.getExpiresAt(),
                c.getUsedAt(), c.getDiscountApplied(), reservation);
    }

    private static ReservationRef reservationRef(ReservationRow r) {
        if (r == null) {
            return null;
        }
        return new ReservationRef(String.valueOf(r.id()), r.reservationNo(), String.valueOf(r.storeId()), r.startAt(),
                r.status(), r.requestedAt(), r.canceledAt(), r.visitedAt());
    }

    /**
     * 가게 쿠폰이 있는 가게마다 지금 그 가게 쿠폰을 받을 수 있는지. 3.4 {@code CouponOfferService.offer}와 같은 순서로 판단한다:
     * 손님에게 안 보이는 가게(탈퇴 등) · 진행 중 행사 없음 · 수량 끝 · 영업 중 아님(C26 실제 영업 상태 포함) · 탈퇴 신청 중이면 {@code unavailable},
     * 아니면 그 행사의 지난 다운로드(운영 중단 · 최종 탈퇴로 적용 취소된 것은 빼고, 읽을 때 뺀다)로 {@link DownloadLimit}.
     */
    private List<StoreDownload> downloads(long customerId, Set<Long> storeIds, Map<Long, StoreRow> stores, Instant now) {
        if (storeIds.isEmpty()) {
            return List.of();
        }
        Map<Long, CouponPolicy> active = byId(events.findByStoreIdInAndStoppedAtIsNull(storeIds), CouponPolicy::getStoreId);
        Map<Long, List<PastDownloadRow>> past = reader
                .pastDownloads(customerId, active.values().stream().map(CouponPolicy::getId).toList()).stream()
                .collect(Collectors.groupingBy(PastDownloadRow::couponPolicyId));
        Map<Long, String> effective = storeStatuses.effectiveStatuses(storeIds);
        return storeIds.stream().sorted().map(storeId -> {
            StoreRow row = stores.get(storeId);
            TargetStore store = new TargetStore(row.id(), row.joinStatus(), row.businessStatus());
            CouponPolicy event = active.get(storeId);
            DownloadLimit.Result result;
            if (!StoreJoinStatus.isParticipating(row.joinStatus()) || event == null || !event.isBenefitAvailable()
                    || !store.acceptsNewDownloads() || !OPEN.equals(effective.get(storeId))) {
                result = new DownloadLimit.Result(DownloadStatus.UNAVAILABLE, null);
            } else {
                List<PastDownload> history = past.getOrDefault(event.getId(), List.of()).stream()
                        .map(d -> new PastDownload(d.downloadedAt(), d.status()))
                        .toList();
                result = DownloadLimit.check(history, now);
            }
            return new StoreDownload(String.valueOf(storeId), result.status(), result.nextDownloadableAt());
        }).toList();
    }

    private static Set<Long> ids(Collection<Coupon> coupons, Function<Coupon, Long> id) {
        return coupons.stream().map(id).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    private static <T> Map<Long, T> byId(Collection<T> rows, Function<T, Long> id) {
        return rows.stream().collect(Collectors.toMap(id, Function.identity()));
    }
}

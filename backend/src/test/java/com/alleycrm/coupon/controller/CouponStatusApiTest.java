package com.alleycrm.coupon.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.coupon.CouponStatusChangedEvent;
import com.alleycrm.coupon.domain.CouponIssuer;
import com.alleycrm.coupon.dto.VisitCouponDiscount;
import com.alleycrm.coupon.service.CouponApplyService;
import com.alleycrm.coupon.service.CouponExpiryService;
import com.alleycrm.coupon.service.CouponStatusService;
import com.alleycrm.coupon.service.CouponVisitService;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.reservation.ReservationStatusChangedEvent;
import com.alleycrm.store.StoreBusinessStatusChangedEvent;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * 쿠폰 상태 · 만료 · 사용 확인(CONTRACTS_API 3.6, FR-CPN-05 · 07 · 08). 방문 처리는 D11의 실제 메서드를 부른다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
@RecordApplicationEvents
class CouponStatusApiTest {

    private static final String PASSWORD = "password1";
    /** 2026-12-01 10:00 Asia/Seoul */
    private static final Instant NOW = Instant.parse("2026-12-01T01:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    AppClock clock;

    @Autowired
    ReservationStateService reservationStates;

    @Autowired
    CouponVisitService visitService;

    @Autowired
    CouponExpiryService expiryService;

    @Autowired
    CouponStatusService statusService;

    @Autowired
    CouponApplyService applyService;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    ApplicationEvents recorded;

    long region;
    long store;
    long otherStore;
    long fixedEvent;
    long customer;
    MockHttpSession owner;

    @BeforeEach
    void seed() throws Exception {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('쿠폰 상태 권역')");
        store = store("B");
        otherStore = store("C");
        fixedEvent = event(store, "'fixed_discount', 5000, NULL, NULL, NULL");
        customer = insert("INSERT INTO customer (type) VALUES ('member')");
        owner = login(owner(store));
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    // ---- 방문 할인 ----

    @Test
    void 방문_처리하면_실제_할인액을_남기고_적용됨_그대로_FR_CPN_07_3() {
        long reservation = reservation(store, "confirmed");
        long coupon = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation);

        reservationStates.visit(store, reservation, 4000);

        assertThat(statusOf(coupon)).isEqualTo("applied");
        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, coupon))
                .isEqualTo(4000);
        assertThat(visitService.discountFor(reservation, 4000))
                .contains(new VisitCouponDiscount(coupon, CouponIssuer.STORE, 4000, 4000));
    }

    @Test
    void 정률과_서비스_쿠폰의_할인과_비용_FR_CPN_07_5() {
        long percent = event(store, "'percent_discount', NULL, 10, 5000, NULL");
        long percentReservation = reservation(store, "confirmed");
        long percentCoupon = coupon(percent, store, NOW_UTC.minusDays(1), "applied", percentReservation);
        long service = event(store, "'service', NULL, NULL, NULL, 4500");
        long serviceReservation = reservation(store, "confirmed");
        long serviceCoupon = coupon(service, store, NOW_UTC.minusDays(1), "applied", serviceReservation);

        assertThat(visitService.discountFor(percentReservation, 80000))
                .contains(new VisitCouponDiscount(percentCoupon, CouponIssuer.STORE, 5000, 5000));
        assertThat(visitService.discountFor(serviceReservation, 20000))
                .contains(new VisitCouponDiscount(serviceCoupon, CouponIssuer.STORE, 0, 4500));
    }

    @Test
    void 쿠폰이_없는_예약은_할인이_없다() {
        long reservation = reservation(store, "confirmed");

        reservationStates.visit(store, reservation, 10000);

        assertThat(visitService.discountFor(reservation, 10000)).isEmpty();
        assertThat(applyService.appliedCouponFor(reservation)).isNull();
    }

    // ---- 사용 확인 ----

    @Test
    void 방문_처리된_예약의_쿠폰을_사용_확인하면_사용_완료_FR_CPN_08_1() throws Exception {
        long reservation = reservation(store, "confirmed");
        long coupon = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation);
        reservationStates.visit(store, reservation, 30000);

        mvc.perform(post("/api/v1/owner/reservations/" + reservation + "/coupon-use").session(owner)
                        .with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.couponId").value(String.valueOf(coupon)))
                .andExpect(jsonPath("$.reservationId").value(String.valueOf(reservation)))
                .andExpect(jsonPath("$.status").value("used"))
                .andExpect(jsonPath("$.discountAmount").value(5000))
                .andExpect(jsonPath("$.usedAt").value(Matchers.endsWith("Z")));
        assertThat(statusOf(coupon)).isEqualTo("used");
        assertThat(applyService.appliedCouponFor(reservation).couponId()).isEqualTo(String.valueOf(coupon));
        // 3.6 S-1: 예약 응답 coupon은 저장된 상태 · 사용 시각 그대로
        assertThat(applyService.appliedCouponFor(reservation).status()).isEqualTo("used");
        assertThat(applyService.appliedCouponFor(reservation).usedAt()).isEqualTo(
                jdbc.queryForObject("SELECT used_at FROM coupon WHERE id = ?", java.time.LocalDateTime.class, coupon)
                        .toInstant(java.time.ZoneOffset.UTC));
        // 회원 알림용 이벤트(3.6 「쿠폰 상태 알림」, FR-NTF-03 #4)
        assertThat(statusEvents()).containsExactly(new CouponStatusChangedEvent(coupon, customer, "used"));
    }

    @Test
    void 기한이_지나도_적용된_쿠폰은_방문_뒤_사용_완료가_된다_FR_CPN_05_3() throws Exception {
        // 다운로드 후 12일에 방문: 쿠폰 기한(7일)은 지났지만 이미 적용됨
        long reservation = reservation(store, "confirmed");
        long coupon = coupon(fixedEvent, store, NOW_UTC.minusDays(12), "applied", reservation);
        expiryService.expireDue();
        reservationStates.visit(store, reservation, 30000);

        mvc.perform(post("/api/v1/owner/reservations/" + reservation + "/coupon-use").session(owner)
                        .with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk());
        assertThat(statusOf(coupon)).isEqualTo("used");
    }

    @Test
    void 방문_처리_전이거나_쿠폰이_없거나_이미_확인했으면_409_FR_CPN_08_2() throws Exception {
        long notVisited = reservation(store, "confirmed");
        long coupon = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", notVisited);
        long withoutCoupon = reservation(store, "confirmed");
        reservationStates.visit(store, withoutCoupon, 10000);

        for (long reservation : new long[] {notVisited, withoutCoupon}) {
            mvc.perform(post("/api/v1/owner/reservations/" + reservation + "/coupon-use").session(owner)
                            .with(TestCsrf.csrf(mvc)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("conflict"));
        }
        assertThat(statusOf(coupon)).isEqualTo("applied");
        assertThat(statusEvents()).isEmpty();

        reservationStates.visit(store, notVisited, 10000);
        mvc.perform(post("/api/v1/owner/reservations/" + notVisited + "/coupon-use").session(owner)
                        .with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/owner/reservations/" + notVisited + "/coupon-use").session(owner)
                        .with(TestCsrf.csrf(mvc)))
                .andExpect(status().isConflict());
        assertThat(statusEvents()).containsExactly(new CouponStatusChangedEvent(coupon, customer, "used"));
    }

    @Test
    void 다른_가게_예약이나_없는_예약이면_404() throws Exception {
        long others = reservation(otherStore, "confirmed");
        coupon(event(otherStore, "'fixed_discount', 3000, NULL, NULL, NULL"), otherStore, NOW_UTC.minusDays(1),
                "applied", others);
        reservationStates.visit(otherStore, others, 10000);

        for (String id : new String[] {String.valueOf(others), "999999999", "abc"}) {
            mvc.perform(post("/api/v1/owner/reservations/" + id + "/coupon-use").session(owner)
                            .with(TestCsrf.csrf(mvc)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("not_found"));
        }
    }

    @Test
    void 사장님만_CSRF와_함께_확인한다() throws Exception {
        long reservation = reservation(store, "confirmed");
        String path = "/api/v1/owner/reservations/" + reservation + "/coupon-use";

        mvc.perform(post(path).with(TestCsrf.csrf(mvc))).andExpect(status().isUnauthorized());
        String memberLogin = "u" + System.nanoTime();
        jdbc.update("INSERT INTO account (login_id, password_hash, role) VALUES (?, ?, 'customer')",
                memberLogin, passwordEncoder.encode(PASSWORD));
        mvc.perform(post(path).session(login(memberLogin)).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        mvc.perform(post(path).session(owner).contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("csrf_invalid"));
    }

    // ---- 예약 변경(D8) ----

    @Test
    void 같은_예약_ID로_날짜만_바꾸면_쿠폰_적용이_유지된다_FR_CPN_07_2() {
        // 예약은 12-03 15:00, 바꿀 날은 12-04 15:00(Asia/Seoul). 24시간 넘게 남아 변경 마감 전
        long reservation = reservation(store, "confirmed");
        jdbc.update("UPDATE reservation SET start_at = ? WHERE id = ?", NOW_UTC.plusDays(2).plusHours(5), reservation);
        long coupon = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation);
        Instant nextDay = NOW.plus(Duration.ofDays(3).plusHours(5));

        // 변경은 바로 반영된다(D28)
        assertThat(reservationStates.change(customer, reservation, nextDay, null).getStartAt()).isEqualTo(nextDay);
        assertThat(statusOf(coupon)).isEqualTo("applied");
        assertThat(jdbc.queryForObject("SELECT reservation_id FROM coupon WHERE id = ?", Long.class, coupon))
                .isEqualTo(reservation);
        assertThat(applyService.appliedCouponFor(reservation).couponId()).isEqualTo(String.valueOf(coupon));
    }

    // ---- 만료 ----

    @Test
    void 기한이_지난_다운로드됨_쿠폰만_기간_만료가_된다_FR_CPN_05_2() {
        long due = coupon(fixedEvent, store, NOW_UTC.minusDays(7), "downloaded", null); // 만료 시각 = 지금
        long valid = coupon(fixedEvent, store, NOW_UTC.minusDays(6).minusHours(23), "downloaded", null);
        long appliedPast = coupon(fixedEvent, store, NOW_UTC.minusDays(10), "applied", reservation(store, "confirmed"));

        assertThat(expiryService.expireDue()).isGreaterThanOrEqualTo(1);

        assertThat(statusOf(due)).isEqualTo("expired");
        assertThat(statusOf(valid)).isEqualTo("downloaded");
        assertThat(statusOf(appliedPast)).isEqualTo("applied");
        // 바뀐 쿠폰에만 회원 알림용 이벤트(3.6 「쿠폰 상태 알림」, FR-NTF-03 #5)
        assertThat(statusEvents()).filteredOn(e -> e.couponId() == due || e.couponId() == valid
                        || e.couponId() == appliedPast)
                .containsExactly(new CouponStatusChangedEvent(due, customer, "expired"));
    }

    @Test
    void 이미_만료된_쿠폰은_다시_만료하지_않고_이벤트도_다시_내지_않는다() {
        long due = coupon(fixedEvent, store, NOW_UTC.minusDays(8), "downloaded", null);

        expiryService.expireDue();
        expiryService.expireDue();

        assertThat(statusOf(due)).isEqualTo("expired");
        assertThat(statusEvents()).filteredOn(e -> e.couponId() == due)
                .containsExactly(new CouponStatusChangedEvent(due, customer, "expired"));
    }

    // ---- 가게 운영 중단 · 탈퇴 ----

    @Test
    void 운영_중단_적용_취소는_그_가게의_미예약_다운로드됨만_바꾼다_FR_CPN_07_4() {
        long downloaded = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "downloaded", null);
        // 방문 전 확정 예약 · 방문 뒤 사용 확인 전의 적용 쿠폰은 그대로(E28 #492, 방문 혜택 보호)
        long applied = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation(store, "confirmed"));
        long visitedApplied = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation(store, "visited"));
        long used = coupon(fixedEvent, store, NOW_UTC.minusDays(3), "used", reservation(store, "visited"));
        long expired = coupon(fixedEvent, store, NOW_UTC.minusDays(9), "expired", null);
        // 기한이 지났지만 만료 작업 전인 다운로드됨: 운영 중단으로 바꾸지 않고 만료 작업이 기간 만료로 바꾼다
        long due = coupon(fixedEvent, store, NOW_UTC.minusDays(7), "downloaded", null);
        long canceledByReservation = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "apply_canceled",
                reservation(store, "canceled"));
        long otherStores = coupon(event(otherStore, "'fixed_discount', 3000, NULL, NULL, NULL"), otherStore,
                NOW_UTC.minusDays(1), "downloaded", null);

        assertThat(statusService.cancelUnusedForStore(store)).isEqualTo(1);

        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
        assertThat(statusOf(applied)).isEqualTo("applied");
        assertThat(statusOf(visitedApplied)).isEqualTo("applied");
        assertThat(statusOf(used)).isEqualTo("used");
        assertThat(statusOf(expired)).isEqualTo("expired");
        assertThat(statusOf(due)).isEqualTo("downloaded");
        assertThat(statusOf(canceledByReservation)).isEqualTo("apply_canceled");
        assertThat(jdbc.queryForObject("SELECT reservation_id FROM coupon WHERE id = ?", Long.class, canceledByReservation))
                .isNotNull(); // 늦은 방문 처리용 연결 유지
        assertThat(statusOf(otherStores)).isEqualTo("downloaded");
    }

    @Test
    void 사장님이_휴업으로_바꾸면_쿠폰은_모두_그대로_FR_CPN_07_7() throws Exception {
        long downloaded = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "downloaded", null);
        long applied = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation(store, "confirmed"));
        long visitedApplied = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation(store, "visited"));
        long used = coupon(fixedEvent, store, NOW_UTC.minusDays(3), "used", reservation(store, "visited"));
        long otherStores = coupon(event(otherStore, "'fixed_discount', 3000, NULL, NULL, NULL"), otherStore,
                NOW_UTC.minusDays(1), "downloaded", null);

        pauseFromToday(); // 휴업은 휴업 일정으로만 정한다(C26, 상태 API의 새 휴업은 409). 오늘 시작한 일정 = 실제 휴업

        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
        assertThat(statusOf(applied)).isEqualTo("applied");
        assertThat(statusOf(visitedApplied)).isEqualTo("applied");
        assertThat(statusOf(used)).isEqualTo("used");
        assertThat(statusOf(otherStores)).isEqualTo("downloaded");
    }

    @Test
    void 사장님이_운영_중단으로_바꾸면_미예약_다운로드됨만_적용_취소되고_적용됨은_그대로_FR_CPN_07_4_8() throws Exception {
        long downloaded = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "downloaded", null);
        long applied = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation(store, "confirmed"));
        long visitedApplied = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation(store, "visited"));
        long used = coupon(fixedEvent, store, NOW_UTC.minusDays(3), "used", reservation(store, "visited"));
        long otherStores = coupon(event(otherStore, "'fixed_discount', 3000, NULL, NULL, NULL"), otherStore,
                NOW_UTC.minusDays(1), "downloaded", null);

        changeStatus("closed", true).andExpect(status().isOk());

        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
        assertThat(statusOf(applied)).isEqualTo("applied");
        assertThat(statusOf(visitedApplied)).isEqualTo("applied");
        assertThat(statusOf(used)).isEqualTo("used");
        assertThat(statusOf(otherStores)).isEqualTo("downloaded");
    }

    @Test
    void 운영_중단_이벤트도_적용_취소() {
        long downloaded = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "downloaded", null);

        events.publishEvent(new StoreBusinessStatusChangedEvent(store, "closed"));

        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
    }

    @Test
    void 예약_받기만_멈추거나_영업으로_돌아오면_쿠폰은_그대로() throws Exception {
        long downloaded = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "downloaded", null);
        long applied = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", reservation(store, "confirmed"));

        changeStatus("open", false).andExpect(status().isOk()); // 영업 상태가 그대로라 이벤트 없음
        events.publishEvent(new StoreBusinessStatusChangedEvent(store, "open"));

        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
        assertThat(statusOf(applied)).isEqualTo("applied");
    }

    // ---- 늦은 방문 처리 ----

    @Test
    void 자동_취소된_예약을_늦게_방문_처리하면_쿠폰이_적용됨으로_돌아온다() {
        long reservation = reservation(store, "confirmed");
        long coupon = coupon(fixedEvent, store, NOW_UTC.minusDays(1), "apply_canceled", reservation);
        assertThat(applyService.appliedCouponFor(reservation)).isNull(); // 적용 취소된 쿠폰은 예약 응답에 없다(3.6 S-1)

        // 늦은 방문 처리(D23)가 내보낼 상태 변경 이벤트
        events.publishEvent(new ReservationStatusChangedEvent(reservation, store, customer, "canceled", "visited",
                null, false, null));

        assertThat(statusOf(coupon)).isEqualTo("applied");
        assertThat(applyService.appliedCouponFor(reservation).status()).isEqualTo("applied");
        assertThat(applyService.appliedCouponFor(reservation).usedAt()).isNull();
    }

    // ---- 추천 출처가 남아 있는 예전 쿠폰(E23 #361) ----

    @Test
    void 출처_값이_있는_예전_쿠폰도_적용_방문_할인_사용_확인_만료_적용_취소가_그대로이고_출처는_바뀌지_않는다_E23() throws Exception {
        long exposure = legacyExposure();
        // 적용 → 방문 할인 → 사용 확인
        long visited = reservation(store, "confirmed");
        long used = withSource(coupon(fixedEvent, store, NOW_UTC.minusDays(1), "downloaded", null), exposure);
        applyService.checkForRequest(customer, used, store, NOW);
        applyService.applyToReservation(customer, used, visited);
        reservationStates.visit(store, visited, 30000);
        mvc.perform(post("/api/v1/owner/reservations/" + visited + "/coupon-use").session(owner)
                        .with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("used"))
                .andExpect(jsonPath("$.discountAmount").value(5000));
        // 기한 만료
        long expired = withSource(coupon(fixedEvent, store, NOW_UTC.minusDays(8), "downloaded", null), exposure);
        expiryService.expireDue();
        // 방문 전 예약 취소 → 적용 취소
        long canceledReservation = reservation(store, "confirmed");
        long applyCanceled = withSource(coupon(fixedEvent, store, NOW_UTC.minusDays(1), "applied", canceledReservation),
                exposure);
        applyService.cancelForReservation(canceledReservation);
        // 가게 운영 중단 → 미사용 쿠폰 적용 취소
        long downloaded = withSource(coupon(fixedEvent, store, NOW_UTC.minusDays(1), "downloaded", null), exposure);
        statusService.cancelUnusedForStore(store);

        assertThat(statusOf(used)).isEqualTo("used");
        assertThat(statusOf(expired)).isEqualTo("expired");
        assertThat(statusOf(applyCanceled)).isEqualTo("apply_canceled");
        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM coupon
                WHERE id IN (?, ?, ?, ?) AND source_base_store_id = ? AND source_exposure_id = ?
                """, Integer.class, used, expired, applyCanceled, downloaded, otherStore, exposure)).isEqualTo(4);
    }

    // ---- 준비 ----

    /** E23 전처럼 다른 가게(otherStore) 기준 추천에서 이 가게를 보여준 노출. */
    private long legacyExposure() {
        long visitor = insert("INSERT INTO visitor (anon_id) VALUES ('" + UUID.randomUUID() + "')");
        return insert("INSERT INTO recommendation_exposure (visitor_id, display_id, base_store_id, recommended_store_id, "
                + "`rank`, page, badge, shown_at) VALUES (" + visitor + ", '" + UUID.randomUUID() + "', " + otherStore
                + ", " + store + ", 1, 0, 'visit_data', UTC_TIMESTAMP(6))");
    }

    /** E23 전에 받은 쿠폰처럼 추천 출처 칸을 채운다. */
    private long withSource(long coupon, long exposure) {
        jdbc.update("UPDATE coupon SET source_base_store_id = ?, source_exposure_id = ? WHERE id = ?", otherStore,
                exposure, coupon);
        return coupon;
    }

    private List<CouponStatusChangedEvent> statusEvents() {
        return recorded.stream(CouponStatusChangedEvent.class).toList();
    }

    private long store(String name) {
        return insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time) VALUES ("
                + region + ", '" + name + "', 'cafe', 'center', 'approved', '10:00', '22:00')");
    }

    /** 혜택 칸: benefit_type, discount_amount, discount_rate, max_discount_amount, service_value. */
    private long event(long storeId, String benefit) {
        String serviceName = benefit.startsWith("'service'") ? "'아메리카노'" : "NULL";
        return insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, discount_rate, "
                + "max_discount_amount, service_value, service_name, valid_days, total_quantity, issued_count, "
                + "confirmed_at, stopped_at) VALUES (" + storeId + ", " + benefit + ", " + serviceName
                + ", 7, 10, 1, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))");
    }

    private long reservation(long storeId, String status) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, ?)
                """, "R" + UUID.randomUUID().toString().substring(0, 12), storeId, customer,
                NOW_UTC.plusHours(5), status, NOW_UTC.minusDays(1));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 만료 시각은 다운로드 + 7 × 24시간. */
    private long coupon(long eventId, long storeId, LocalDateTime downloadedAt, String status, Long reservation) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status,
                                    reservation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, customer, eventId, storeId, downloadedAt, downloadedAt.plusDays(7), status, reservation);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 사장님 영업 상태 · 예약 받기 변경(C22). */
    /** 오늘(KST) 시작한 휴업 일정: 저장값은 open이고 실제 상태는 휴업(C26) */
    private void pauseFromToday() {
        jdbc.update("UPDATE store SET closure_start_date = ? WHERE id = ?",
                java.time.LocalDate.ofInstant(NOW, java.time.ZoneId.of("Asia/Seoul")), store);
    }

    private ResultActions changeStatus(String businessStatus, boolean reservationEnabled) throws Exception {
        return mvc.perform(put("/api/v1/owner/store/status").session(owner).with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessStatus\":\"" + businessStatus + "\",\"reservationEnabled\":" + reservationEnabled + "}"));
    }

    private String statusOf(long coupon) {
        return jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon);
    }

    private String owner(long storeId) {
        String loginId = "w" + System.nanoTime();
        jdbc.update("INSERT INTO account (login_id, password_hash, role, store_id) VALUES (?, ?, 'owner', ?)",
                loginId, passwordEncoder.encode(PASSWORD), storeId);
        return loginId;
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

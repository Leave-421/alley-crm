package com.alleycrm.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.coupon.domain.CouponApplication;
import com.alleycrm.coupon.domain.CouponReleaseReason;
import com.alleycrm.coupon.service.CouponApplicationService.Outcome;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.reservation.ReservationStatusChangedEvent;
import com.alleycrm.coupon.repository.CouponApplicationRepository;
import com.alleycrm.coupon.repository.CouponRepository;
import com.alleycrm.coupon.repository.ReservationStatusReader;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import com.alleycrm.wallet.FundBudgetService;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 쿠폰 적용 이력(E32 #534, 기획 계약 8장). 새 적용 기록(예약 신청 단계 90), 연결 해제 · 재사용 · 재시도, 만료 경계, 기금 반환 보정 순서,
 * 기존 적용 취소 · 늦은 방문 복원 회귀를 실제 DB에서 본다. 연결 해제는 아직 실제 취소 경로가 부르지 않으므로(E28 · D30 연동 전),
 * 취소 흐름(D) 뒤 같은 트랜잭션에서 부르는 순서를 테스트가 재현한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class CouponApplicationHistoryTest {

    private static final String PASSWORD = "password1";
    /** 2026-11-27 10:00 Asia/Seoul */
    private static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    /** 2026-11-28 18:00 Asia/Seoul */
    private static final String START = "2026-11-28T09:00:00Z";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AppClock clock;
    @Autowired
    AccountService accountService;
    @Autowired
    CouponApplyService applyService;
    @Autowired
    CouponApplicationService applications;
    @Autowired
    CouponVisitService visitService;
    @Autowired
    ReservationStateService reservationStates;
    @Autowired
    FundBudgetService budgets;
    @Autowired
    ApplicationEventPublisher events;
    @Autowired
    CouponRepository coupons;
    @Autowired
    WalletService wallets;
    @Autowired
    CouponApplicationRepository applicationRepository;
    @Autowired
    ReservationStatusReader reservationReader;
    @Autowired
    EntityManager entityManager;

    long region;
    long store;
    long policy;
    long customer;
    MockHttpSession member;

    @BeforeEach
    void seed() throws Exception {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('쿠폰 이력 권역')");
        store = insert("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time,
                                   capacity_per_slot, booking_window_days)
                VALUES (%d, '이력 가게', 'cafe', 'center', 'approved', '10:00', '22:00', 5, 7)
                """.formatted(region));
        policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + store + ", 'fixed_discount', 3000, 7, 10, 1, UTC_TIMESTAMP(6))");
        String loginId = "h" + System.nanoTime();
        accountService.signupCustomer(loginId, PASSWORD, "회원", null, null);
        customer = jdbc.queryForObject(
                "SELECT c.id FROM customer c JOIN account a ON a.id = c.account_id WHERE a.login_id = ?", Long.class, loginId);
        member = login(loginId);
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    // ---- 새 적용 기록 ----

    @Test
    void 예약_신청에서_가게_쿠폰을_적용하면_이력_1건이_신청_시각으로_생기고_현재_연결과_같다() throws Exception {
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "downloaded", null);

        long reservation = reserve(coupon);

        List<CouponApplication> history = applications.historyOf(coupon);
        assertThat(history).hasSize(1);
        CouponApplication a = history.get(0);
        assertThat(a.getReservationId()).isEqualTo(reservation).isEqualTo(linkOf(coupon));
        assertThat(a.getAppliedAt()).isEqualTo(requestedAt(reservation));
        assertThat(a.getReleasedAt()).isNull();
        assertThat(a.getReleaseReason()).isNull();
        assertThat(statusOf(coupon)).isEqualTo("applied");
    }

    @Test
    void 예약_신청에서_상인회_쿠폰을_적용해도_이력이_생긴다() throws Exception {
        long event = associationEvent("2026-12-05 00:00:00");
        long coupon = associationCoupon(event, "downloaded", null, "2026-12-05 00:00:00");

        long reservation = reserve(coupon);

        assertThat(applications.historyOf(coupon)).singleElement()
                .satisfies(a -> assertThat(a.getReservationId()).isEqualTo(reservation));
    }

    @Test
    void 쿠폰을_적용하지_못하면_이력이_생기지_않는다() throws Exception {
        long expired = storeCoupon(NOW_UTC.minusDays(8), "downloaded", null); // 기한 지남(만료 작업 전)
        long applied = storeCoupon(NOW_UTC.minusDays(1), "applied", reservationRow("confirmed", NOW_UTC.minusDays(1)));
        long other = insert("INSERT INTO customer (type) VALUES ('member')");
        long othersCoupon = insert("INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, "
                + "expires_at, status) VALUES (" + other + ", " + policy + ", " + store + ", '" + NOW_UTC.minusDays(1)
                + "', '" + NOW_UTC.plusDays(6) + "', 'downloaded')");
        long before = historyCount();

        request(String.valueOf(expired)).andExpect(status().isConflict());
        request(String.valueOf(applied)).andExpect(status().isConflict());
        request(String.valueOf(othersCoupon)).andExpect(status().isNotFound());

        assertThat(historyCount()).isEqualTo(before);
        assertThat(statusOf(expired)).isEqualTo("downloaded");
        assertThat(linkOf(othersCoupon)).isNull();
    }

    @Test
    void 같은_쿠폰_같은_예약의_기록을_다시_불러도_행은_하나다() {
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "downloaded", null);
        long reservation = reservationRow("confirmed", NOW_UTC);
        applyService.checkForRequest(customer, coupon, store, NOW);
        applyService.applyToReservation(customer, coupon, reservation);

        applications.recordApplied(coupons.findById(coupon).orElseThrow());

        assertThat(applications.historyOf(coupon)).hasSize(1);
    }

    @Test
    void 풀지_않은_이력이_남은_쿠폰에는_새_적용_이력을_만들지_않고_전체가_실패한다() {
        long oldReservation = reservationRow("canceled", NOW_UTC.minusDays(2));
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "downloaded", null);
        // 일관성이 깨진 상태: 쿠폰은 다운로드됨인데 다른 예약의 이력이 풀리지 않고 남아 있다
        jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at) VALUES (?, ?, ?)",
                coupon, oldReservation, NOW_UTC.minusDays(2));
        long reservation = reservationRow("confirmed", NOW_UTC);

        assertThatThrownBy(() -> applyService.applyToReservation(customer, coupon, reservation))
                .isInstanceOf(IllegalStateException.class);
    }

    // ---- 연결 해제 · 재사용 ----

    @Test
    void 취소_뒤_되돌린_같은_쿠폰을_새_예약에_적용하면_이력_2건과_현재_연결_1건이고_발급과_기한은_그대로() throws Exception {
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "downloaded", null);
        Map<String, Object> before = couponRow(coupon);
        long first = reserve(coupon);

        reservationStates.cancelByCustomer(customer, first); // D 취소 흐름: 적용 취소(기존 리스너) · 기금 반환 보정
        assertThat(statusOf(coupon)).isEqualTo("apply_canceled");
        assertThat(linkOf(coupon)).isEqualTo(first);
        clock.setTo(NOW.plusSeconds(60));
        assertThat(applications.releaseForReuse(first).outcome()).isEqualTo(Outcome.RELEASED);

        assertThat(statusOf(coupon)).isEqualTo("downloaded");
        assertThat(linkOf(coupon)).isNull();
        clock.setTo(NOW.plusSeconds(120));
        long second = reserve(coupon);

        List<CouponApplication> history = applications.historyOf(coupon);
        assertThat(history).hasSize(2);
        assertThat(history.get(0).getReservationId()).isEqualTo(first);
        assertThat(history.get(0).getReleasedAt()).isBetween(NOW.plusSeconds(60), NOW.plusSeconds(120)); // AppClock은 맞춘 시각부터 흐른다
        assertThat(history.get(0).getReleaseReason()).isEqualTo(CouponReleaseReason.RESTORED);
        assertThat(history.get(1).getReservationId()).isEqualTo(second);
        assertThat(history.get(1).getReleasedAt()).isNull();
        assertThat(linkOf(coupon)).isEqualTo(second);
        assertThat(statusOf(coupon)).isEqualTo("applied");
        // 새 쿠폰 발급 · 기한 연장 없음(30일 제한 · 발급 수는 쿠폰 행과 행사 발급 수로 센다)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM coupon WHERE customer_id = ?", Integer.class, customer)).isEqualTo(1);
        Map<String, Object> after = couponRow(coupon);
        assertThat(after.get("downloaded_at")).isEqualTo(before.get("downloaded_at"));
        assertThat(after.get("expires_at")).isEqualTo(before.get("expires_at"));
        assertThat(jdbc.queryForObject("SELECT issued_count FROM coupon_policy WHERE id = ?", Integer.class, policy)).isEqualTo(1);
    }

    @Test
    void 새_예약에_다시_적용한_뒤_이전_예약의_취소와_해제를_다시_불러도_새_연결과_이력은_그대로다() throws Exception {
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "downloaded", null);
        long first = reserve(coupon);
        reservationStates.cancelByCustomer(customer, first);
        applications.releaseForReuse(first);
        long second = reserve(coupon);

        assertThatThrownBy(() -> reservationStates.cancelByCustomer(customer, first)).isInstanceOf(ApiException.class);
        assertThat(applications.releaseForReuse(first).outcome()).isEqualTo(Outcome.NOT_LINKED);
        assertThat(applications.releaseForReuse(first).outcome()).isEqualTo(Outcome.NOT_LINKED);

        assertThat(linkOf(coupon)).isEqualTo(second);
        assertThat(statusOf(coupon)).isEqualTo("applied");
        List<CouponApplication> history = applications.historyOf(coupon);
        assertThat(history).hasSize(2);
        assertThat(history.get(1).getReleasedAt()).isNull();
    }

    @Test
    void 쿠폰_없는_예약이나_사용_완료_쿠폰은_해제하지_않는다() {
        long noCoupon = reservationRow("canceled", NOW_UTC);
        assertThat(applications.releaseForReuse(noCoupon).outcome()).isEqualTo(Outcome.NOT_LINKED);

        long used = reservationRow("canceled", NOW_UTC); // 비정상 조합이지만 사용 완료 쿠폰은 절대 되돌리지 않는다
        long usedCoupon = storeCoupon(NOW_UTC.minusDays(1), "used", used);
        assertThat(applications.releaseForReuse(used).outcome()).isEqualTo(Outcome.NOT_LINKED);
        assertThat(statusOf(usedCoupon)).isEqualTo("used");
        assertThat(linkOf(usedCoupon)).isEqualTo(used);
    }

    @Test
    void 취소되지_않은_예약은_해제를_거절한다() {
        long reservation = reservationRow("confirmed", NOW_UTC);
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "applied", reservation);

        assertThatThrownBy(() -> applications.releaseForReuse(reservation)).isInstanceOf(IllegalStateException.class);
        assertThat(linkOf(coupon)).isEqualTo(reservation);
    }

    @Test
    void 이력이_없던_연결도_해제할_때_신청_시각으로_보존한_뒤_푼다() {
        long reservation = reservationRow("canceled", NOW_UTC.minusHours(3));
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "apply_canceled", reservation); // 백필 이후 직접 넣은 연결(이력 없음)

        assertThat(applications.releaseForReuse(reservation).outcome()).isEqualTo(Outcome.RELEASED);

        assertThat(applications.historyOf(coupon)).singleElement().satisfies(a -> {
            assertThat(a.getReservationId()).isEqualTo(reservation);
            assertThat(a.getAppliedAt()).isEqualTo(NOW.minus(3, ChronoUnit.HOURS));
            assertThat(a.getReleasedAt()).isBetween(NOW, NOW.plusSeconds(60));
        });
    }

    @Test
    void 이미_해제된_이력은_다시_해제하지_않고_전체가_실패한다() {
        long reservation = reservationRow("canceled", NOW_UTC);
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "apply_canceled", reservation);
        jdbc.update("""
                INSERT INTO coupon_application (coupon_id, reservation_id, applied_at, released_at, release_reason)
                VALUES (?, ?, ?, ?, 'restored')
                """, coupon, reservation, NOW_UTC, NOW_UTC);

        assertThatThrownBy(() -> applications.releaseForReuse(reservation)).isInstanceOf(IllegalStateException.class);
    }

    // ---- 만료 경계(지금 < 만료 시각일 때만 재사용) ----

    @Test
    void 만료_직전이면_되돌리고_정각과_직후면_연결과_상태를_그대로_둔다() {
        Instant expiresAt = Instant.parse("2026-11-27T05:00:00Z");
        long justBefore = canceledWithCoupon(expiresAt);
        long exactly = canceledWithCoupon(expiresAt);
        long after = canceledWithCoupon(expiresAt);

        // AppClock은 맞춘 시각부터 흐르므로 경계는 같은 서비스를 고정 시계로 만들어 결정적으로 본다(시계는 생성자로 주입받는다)
        assertThat(at(expiresAt.minus(1, ChronoUnit.MICROS)).releaseForReuse(justBefore).outcome()).isEqualTo(Outcome.RELEASED);
        assertThat(at(expiresAt).releaseForReuse(exactly).outcome()).isEqualTo(Outcome.EXPIRED);
        assertThat(at(expiresAt.plusSeconds(1)).releaseForReuse(after).outcome()).isEqualTo(Outcome.EXPIRED);

        assertThat(jdbc.queryForObject("SELECT released_at FROM coupon_application WHERE reservation_id = ?",
                LocalDateTime.class, justBefore)).isEqualTo(LocalDateTime.ofInstant(expiresAt.minus(1, ChronoUnit.MICROS), ZoneOffset.UTC));
        assertThat(couponOf(justBefore)).isNull(); // 연결을 풀었다
        for (long r : new long[] {exactly, after}) {
            long c = couponOf(r);
            assertThat(statusOf(c)).isEqualTo("apply_canceled");
            assertThat(applications.historyOf(c)).singleElement().satisfies(a -> assertThat(a.isReleased()).isFalse());
        }
    }

    @Test
    void 기한이_지난_쿠폰은_취소_리스너_전의_적용됨이어도_적용_취소로_두고_연결과_이력을_유지한다() {
        Instant expiresAt = Instant.parse("2026-11-27T05:00:00Z");
        long expired = canceledWithCoupon(expiresAt, "customer_canceled", "applied"); // 상태 변경 이벤트 전에 불린 경우
        long valid = canceledWithCoupon(expiresAt, "customer_canceled", "applied");

        assertThat(at(expiresAt).releaseForReuse(expired).outcome()).isEqualTo(Outcome.EXPIRED);
        assertThat(at(expiresAt.minus(1, ChronoUnit.MICROS)).releaseForReuse(valid).outcome()).isEqualTo(Outcome.RELEASED);

        long kept = couponOf(expired);
        assertThat(statusOf(kept)).isEqualTo("apply_canceled");
        assertThat(applications.historyOf(kept)).singleElement().satisfies(a -> {
            assertThat(a.isReleased()).isFalse();
            assertThat(a.getReleaseReason()).isNull();
        });
        assertThat(couponOf(valid)).isNull();
    }

    // ---- 다시 쓰면 안 되는 쿠폰(기존 정책, 잘못 불려도 되돌리지 않음) ----

    @Test
    void 일반_미방문_자동_취소는_해제를_불러도_연결을_유지해_늦은_방문_복원을_지킨다() {
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "downloaded", null);
        long reservation = reservationRow("confirmed", NOW_UTC);
        applyService.checkForRequest(customer, coupon, store, NOW);
        applyService.applyToReservation(customer, coupon, reservation);
        jdbc.update("UPDATE reservation SET status = 'canceled', cancel_reason = 'auto_canceled', canceled_at = ? WHERE id = ?",
                NOW_UTC, reservation);
        // 상태 변경 이벤트(적용 취소) 전에 불려도 적용 취소로 둔다
        assertThat(applications.releaseForReuse(reservation).outcome()).isEqualTo(Outcome.KEPT_FOR_LATE_VISIT);
        assertThat(statusOf(coupon)).isEqualTo("apply_canceled");
        assertThat(applications.releaseForReuse(reservation).outcome()).isEqualTo(Outcome.KEPT_FOR_LATE_VISIT);
        assertThat(linkOf(coupon)).isEqualTo(reservation);
        assertThat(applications.historyOf(coupon)).singleElement().satisfies(a -> assertThat(a.isReleased()).isFalse());

        // 자동 취소와 늦은 방문은 실제로는 다른 트랜잭션이다: 늦은 방문의 일괄 복원이 이미 읽어 둔 엔티티를 고치지 않으므로 비운다
        entityManager.flush();
        entityManager.clear();
        reservationStates.lateVisit(store, reservation, 30_000);

        assertThat(statusOf(coupon)).isEqualTo("applied");
        assertThat(linkOf(coupon)).isEqualTo(reservation);
        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(3000);
    }

    @Test
    void 휴업_중_자동_취소는_가게_측_취소라_해제_대상이고_휴업_가게도_막지_않는다() {
        jdbc.update("UPDATE store SET business_status = 'paused', business_status_changed_at = ? WHERE id = ?",
                NOW_UTC.minusDays(2), store);
        long reservation = canceledWithCoupon(NOW.plus(3, ChronoUnit.DAYS), "store_rejected", "apply_canceled");
        long coupon = couponOf(reservation);

        assertThat(applications.releaseForReuse(reservation).outcome()).isEqualTo(Outcome.RELEASED);

        assertThat(statusOf(coupon)).isEqualTo("downloaded");
        assertThat(linkOf(coupon)).isNull();
    }

    @Test
    void 운영_중단이나_최종_탈퇴한_가게의_가게_쿠폰은_되돌리지_않고_상인회_쿠폰은_되돌린다() {
        long closedCase = canceledWithCoupon(NOW.plus(3, ChronoUnit.DAYS), "customer_canceled", "apply_canceled");
        long withdrawnCase = canceledWithCoupon(NOW.plus(3, ChronoUnit.DAYS), "store_rejected", "applied");
        long event = associationEvent("2026-12-05 00:00:00");
        long associationReservation = reservationRow("canceled", NOW_UTC.minusDays(1));
        jdbc.update("UPDATE reservation SET cancel_reason = 'customer_canceled' WHERE id = ?", associationReservation);
        long associationCoupon = associationCoupon(event, "apply_canceled", associationReservation, "2026-12-05 00:00:00");

        jdbc.update("UPDATE store SET business_status = 'closed' WHERE id = ?", store);
        assertThat(applications.releaseForReuse(closedCase).outcome()).isEqualTo(Outcome.STORE_NOT_OPERATING);
        assertThat(applications.releaseForReuse(associationReservation).outcome()).isEqualTo(Outcome.RELEASED);
        jdbc.update("UPDATE store SET business_status = 'open', join_status = 'withdrawn' WHERE id = ?", store);
        assertThat(applications.releaseForReuse(withdrawnCase).outcome()).isEqualTo(Outcome.STORE_NOT_OPERATING);

        for (long r : new long[] {closedCase, withdrawnCase}) {
            long c = couponOf(r);
            assertThat(statusOf(c)).isEqualTo("apply_canceled");
            assertThat(applications.historyOf(c)).singleElement().satisfies(a -> assertThat(a.isReleased()).isFalse());
        }
        assertThat(statusOf(associationCoupon)).isEqualTo("downloaded");
        assertThat(linkOf(associationCoupon)).isNull();
    }

    // ---- 기금 반환 보정 순서 ----

    @Test
    void 기금_반환_보정_전에는_연결을_풀지_않고_보정_뒤에는_한_번만_돌려준다() {
        insertFund(100_000);
        long event = associationEvent("2026-12-20 00:00:00");
        long reservation = reservationRow("confirmed", NOW_UTC);
        long coupon = associationCoupon(event, "applied", reservation, "2026-12-20 00:00:00");
        jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at) VALUES (?, ?, ?)",
                coupon, reservation, NOW_UTC);
        // 행사를 일찍 끝내 예산을 이미 돌려준 경우(예외 경로): 쿠폰 몫으로 최대 할인액 5,000을 셌다
        jdbc.update("UPDATE association_coupon_event SET budget_released_at = ? WHERE id = ?", NOW_UTC, event);
        jdbc.update("UPDATE coupon SET budget_counted_amount = 5000 WHERE id = ?", coupon);

        jdbc.update("UPDATE reservation SET status = 'canceled', cancel_reason = 'customer_canceled' WHERE id = ?", reservation);
        assertThatThrownBy(() -> applications.releaseForReuse(reservation)).isInstanceOf(IllegalStateException.class);
        assertThat(linkOf(coupon)).isEqualTo(reservation);

        assertThat(budgets.returnCountedOnCancel(reservation)).isEqualTo(5000); // D 취소 흐름의 보정
        assertThat(applications.releaseForReuse(reservation).outcome()).isEqualTo(Outcome.RELEASED);
        assertThat(budgets.returnCountedOnCancel(reservation)).isZero(); // 다시 불러도 연결이 풀려 두 번 돌려주지 않는다
        assertThat(fundBalance()).isEqualTo(105_000);
    }

    // ---- 기존 정책 회귀(해제를 부르지 않는 지금 경로) ----

    @Test
    void 지금의_취소_경로는_연결을_풀지_않고_적용_취소와_이력을_그대로_둔다() throws Exception {
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "downloaded", null);
        long reservation = reserve(coupon);

        reservationStates.cancelByCustomer(customer, reservation);

        assertThat(statusOf(coupon)).isEqualTo("apply_canceled");
        assertThat(linkOf(coupon)).isEqualTo(reservation);
        assertThat(applications.historyOf(coupon)).singleElement().satisfies(a -> assertThat(a.isReleased()).isFalse());
    }

    @Test
    void 일반_미방문_적용_취소_뒤_늦은_방문은_같은_연결과_이력으로_복원되고_해제_대상이_아니다() {
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "downloaded", null);
        long reservation = reservationRow("confirmed", NOW_UTC);
        applyService.checkForRequest(customer, coupon, store, NOW);
        applyService.applyToReservation(customer, coupon, reservation);
        // 자동 취소(일반 미방문): 상태 · 사유를 바꾸고 상태 변경 이벤트를 내보낸다(쿠폰 리스너가 적용 취소)
        jdbc.update("UPDATE reservation SET status = 'canceled', cancel_reason = 'auto_canceled', canceled_at = ? WHERE id = ?",
                NOW_UTC, reservation);
        events.publishEvent(new ReservationStatusChangedEvent(reservation, store, customer, "confirmed", "canceled",
                "auto_canceled", true, null));
        assertThat(statusOf(coupon)).isEqualTo("apply_canceled");
        assertThat(linkOf(coupon)).isEqualTo(reservation);

        reservationStates.lateVisit(store, reservation, 30_000);

        assertThat(statusOf(coupon)).isEqualTo("applied");
        assertThat(linkOf(coupon)).isEqualTo(reservation);
        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(3000);
        assertThat(applications.historyOf(coupon)).singleElement().satisfies(a -> assertThat(a.isReleased()).isFalse());
        assertThatThrownBy(() -> applications.releaseForReuse(reservation)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 방문_처리와_사용_확인은_이력을_바꾸지_않고_할인액은_그대로다() throws Exception {
        long coupon = storeCoupon(NOW_UTC.minusDays(1), "downloaded", null);
        long reservation = reservationRow("confirmed", NOW_UTC);
        applyService.checkForRequest(customer, coupon, store, NOW);
        applyService.applyToReservation(customer, coupon, reservation);

        reservationStates.visit(store, reservation, 12_000);
        assertThat(statusOf(coupon)).isEqualTo("applied"); // 방문 완료 · 아직 applied(F11 사례의 시작 상태)
        assertThat(visitService.discountFor(reservation, 12_000)).isPresent();
        assertThat(jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, coupon)).isEqualTo(3000);

        jdbc.update("UPDATE coupon SET status = 'used', used_at = ? WHERE id = ?", NOW_UTC, coupon);
        assertThat(applications.historyOf(coupon)).singleElement().satisfies(a -> {
            assertThat(a.getReservationId()).isEqualTo(reservation);
            assertThat(a.isReleased()).isFalse();
        });
    }

    // ---- 준비 ----

    /** 같은 저장소 · 잠금을 쓰고 시계만 고정한 해제 서비스. 테스트 트랜잭션 안에서 부른다. */
    private CouponApplicationService at(Instant fixed) {
        return new CouponApplicationService(applicationRepository, coupons, reservationReader, jdbc,
                Clock.fixed(fixed, ZoneOffset.UTC), entityManager);
    }

    private long reserve(long coupon) throws Exception {
        String body = request(String.valueOf(coupon)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.coupon.couponId").value(String.valueOf(coupon)))
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(json.readTree(body).get("id").asString());
    }

    private ResultActions request(String couponId) throws Exception {
        Map<String, Object> b = new HashMap<>();
        b.put("storeId", String.valueOf(store));
        b.put("startAt", START);
        b.put("partySize", 2);
        b.put("shareConsent", true);
        b.put("couponId", couponId);
        return mvc.perform(post("/api/v1/reservations").with(TestCsrf.csrf(mvc)).session(member)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(b)));
    }

    /** 취소된 예약과 그 예약에서 적용 취소된 가게 쿠폰(이력 있음). 예약 id를 돌려준다. */
    private long canceledWithCoupon(Instant expiresAt) {
        return canceledWithCoupon(expiresAt, null, "apply_canceled");
    }

    /** 그 사유로 취소된 예약과 그 예약에 이어진 가게 쿠폰(그 상태, 이력 있음). 예약 id를 돌려준다. */
    private long canceledWithCoupon(Instant expiresAt, String cancelReason, String couponStatus) {
        long reservation = reservationRow("canceled", NOW_UTC.minusDays(1));
        jdbc.update("UPDATE reservation SET cancel_reason = ? WHERE id = ?", cancelReason, reservation);
        LocalDateTime exp = LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC);
        long coupon = insert("INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, "
                + "status, reservation_id) VALUES (" + customer + ", " + policy + ", " + store + ", '" + exp.minusDays(7)
                + "', '" + exp + "', '" + couponStatus + "', " + reservation + ")");
        jdbc.update("INSERT INTO coupon_application (coupon_id, reservation_id, applied_at) VALUES (?, ?, ?)",
                coupon, reservation, NOW_UTC.minusDays(1));
        return reservation;
    }

    private long reservationRow(String status, LocalDateTime requestedAt) {
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at) "
                + "VALUES ('" + UUID.randomUUID().toString().substring(0, 12) + "', " + store + ", " + customer + ", '"
                + NOW_UTC.plusHours(5) + "', 2, '" + status + "', '" + requestedAt + "')");
    }

    private long storeCoupon(LocalDateTime downloadedAt, String status, Long reservation) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status, reservation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, customer, policy, store, downloadedAt, downloadedAt.plusDays(7), status, reservation);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long associationEvent(String validEnd) {
        jdbc.update("""
                INSERT INTO association_coupon_event (region_id, title, benefit_type, discount_amount, total_quantity,
                    eligible_store_scope, issue_start_at, issue_end_at, valid_start_at, valid_end_at, reserved_budget, confirmed_at)
                VALUES (?, '행사', 'fixed_discount', 5000, 10, 'all', '2026-11-20 00:00:00', '2026-11-30 00:00:00',
                        '2026-11-20 00:00:00', ?, 50000, NOW(6))
                """, region, validEnd);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long associationCoupon(long event, String status, Long reservation, String expiresAt) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, issuer_kind, association_event_id, downloaded_at, expires_at, status, reservation_id)
                VALUES (?, 'association', ?, ?, ?, ?, ?)
                """, customer, event, NOW_UTC.minusDays(1), expiresAt, status, reservation);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void insertFund(long amount) {
        wallets.post(WalletOwner.fund(region), WalletTxType.FUND_DEPOSITED, amount, null);
    }

    private long fundBalance() {
        return wallets.balance(WalletOwner.fund(region));
    }

    private Instant requestedAt(long reservation) {
        return jdbc.queryForObject("SELECT requested_at FROM reservation WHERE id = ?", LocalDateTime.class, reservation)
                .toInstant(ZoneOffset.UTC);
    }

    private Map<String, Object> couponRow(long coupon) {
        return jdbc.queryForMap("SELECT downloaded_at, expires_at FROM coupon WHERE id = ?", coupon);
    }

    private Long couponOf(long reservation) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM coupon WHERE reservation_id = ?", Long.class, reservation);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private Long linkOf(long coupon) {
        return jdbc.queryForObject("SELECT reservation_id FROM coupon WHERE id = ?", Long.class, coupon);
    }

    private String statusOf(long coupon) {
        return jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon);
    }

    private long historyCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM coupon_application", Long.class);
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

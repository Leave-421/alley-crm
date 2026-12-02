package com.alleycrm.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.coupon.dto.AssociationDiscountCorrection;
import com.alleycrm.wallet.FundBudgetService;
import com.alleycrm.wallet.FundBudgetService.LockedCouponEvent;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 금액 정정의 상인회 쿠폰 할인 기록 정정(E25 #429, FR-STL-09 · FR-CPN-14). ① 쿠폰 잠금 · 대상 확인 → D의 행사 잠금
 * ({@link FundBudgetService#lockCouponEvent}) → ② 할인 기록 수정을 실제 MySQL 트랜잭션에서 확인한다. Docker 필요.
 * 기금 거래 · 예산 센 금액 · 수수료 차액 · 정정 이력은 D27 범위라 여기서 보지 않는다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class AssociationDiscountCorrectionServiceTest {

    @Autowired
    CouponVisitService couponVisit;
    @Autowired
    FundBudgetService budgets;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    DataSource dataSource;
    @Autowired
    PlatformTransactionManager txManager;

    TransactionTemplate tx;
    long region;
    long store;
    long event;

    @BeforeEach
    void seed() {
        tx = new TransactionTemplate(txManager);
        region = insert("INSERT INTO region (name) VALUES ('권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES (" + region
                + ", '가게', 'cafe', 'center', 'approved')");
        event = event(); // 정률 10% · 한 장 최대 5,000원
    }

    @AfterEach
    void clean() {
        for (String t : new String[] {"coupon", "coupon_policy", "wallet_tx", "wallet", "association_coupon_event",
                "reservation", "customer", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void 정정_금액으로_할인을_다시_계산해_기록한다_20000원은_2000원_FR_STL_09_11() {
        long coupon = associationCoupon(event, "applied", 3_000, visitedReservation());

        AssociationDiscountCorrection result = correct(reservationOf(coupon), 20_000);

        assertThat(result).isEqualTo(new AssociationDiscountCorrection(coupon, event, 3_000, 2_000));
        assertThat(discount(coupon)).isEqualTo(2_000);
    }

    @Test
    void 최대_할인액까지만_60000원은_5000원_FR_STL_09_12() {
        long coupon = associationCoupon(event, "applied", 3_000, visitedReservation());

        AssociationDiscountCorrection result = correct(reservationOf(coupon), 60_000);

        assertThat(result.discountBefore()).isEqualTo(3_000);
        assertThat(result.discountAfter()).isEqualTo(5_000);
        assertThat(discount(coupon)).isEqualTo(5_000);
    }

    @Test
    void 정정_전_할인_기록이_없으면_null_그대로_돌려준다() {
        long coupon = associationCoupon(event, "applied", null, visitedReservation());

        AssociationDiscountCorrection result = correct(reservationOf(coupon), 20_000);

        assertThat(result.discountBefore()).isNull();
        assertThat(result.discountAfter()).isEqualTo(2_000);
        assertThat(discount(coupon)).isEqualTo(2_000);
    }

    @Test
    void 사용_완료_쿠폰은_상태와_사용_시각을_그대로_둔다() {
        long coupon = associationCoupon(event, "used", 3_000, visitedReservation());
        jdbc.update("UPDATE coupon SET used_at = '2026-11-28 10:00:00' WHERE id = ?", coupon);

        correct(reservationOf(coupon), 20_000);

        Map<String, Object> row = jdbc.queryForMap("SELECT status, used_at, discount_applied FROM coupon WHERE id = ?", coupon);
        assertThat(row.get("status")).isEqualTo("used");
        assertThat(row.get("used_at")).isEqualTo(java.time.LocalDateTime.of(2026, 11, 28, 10, 0));
        assertThat(row.get("discount_applied")).isEqualTo(2_000);
    }

    @Test
    void 가게_쿠폰이나_쿠폰_없는_예약이나_적용_취소_쿠폰은_빈_값이고_아무것도_바꾸지_않는다() {
        long storeReservation = visitedReservation();
        long policy = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + store + ", 'fixed_discount', 3000, 7, 10, 1, '2026-11-29 00:00:00')");
        long storeCoupon = insert("INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, "
                + "status, discount_applied, reservation_id) VALUES (" + customerOf(storeReservation) + ", " + policy + ", " + store
                + ", '2026-11-28 00:00:00', '2026-12-05 00:00:00', 'applied', 3000, " + storeReservation + ")");
        long canceled = associationCoupon(event, "apply_canceled", null, visitedReservation());

        tx.executeWithoutResult(s -> {
            assertThat(couponVisit.lockAssociationCouponForCorrection(storeReservation)).isEmpty();
            assertThat(couponVisit.lockAssociationCouponForCorrection(visitedReservation())).isEmpty();
            assertThat(couponVisit.lockAssociationCouponForCorrection(reservationOf(canceled))).isEmpty();
        });
        assertThat(discount(storeCoupon)).isEqualTo(3_000);
    }

    @Test
    void 쿠폰_잠금은_트랜잭션이_끝날_때까지_유지된다() {
        long coupon = associationCoupon(event, "applied", 3_000, visitedReservation());

        tx.executeWithoutResult(s -> {
            couponVisit.lockAssociationCouponForCorrection(reservationOf(coupon)).orElseThrow();
            // 다른 연결은 같은 쿠폰 행을 바로 잠글 수 없다(MySQL 3572 ER_LOCK_NOWAIT)
            assertThatThrownBy(() -> lockFromOtherConnection(coupon))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(3572));
        });
    }

    @Test
    void 트랜잭션_밖에서는_잠금도_수정도_부를_수_없다() {
        long coupon = associationCoupon(event, "applied", 3_000, visitedReservation());
        long reservation = reservationOf(coupon);
        Locks locks = tx.execute(s -> locks(reservation));

        assertThatThrownBy(() -> couponVisit.lockAssociationCouponForCorrection(reservation))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> couponVisit.correctAssociationDiscount(locks.coupon(), locks.event(), 20_000))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(discount(coupon)).isEqualTo(3_000);
    }

    @Test
    void 다른_트랜잭션에서_얻은_잠금_결과는_거절한다() {
        long coupon = associationCoupon(event, "applied", 3_000, visitedReservation());
        long reservation = reservationOf(coupon);
        Locks old = tx.execute(s -> locks(reservation));

        // 둘 다 끝난 트랜잭션의 것
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> couponVisit.correctAssociationDiscount(old.coupon(), old.event(), 20_000)))
                .isInstanceOf(IllegalStateException.class);
        // 쿠폰 잠금만 지금 트랜잭션, 행사 잠금은 끝난 트랜잭션의 것
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            LockedAssociationCoupon now = couponVisit.lockAssociationCouponForCorrection(reservation).orElseThrow();
            couponVisit.correctAssociationDiscount(now, old.event(), 20_000);
        })).isInstanceOf(IllegalStateException.class);
        // 행사 잠금만 지금 트랜잭션, 쿠폰 잠금은 끝난 트랜잭션의 것
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            LockedCouponEvent now = budgets.lockCouponEvent(event);
            couponVisit.correctAssociationDiscount(old.coupon(), now, 20_000);
        })).isInstanceOf(IllegalStateException.class);
        assertThat(discount(coupon)).isEqualTo(3_000);
    }

    @Test
    void 쿠폰과_다른_행사의_잠금은_거절하고_아무것도_바꾸지_않는다() {
        long coupon = associationCoupon(event, "applied", 3_000, visitedReservation());
        long otherEvent = event();

        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            LockedAssociationCoupon locked = couponVisit.lockAssociationCouponForCorrection(reservationOf(coupon)).orElseThrow();
            couponVisit.correctAssociationDiscount(locked, budgets.lockCouponEvent(otherEvent), 20_000);
        })).isInstanceOf(IllegalArgumentException.class);
        assertThat(discount(coupon)).isEqualTo(3_000);
    }

    @Test
    void 잠금_결과_없이는_부를_수_없다() {
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> couponVisit.correctAssociationDiscount(null, budgets.lockCouponEvent(event), 1)))
                .isInstanceOf(NullPointerException.class);
        long coupon = associationCoupon(event, "applied", 3_000, visitedReservation());
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> couponVisit.correctAssociationDiscount(
                couponVisit.lockAssociationCouponForCorrection(reservationOf(coupon)).orElseThrow(), null, 1)))
                .isInstanceOf(NullPointerException.class);
        // 쿠폰 잠금 결과는 ①로만 만든다(공개 생성자 없음)
        assertThat(LockedAssociationCoupon.class.getConstructors()).isEmpty();
    }

    @Test
    void 행사_잠금_결과는_lockCouponEvent로만_만든다() {
        // 외부(이 패키지 포함)에서 쓸 수 있는 생성자가 없다: 생성자는 모두 private(#447)
        assertThat(LockedCouponEvent.class.getConstructors()).isEmpty();
        assertThat(LockedCouponEvent.class.getDeclaredConstructors())
                .isNotEmpty()
                .allSatisfy(c -> assertThat(java.lang.reflect.Modifier.isPrivate(c.getModifiers())).as(c.toString()).isTrue());
        assertThat(java.lang.reflect.Modifier.isFinal(LockedCouponEvent.class.getModifiers())).isTrue();

        // 실제 lockCouponEvent 결과로 정정된다(지금 트랜잭션 · 같은 행사)
        long coupon = associationCoupon(event, "applied", 3_000, visitedReservation());
        AssociationDiscountCorrection result = tx.execute(s -> {
            LockedAssociationCoupon locked = couponVisit.lockAssociationCouponForCorrection(reservationOf(coupon)).orElseThrow();
            LockedCouponEvent lockedEvent = budgets.lockCouponEvent(locked.associationEventId());
            assertThat(lockedEvent.eventId()).isEqualTo(event);
            assertThat(lockedEvent.tx().isCurrent()).isTrue();
            return couponVisit.correctAssociationDiscount(locked, lockedEvent, 20_000);
        });
        assertThat(result.discountAfter()).isEqualTo(2_000);
        assertThat(discount(coupon)).isEqualTo(2_000);
    }

    // ---- 도움 ----

    private record Locks(LockedAssociationCoupon coupon, LockedCouponEvent event) {
    }

    /** ① 쿠폰 잠금 → 행사 잠금(잠금 순서: 쿠폰 → 행사) */
    private Locks locks(long reservation) {
        LockedAssociationCoupon coupon = couponVisit.lockAssociationCouponForCorrection(reservation).orElseThrow();
        return new Locks(coupon, budgets.lockCouponEvent(coupon.associationEventId()));
    }

    private AssociationDiscountCorrection correct(long reservation, int correctedAmount) {
        return tx.execute(s -> {
            Locks locks = locks(reservation);
            return couponVisit.correctAssociationDiscount(locks.coupon(), locks.event(), correctedAmount);
        });
    }

    private void lockFromOtherConnection(long coupon) throws SQLException {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT id FROM coupon WHERE id = ? FOR UPDATE NOWAIT")) {
            c.setAutoCommit(false);
            try {
                ps.setLong(1, coupon);
                ps.executeQuery().close();
            } finally {
                c.rollback();
            }
        }
    }

    private long event() {
        jdbc.update("""
                INSERT INTO association_coupon_event (region_id, title, benefit_type, discount_amount, discount_rate, max_discount_amount,
                    total_quantity, eligible_store_scope, issue_start_at, issue_end_at, valid_start_at, valid_end_at, reserved_budget, confirmed_at)
                VALUES (?, '행사', 'percent_discount', NULL, 10, 5000, 10, 'all', '2026-11-27 00:00:00', '2026-11-30 00:00:00',
                    '2026-11-27 00:00:00', '2026-12-05 00:00:00', 50000, NOW(6))
                """, region);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long visitedReservation() {
        long customer = insert("INSERT INTO customer (type) VALUES ('member')");
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, "
                + "visited_at, visit_amount) VALUES ('" + UUID.randomUUID().toString().substring(0, 8) + "', " + store + ", "
                + customer + ", '2026-11-28 09:00:00', 2, 'visited', '2026-11-27 00:00:00', '2026-11-28 09:30:00', 30000)");
    }

    private long associationCoupon(long eventId, String status, Integer discount, long reservation) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, issuer_kind, association_event_id, downloaded_at, expires_at, status, discount_applied, reservation_id)
                VALUES (?, 'association', ?, '2026-11-27 01:00:00', '2026-12-05 00:00:00', ?, ?, ?)
                """, customerOf(reservation), eventId, status, discount, reservation);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long customerOf(long reservation) {
        return jdbc.queryForObject("SELECT customer_id FROM reservation WHERE id = ?", Long.class, reservation);
    }

    private long reservationOf(long coupon) {
        return jdbc.queryForObject("SELECT reservation_id FROM coupon WHERE id = ?", Long.class, coupon);
    }

    private Integer discount(long coupon) {
        return jdbc.queryForObject("SELECT discount_applied FROM coupon WHERE id = ?", Integer.class, coupon);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

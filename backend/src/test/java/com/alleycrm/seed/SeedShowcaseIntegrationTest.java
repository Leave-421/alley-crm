package com.alleycrm.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.time.AppClock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * 시연 계정 화면 보강({@link DemoShowcaseSeeder}). 시연 손님 계정이 있을 때 지난 방문 · 쿠폰함 · 상인회 행사 · 알림함이 채워지는지 본다.
 * 시연일(12-10 목) 아침에 시드를 돌린 경우로 고정한다. 기금 여유는 가상 손님 수에 따라 달라서 실제 시드와 같은 기본 규모로 돌린다.
 */
@SpringBootTest(properties = {"seed.close-after-run=false",
        "DEMO_CUSTOMER_PASSWORD=showcase-pass-1", "DEMO_OWNER_PASSWORD=showcase-pass-2", "DEMO_ASSOCIATION_PASSWORD=showcase-pass-3"})
@ActiveProfiles("seed")
@Import(TestcontainersConfiguration.class)
class SeedShowcaseIntegrationTest {

    @Autowired
    SeedLoader loader;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void 시연_손님의_지난_방문_쿠폰_상인회_행사_알림이_채워진다() {
        clock.setTo(Instant.parse("2026-12-10T00:30:00Z")); // 12-10 09:30 KST
        SeedLoader.Result result = loader.resetAndLoad(SeedDataLoader.loadRegionStores());
        DemoShowcaseSeeder.Result showcase = result.demoShowcase();

        assertThat(showcase.pastVisits()).isEqualTo(3);
        assertThat(showcase.storeCoupons()).isEqualTo(2);
        assertThat(showcase.associationEvent()).isTrue();

        long customerId = jdbc.queryForObject("""
                SELECT c.id FROM customer c JOIN account a ON a.id = c.account_id WHERE a.login_id = ?
                """, Long.class, DemoAccountSeeder.CUSTOMER_LOGIN_ID);
        // 금액 신고가 가능하도록 아직 확정되지 않은 이번 달(12월)에 방문 처리돼 있다
        assertThat(jdbc.queryForList("SELECT settlement_month FROM reservation WHERE customer_id = ? AND status = 'visited'",
                String.class, customerId)).containsOnly("2026-12").hasSize(3);
        assertThat(jdbc.queryForList("""
                SELECT issuer_kind FROM coupon WHERE customer_id = ? AND status = 'downloaded' ORDER BY issuer_kind
                """, String.class, customerId)).containsExactly("association", "store", "store");
        assertThat(jdbc.queryForObject("SELECT issued_count FROM association_coupon_event WHERE title = ?", Integer.class,
                DemoShowcaseSeeder.EVENT_TITLE)).isEqualTo(1);

        long accountId = jdbc.queryForObject("SELECT id FROM account WHERE login_id = ?", Long.class, DemoAccountSeeder.CUSTOMER_LOGIN_ID);
        List<String> types = jdbc.queryForList("SELECT type FROM notification WHERE recipient_type = 'account' AND recipient_id = ?",
                String.class, accountId);
        assertThat(types).contains("visit_amount_recorded", "reservation_confirmed");

        // 행사 예산을 잡은 뒤에도 기금 여유가 남고, 잔액은 기금 거래의 합과 같다(11월은 이미 확정된 달이라 12월 방문만 이어 붙인다)
        long regionId = result.regionStores().regionId();
        long balance = jdbc.queryForObject("SELECT balance FROM wallet WHERE owner_type = 'fund' AND owner_id = ?", Long.class, regionId);
        assertThat(balance).isGreaterThanOrEqualTo(DemoShowcaseSeeder.FUND_HEADROOM)
                .isEqualTo(jdbc.queryForObject("""
                        SELECT SUM(t.amount) FROM wallet_tx t JOIN wallet w ON w.id = t.wallet_id WHERE w.owner_type = 'fund' AND w.owner_id = ?
                        """, Long.class, regionId));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM referral_fee f JOIN settlement s ON s.month = f.settlement_month AND s.status = 'confirmed'
                WHERE f.settlement_id IS NULL
                """, Integer.class)).isZero();
        // 모든 소개 수수료는 '기준 예약 신청 < 제안 표시 < 다음 예약 신청 < 기준 예약일 다음 날 자정(KST)' 순서를 지킨다
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM referral_fee f
                JOIN reservation n ON n.id = f.reservation_id
                JOIN course_proposal p ON p.id = n.course_proposal_id
                JOIN reservation b ON b.id = p.base_reservation_id
                WHERE NOT (b.requested_at < p.first_shown_at AND p.first_shown_at < n.requested_at
                           AND n.requested_at < TIMESTAMP(DATE(b.start_at + INTERVAL 9 HOUR) + INTERVAL 1 DAY) - INTERVAL 9 HOUR)
                """, Integer.class)).isZero();
    }
}

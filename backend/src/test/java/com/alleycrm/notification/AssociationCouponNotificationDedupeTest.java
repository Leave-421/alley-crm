package com.alleycrm.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.config.DedupeTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * #467 × E27: 행사 알림 일괄 저장이 재시도로 다시 돌아도(커밋 여부가 불분명한 실패 뒤) 회원마다 한 건만 남고,
 * 그 사이 가입한 회원만 새로 채운다. 재시도 밖(키 없음)은 전원에게 저장한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class AssociationCouponNotificationDedupeTest {

    static final long EVENT = 987_654L;

    @Autowired
    NotificationService notifications;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionTemplate tx;

    @BeforeEach
    void seed() {
        member("dedupemember1");
        member("dedupemember2");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM notification WHERE type = ?", NotificationType.ASSOCIATION_COUPON_OPENED);
        jdbc.update("DELETE FROM account WHERE login_id LIKE 'dedupemember%'");
    }

    @Test
    void 같은_키로_다시_돌면_이미_받은_회원은_건너뛰고_새_회원만_채운다() {
        int members = count("SELECT COUNT(*) FROM account WHERE role = 'customer'");
        DedupeTestSupport.withKey("k-1", () -> tx.executeWithoutResult(s -> notifications.notifyAssociationCouponOpened(EVENT)));
        member("dedupemember3"); // 첫 시도 커밋 뒤, 재시도 전에 가입

        int[] second = new int[1];
        DedupeTestSupport.withKey("k-1", () -> tx.executeWithoutResult(s -> second[0] = notifications.notifyAssociationCouponOpened(EVENT)));

        assertThat(second[0]).isEqualTo(1); // 새 회원 한 명만
        assertThat(saved()).isEqualTo(members + 1);
        assertThat(count("SELECT COUNT(*) FROM (SELECT recipient_id FROM notification WHERE type = '"
                + NotificationType.ASSOCIATION_COUPON_OPENED + "' GROUP BY recipient_id HAVING COUNT(*) > 1) d")).isZero();
    }

    @Test
    void 재시도_밖이나_다른_행사는_막지_않는다() {
        int members = count("SELECT COUNT(*) FROM account WHERE role = 'customer'");
        tx.executeWithoutResult(s -> notifications.notifyAssociationCouponOpened(EVENT));
        DedupeTestSupport.withKey("k-2", () -> tx.executeWithoutResult(s -> notifications.notifyAssociationCouponOpened(EVENT + 1)));

        assertThat(saved()).isEqualTo(members * 2);
    }

    private int saved() {
        return count("SELECT COUNT(*) FROM notification WHERE type = '" + NotificationType.ASSOCIATION_COUPON_OPENED + "'");
    }

    private void member(String loginId) {
        jdbc.update("INSERT INTO account (login_id, password_hash, role) VALUES (?, 'x', 'customer')", loginId);
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }
}

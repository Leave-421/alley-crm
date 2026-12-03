package com.alleycrm.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.notification.NotificationService;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** 개발 저장소 #467: 재시도 작업이 같은 이벤트로 다시 돌아도 같은 받는 사람에게 같은 종류 알림은 한 번만 저장된다 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class AfterCommitDedupeTest {

    @Autowired
    NotificationService notifications;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionTemplate tx;

    long accountId;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO account (login_id, password_hash, role) VALUES ('dedupeuser', 'x', 'customer')");
        accountId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @AfterEach
    void clean() {
        AfterCommitDedupe.clear();
        jdbc.update("DELETE FROM notification WHERE recipient_type = 'account' AND recipient_id = ?", accountId);
        jdbc.update("DELETE FROM account WHERE id = ?", accountId);
    }

    @Test
    void 같은_작업_같은_이벤트로_다시_저장하면_건너뛴다() {
        String key = AfterCommitDedupe.keyOf("coupon-status-notice", "Event[id=1]");
        for (int attempt = 0; attempt < 2; attempt++) { // 첫 시도가 커밋된 뒤 재시도가 다시 도는 경우
            AfterCommitDedupe.set(key);
            tx.executeWithoutResult(s -> notifications.notifyAccount(accountId, "coupon_expiring", Map.of("couponId", "1")));
            AfterCommitDedupe.clear();
        }

        assertThat(count()).isEqualTo(1);
    }

    @Test
    void 중복으로_건너뛴_뒤에도_같은_트랜잭션은_계속_쓰고_커밋된다() {
        AfterCommitDedupe.set(AfterCommitDedupe.keyOf("store-join-notice", "Event[id=9]"));
        tx.executeWithoutResult(s -> {
            notifications.notifyAccount(accountId, "store_join_approved", Map.of());
            notifications.notifyAccount(accountId, "store_join_approved", Map.of()); // 중복: 이 문장만 건너뛴다
            notifications.notifyAccount(accountId, "store_join_rejected", Map.of()); // 다른 종류는 저장된다
        });
        AfterCommitDedupe.clear();

        assertThat(count()).isEqualTo(2);
    }

    @Test
    void 다른_이벤트나_재시도_밖의_저장은_막지_않는다() {
        AfterCommitDedupe.set(AfterCommitDedupe.keyOf("coupon-status-notice", "Event[id=1]"));
        tx.executeWithoutResult(s -> notifications.notifyAccount(accountId, "coupon_expiring", Map.of("couponId", "1")));
        AfterCommitDedupe.set(AfterCommitDedupe.keyOf("coupon-status-notice", "Event[id=2]"));
        tx.executeWithoutResult(s -> notifications.notifyAccount(accountId, "coupon_expiring", Map.of("couponId", "2")));
        AfterCommitDedupe.clear();
        tx.executeWithoutResult(s -> notifications.notifyAccount(accountId, "coupon_expiring", Map.of("couponId", "3")));
        tx.executeWithoutResult(s -> notifications.notifyAccount(accountId, "coupon_expiring", Map.of("couponId", "3")));

        assertThat(count()).isEqualTo(4);
    }

    private int count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE recipient_type = 'account' AND recipient_id = ?",
                Integer.class, accountId);
    }
}

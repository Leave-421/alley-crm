package com.alleycrm.setting;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 트랜잭션 단위 설정 캐시가 트랜잭션 밖으로 새지 않는지(다음 요청이 옛 값을 읽지 않는지). */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SettingCacheTest {

    @Autowired
    SettingService settings;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PlatformTransactionManager txManager;

    long regionId;

    @BeforeEach
    void region() {
        jdbc.update("INSERT INTO region (name) VALUES ('캐시 권역')");
        regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM setting WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM region WHERE id = ?", regionId);
    }

    @Test
    void 트랜잭션이_끝나면_캐시를_버려_다음_트랜잭션은_바뀐_값을_읽는다() {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.executeWithoutResult(s -> assertThat(settings.getInt(regionId, SettingKey.REVISIT_DAYS)).isEqualTo(60));

        jdbc.update("INSERT INTO setting (region_id, setting_key, value) VALUES (?, ?, '90')",
                regionId, SettingKey.REVISIT_DAYS.key());

        tx.executeWithoutResult(s -> assertThat(settings.getInt(regionId, SettingKey.REVISIT_DAYS)).isEqualTo(90));
    }

    @Test
    void 커밋_뒤_콜백에서_읽어도_캐시가_스레드에_남지_않는다() {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.executeWithoutResult(s -> TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                // 커밋 뒤 리스너가 같은 스레드에서 도는 경우(app.after-commit.async=false)
                TransactionTemplate inner = new TransactionTemplate(txManager);
                inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                inner.executeWithoutResult(i -> settings.getInt(regionId, SettingKey.REVISIT_DAYS));
                settings.getInt(regionId, SettingKey.REVISIT_DAYS);
            }
        }));

        jdbc.update("INSERT INTO setting (region_id, setting_key, value) VALUES (?, ?, '90')",
                regionId, SettingKey.REVISIT_DAYS.key());

        tx.executeWithoutResult(s -> assertThat(settings.getInt(regionId, SettingKey.REVISIT_DAYS)).isEqualTo(90));
    }

    @Test
    void 안쪽_새_트랜잭션이_되돌아가면_바꾼_값이_바깥_캐시에_남지_않는다() {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        TransactionTemplate inner = new TransactionTemplate(txManager);
        inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(s -> {
            assertThat(settings.getInt(regionId, SettingKey.REVISIT_DAYS)).isEqualTo(60);
            inner.executeWithoutResult(i -> {
                settings.set(regionId, SettingKey.REVISIT_DAYS, "90");
                i.setRollbackOnly();
            });
            assertThat(settings.getInt(regionId, SettingKey.REVISIT_DAYS)).isEqualTo(60);
        });
    }
}

package com.alleycrm.setting;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 설정값을 읽는 단 한 곳(NFR-04). 권역에 바꾼 값이 있으면 그 값, 없으면 {@link SettingKey}의 기본값.
 * 설정값을 바꾸면 그 뒤에 생기는 값부터 적용된다. 이미 생긴 값(예: 수수료)은 생길 때 값을 자기 기록에 저장해 둔다.
 * <p>
 * 한 트랜잭션 안에서는 권역의 설정을 처음 읽을 때 한 번에 모두 읽어 두고 다시 쓴다(추천 한 번에 설정 10여 개를 읽음).
 * 배포 DB는 쿼리마다 왕복이 길어서 줄인다. 트랜잭션이 끝나면 버리므로 다른 요청에는 영향이 없고, 같은 트랜잭션에서
 * {@link #set}한 값은 바로 반영된다.
 */
@Service
public class SettingService {

    private final JdbcTemplate jdbc;

    public SettingService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public String get(long regionId, SettingKey key) {
        String value = regionValues(regionId).get(key.key());
        return value == null ? key.defaultValue() : value;
    }

    /** 이 트랜잭션에서 읽어 둔 권역 설정(키 → 값). 트랜잭션 밖이면 매번 읽는다. */
    private Map<String, String> regionValues(long regionId) {
        Map<Long, Map<String, String>> cache = transactionCache();
        if (cache != null && cache.containsKey(regionId)) {
            return cache.get(regionId);
        }
        Map<String, String> values = new HashMap<>();
        jdbc.query("SELECT setting_key, value FROM setting WHERE region_id = ?",
                rs -> {
                    values.put(rs.getString("setting_key"), rs.getString("value"));
                }, regionId);
        if (cache != null) {
            cache.put(regionId, values);
        }
        return values;
    }

    /**
     * 이 트랜잭션의 캐시. 트랜잭션 동기화 객체 안에 두어, 안쪽 새 트랜잭션(REQUIRES_NEW)이 열리면 바깥 캐시는 함께 보류되고
     * 안쪽은 따로 캐시한다(안쪽이 되돌아가도 바깥에 값이 남지 않음). 트랜잭션이 끝나면 동기화 목록과 함께 사라진다.
     */
    private Map<Long, Map<String, String>> transactionCache() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return null;
        }
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            if (sync instanceof CacheHolder holder && holder.owner == this) {
                return holder.cache;
            }
        }
        CacheHolder holder = new CacheHolder(this);
        TransactionSynchronizationManager.registerSynchronization(holder);
        return holder.cache;
    }

    private static final class CacheHolder implements TransactionSynchronization {
        final SettingService owner;
        final Map<Long, Map<String, String>> cache = new HashMap<>();

        CacheHolder(SettingService owner) {
            this.owner = owner;
        }
    }

    public BigDecimal getDecimal(long regionId, SettingKey key) {
        return new BigDecimal(get(regionId, key));
    }

    public int getInt(long regionId, SettingKey key) {
        return Integer.parseInt(get(regionId, key));
    }

    /** 권역의 설정값을 바꾼다. 값 형식은 기본값과 같은 숫자여야 한다. */
    @Transactional
    public void set(long regionId, SettingKey key, String value) {
        new BigDecimal(value); // 숫자가 아니면 NumberFormatException
        jdbc.update("""
                INSERT INTO setting (region_id, setting_key, value) VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE value = VALUES(value)
                """, regionId, key.key(), value);
        Map<Long, Map<String, String>> cache = transactionCache();
        if (cache != null && cache.containsKey(regionId)) {
            cache.get(regionId).put(key.key(), value);
        }
    }
}

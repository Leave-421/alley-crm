package com.alleycrm.reservation;

import org.springframework.jdbc.core.JdbcTemplate;

/** 가게의 권역. 가게 권역은 바뀌지 않으므로 잠금 없이 읽는다 */
public final class StoreRegion {

    private StoreRegion() {
    }

    public static long of(JdbcTemplate jdbc, long storeId) {
        return jdbc.queryForObject("SELECT region_id FROM store WHERE id = ?", Long.class, storeId);
    }
}

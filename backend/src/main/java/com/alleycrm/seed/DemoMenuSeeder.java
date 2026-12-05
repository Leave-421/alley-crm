package com.alleycrm.seed;

import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("seed")
class DemoMenuSeeder {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    DemoMenuSeeder(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    void populate(SeedMenuData menuData, Map<String, Long> storeIdsByCode) {
        for (SeedMenuData.StoreMenu store : menuData.stores()) {
            Long id = storeIdsByCode.get(store.storeCode());
            if (id == null || jdbc.update("UPDATE store SET menu_items = ? WHERE id = ?",
                    json.writeValueAsString(store.items()), id) != 1) {
                throw new IllegalStateException("메뉴를 넣을 시연 가게가 없습니다: " + store.storeCode());
            }
        }
    }
}

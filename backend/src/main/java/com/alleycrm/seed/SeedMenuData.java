package com.alleycrm.seed;

import java.util.List;

/** 시연용 메뉴. 가게 코드는 시드 안에서만 사용한다. */
record SeedMenuData(List<StoreMenu> stores) {
    record StoreMenu(String storeCode, List<Item> items) {
    }

    record Item(String name, Integer price, String imageKey) {
    }
}

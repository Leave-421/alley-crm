package com.alleycrm.seed;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class SeedMenuDataLoader {

    private static final String RESOURCE = "seed/store-menu-items.json";
    private static final Pattern IMAGE_KEY = Pattern.compile("^[a-z0-9-]+\\.webp$");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private SeedMenuDataLoader() {
    }

    static SeedMenuData load(SeedRegionData regionData) {
        try (InputStream input = SeedMenuDataLoader.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("메뉴 시드 파일이 없습니다: " + RESOURCE);
            }
            return read(input, regionData);
        } catch (IOException exception) {
            throw new IllegalStateException("메뉴 시드 파일을 읽지 못했습니다: " + RESOURCE, exception);
        }
    }

    static SeedMenuData read(InputStream input, SeedRegionData regionData) {
        Set<String> knownCodes = regionData.stores().stream().map(SeedRegionData.Store::code).collect(Collectors.toSet());
        JsonNode root = JSON.readTree(input);
        if (!root.isObject() || root.size() != 1 || !root.path("stores").isArray()) {
            throw new IllegalArgumentException("메뉴 시드에는 stores 배열이 필요합니다.");
        }
        Set<String> seen = new HashSet<>();
        List<SeedMenuData.StoreMenu> stores = new ArrayList<>();
        for (JsonNode store : root.path("stores")) {
            JsonNode codeNode = store.path("storeCode");
            if (!store.isObject() || store.size() != 2 || !codeNode.isString()) {
                throw new IllegalArgumentException("메뉴 시드에는 가게 코드와 항목 배열이 필요합니다.");
            }
            String code = codeNode.asString();
            if (!knownCodes.contains(code) || !seen.add(code)) {
                throw new IllegalArgumentException("메뉴 시드에 알 수 없거나 중복된 가게 코드가 있습니다: " + code);
            }
            JsonNode itemsNode = store.path("items");
            if (!itemsNode.isArray() || itemsNode.isEmpty()) {
                throw new IllegalArgumentException("메뉴 시드의 항목 배열이 비어 있거나 잘못됐습니다: " + code);
            }
            List<SeedMenuData.Item> items = new ArrayList<>();
            for (JsonNode item : itemsNode) {
                items.add(readItem(item, code));
            }
            stores.add(new SeedMenuData.StoreMenu(code, List.copyOf(items)));
        }
        return new SeedMenuData(List.copyOf(stores));
    }

    private static SeedMenuData.Item readItem(JsonNode item, String storeCode) {
        JsonNode name = item.path("name");
        JsonNode price = item.path("price");
        JsonNode imageKey = item.path("imageKey");
        if (!item.isObject() || item.size() != 3 || !name.isString() || name.asString().isBlank()) {
            throw new IllegalArgumentException("메뉴 시드의 이름 또는 항목 구조가 잘못됐습니다: " + storeCode);
        }
        if (!price.isNull() && (!price.isIntegralNumber() || !price.canConvertToInt() || price.asInt() < 0)) {
            throw new IllegalArgumentException("메뉴 시드의 가격은 0 이상 정수 또는 null이어야 합니다: " + storeCode);
        }
        if (!imageKey.isNull() && (!imageKey.isString() || !IMAGE_KEY.matcher(imageKey.asString()).matches())) {
            throw new IllegalArgumentException("메뉴 시드의 이미지 파일명이 잘못됐습니다: " + storeCode);
        }
        return new SeedMenuData.Item(name.asString(), price.isNull() ? null : price.asInt(),
                imageKey.isNull() ? null : imageKey.asString());
    }
}

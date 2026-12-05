package com.alleycrm.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SeedMenuDataLoaderTest {

    private final SeedRegionData region = SeedDataLoader.loadRegionStores();

    @Test
    void loadsPreparedMenusInOrderWithExplicitNullsAndZero() {
        SeedMenuData data = SeedMenuDataLoader.load(region);

        assertThat(data.stores()).extracting(SeedMenuData.StoreMenu::storeCode)
                .containsExactly("S01", "S02", "S03", "S04", "S05", "S06", "S08", "S09", "S10", "S11", "S12", "S13", "S15");
        assertThat(data.stores()).allSatisfy(store -> assertThat(store.items()).hasSize(3));
        assertThat(data.stores().stream().flatMap(store -> store.items().stream()).toList()).hasSize(39);
        assertThat(data.stores().getFirst().items())
                .containsExactly(
                        new SeedMenuData.Item("아이스 아메리카노", 4000, "americano-v1.webp"),
                        new SeedMenuData.Item("카페라테", 4500, "caffe-latte-v1.webp"),
                        new SeedMenuData.Item("미니 버터 쿠키 시식", 0, null));
        assertThat(data.stores()).filteredOn(store -> store.storeCode().equals("S08")).singleElement()
                .satisfies(store -> assertThat(store.items())
                        .contains(new SeedMenuData.Item("딸기 타르트", null, "strawberry-tart-v1.webp")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"name\":\"메뉴\",\"price\":-1,\"imageKey\":null}",
        "{\"name\":\"메뉴\",\"price\":1.5,\"imageKey\":null}",
        "{\"name\":\"메뉴\",\"price\":\"0\",\"imageKey\":null}",
        "{\"name\":\"메뉴\",\"price\":2147483648,\"imageKey\":null}",
        "{\"name\":\" \",\"price\":0,\"imageKey\":null}",
        "{\"name\":\"메뉴\",\"price\":0,\"imageKey\":\"../x.webp\"}",
        "{\"name\":\"메뉴\",\"price\":0,\"imageKey\":\"X.webp\"}",
        "{\"name\":\"메뉴\",\"price\":0,\"photo\":null}"
    })
    void rejectsInvalidFixtureItems(String item) {
        String fixture = """
                {"stores":[{"storeCode":"S01","items":[%s]}]}
                """.formatted(item);

        assertThatThrownBy(() -> read(fixture)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsUnknownOrRepeatedStoreCodes() {
        String unknown = """
                {"stores":[{"storeCode":"S99","items":[{"name":"메뉴","price":null,"imageKey":null}]}]}
                """;
        String duplicate = """
                {"stores":[{"storeCode":"S01","items":[{"name":"메뉴","price":null,"imageKey":null}]},
                           {"storeCode":"S01","items":[{"name":"메뉴","price":null,"imageKey":null}]}]}
                """;

        assertThatThrownBy(() -> read(unknown)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("S99");
        assertThatThrownBy(() -> read(duplicate)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("S01");
    }

    private SeedMenuData read(String fixture) {
        return SeedMenuDataLoader.read(new ByteArrayInputStream(fixture.getBytes(StandardCharsets.UTF_8)), region);
    }
}

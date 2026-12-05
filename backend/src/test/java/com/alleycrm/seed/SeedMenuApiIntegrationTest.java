package com.alleycrm.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 대표 메뉴 시드(E31 #510, #533)를 실제로 적재한 뒤 공개 조회 API(C27 #508, #532)로 읽는 연동 검증. Docker 필요.
 * 시드 파일과 API가 따로 테스트돼 있어, 적재 → 저장 JSON → 응답까지 이어지는지와 시연 데이터 구성을 여기서 확인한다.
 */
@SpringBootTest(properties = {"seed.close-after-run=false", "seed.demo.customers=80",
        "DEMO_CUSTOMER_PASSWORD=", "DEMO_OWNER_PASSWORD=", "DEMO_ASSOCIATION_PASSWORD="})
@ActiveProfiles("seed")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SeedMenuApiIntegrationTest {

    static final String PATH = "/api/v1/stores/{storeId}/menu-items";
    /** 메뉴 사진은 프론트 정적 파일이다(백엔드 작업 폴더 기준 경로) */
    static final Path MENU_IMAGES = Path.of("../frontend/public/images/menus");

    @Autowired
    SeedLoader loader;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AccountService accounts;
    @Autowired
    AppClock clock;

    private final SeedRegionData data = SeedDataLoader.loadRegionStores();

    @BeforeEach
    void fixClock() {
        clock.setTo(Instant.parse("2026-12-01T05:00:00Z"));
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void 적재한_시드를_API로_읽으면_13곳_39개_사진_8장이고_S07_S14는_빈_목록이다() throws Exception {
        Map<String, Long> ids = loader.resetAndLoad(data).regionStores().storeIdsByCode();
        assertThat(ids).hasSize(15);

        int withMenu = 0;
        List<JsonNode> all = new ArrayList<>();
        for (Map.Entry<String, Long> store : ids.entrySet()) {
            JsonNode items = items(store.getValue(), null);
            assertThat(items.isArray()).as(store.getKey()).isTrue();
            if (Set.of("S07", "S14").contains(store.getKey())) {
                assertThat(items.size()).as(store.getKey() + " 메뉴 없음 → 빈 배열").isZero();
                continue;
            }
            assertThat(items.size()).as(store.getKey()).isPositive();
            withMenu++;
            items.forEach(all::add);
        }

        assertThat(withMenu).isEqualTo(13);
        assertThat(all).hasSize(39);
        assertThat(all).allSatisfy(item -> assertThat(item.get("name").asString()).isNotBlank());
        assertThat(all.stream().filter(i -> i.get("price").isNull()).count()).as("가격 미등록").isEqualTo(5);
        assertThat(all.stream().filter(i -> !i.get("price").isNull() && i.get("price").asInt() == 0).count())
                .as("0원은 등록값").isEqualTo(1);
        assertThat(all.stream().filter(i -> i.get("imageUrl").isNull()).count()).as("사진 없는 항목").isEqualTo(31);

        Set<String> imageUrls = new HashSet<>();
        all.stream().map(i -> i.get("imageUrl")).filter(u -> !u.isNull()).map(JsonNode::asString).forEach(imageUrls::add);
        assertThat(imageUrls).hasSize(8).allSatisfy(url -> {
            assertThat(url).matches("^/images/menus/[a-z0-9-]+\\.webp$"); // 외부 주소 · 경로 조작 없음
            assertThat(MENU_IMAGES.resolve(url.substring("/images/menus/".length()))).as(url + " 정적 파일").isRegularFile();
        });
    }

    @Test
    void 저장_순서_이름_가격_사진이_시드_파일과_같다() throws Exception {
        Map<String, Long> ids = loader.resetAndLoad(data).regionStores().storeIdsByCode();

        for (SeedMenuData.StoreMenu menu : SeedMenuDataLoader.load(data).stores()) {
            JsonNode items = items(ids.get(menu.storeCode()), null);
            assertThat(items.size()).as(menu.storeCode()).isEqualTo(menu.items().size());
            for (int i = 0; i < menu.items().size(); i++) {
                SeedMenuData.Item expected = menu.items().get(i);
                JsonNode actual = items.get(i);
                String at = menu.storeCode() + "[" + i + "]";
                assertThat(actual.get("name").asString()).as(at).isEqualTo(expected.name());
                assertThat(actual.get("price").isNull() ? null : actual.get("price").asInt()).as(at).isEqualTo(expected.price());
                assertThat(actual.get("imageUrl").isNull() ? null : actual.get("imageUrl").asString()).as(at)
                        .isEqualTo(expected.imageKey() == null ? null : "/images/menus/" + expected.imageKey());
            }
        }
    }

    @Test
    void 회원과_비회원은_모든_가게에서_같은_응답을_받는다() throws Exception {
        Map<String, Long> ids = loader.resetAndLoad(data).regionStores().storeIdsByCode();
        String loginId = "menuseed" + System.nanoTime();
        accounts.signupCustomer(loginId, "password1", "회원", null, null);
        MockHttpSession member = (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"password1\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);

        for (Map.Entry<String, Long> store : ids.entrySet()) {
            assertThat(items(store.getValue(), member)).as(store.getKey()).isEqualTo(items(store.getValue(), null));
        }
    }

    private JsonNode items(long storeId, MockHttpSession session) throws Exception {
        var request = get(PATH, storeId);
        if (session != null) {
            request = request.session(session);
        }
        String body = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return Objects.requireNonNull(json.readTree(body).get("items"));
    }
}

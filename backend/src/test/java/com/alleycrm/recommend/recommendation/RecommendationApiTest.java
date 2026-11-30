package com.alleycrm.recommend.recommendation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.recommend.visitor.VisitorCookie;
import com.alleycrm.setting.SettingKey;
import com.alleycrm.setting.SettingService;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 지도 추천 API(CONTRACTS_API 3.1, FR-CPN-02 · FR-CRS-05 · 06 · 10). 로그인 없이 여는 보안 설정(C, R-10) 전이라 회원 세션으로 부른다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class RecommendationApiTest {

    private static final String PASSWORD = "password1";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    @Autowired
    AccountService accounts;

    @Autowired
    SettingService settings;

    long region;
    long base;
    long dessert;
    long pub;
    long bookstore;
    MockHttpSession member;

    @BeforeEach
    void seed() throws Exception {
        jdbc.update("DELETE FROM public_stat");
        jdbc.update("""
                INSERT INTO public_stat (kind, category_to, value, source, period)
                VALUES ('attractiveness', 'dessert', 0.6, '서울시 상권분석서비스 추정매출-상권 (OA-15572)', '2025년 4분기'),
                       ('attractiveness', 'pub', 0.4, '서울시 상권분석서비스 추정매출-상권 (OA-15572)', '2025년 4분기')
                """);
        region = insert("INSERT INTO region (name) VALUES ('추천 API 권역')");
        base = store("기준 카페", "cafe", 0);
        dessert = store("구름 디저트", "dessert", 10);
        pub = store("달빛 포차", "pub", 50);
        bookstore = store("책갈피", "bookstore", 120);
        String loginId = "r" + System.nanoTime();
        accounts.signupCustomer(loginId, PASSWORD, "회원", null, null);
        member = login(loginId);
    }

    @Test
    void 추천_카드는_순위_가게_배지_이유_쿠폰_혜택을_주고_숫자_근거가_없다_FR_CRS_05_1() throws Exception {
        String body = recommend(base, 0)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.baseStoreId").value(String.valueOf(base)))
                .andExpect(jsonPath("$.baseTimeSource").value("now"))
                .andExpect(jsonPath("$.baseTime").value(Matchers.endsWith("Z")))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.pageCount").value(1))
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[*].rank").value(Matchers.contains(1, 2, 3)))
                .andExpect(jsonPath("$.items[0].store.id").isString())
                .andExpect(jsonPath("$.items[0].store.category").isString())
                .andExpect(jsonPath("$.items[0].store.alley").value("center"))
                .andExpect(jsonPath("$.items[0].badge").value("local_popular"))
                .andExpect(jsonPath("$.items[0].couponBenefit").value(false))
                .andExpect(jsonPath("$.publicData.source").value(Matchers.containsString("서울시 상권분석서비스")))
                .andReturn().getResponse().getContentAsString();

        JsonNode items = json.readTree(body).get("items");
        for (JsonNode item : items) {
            assertThat(item.get("reasonText").asString()).doesNotContainPattern("[0-9]");
            assertThat(item.has("score")).isFalse();
            assertThat(item.get("store").has("distance")).isFalse();
        }
        assertThat(items.valueStream().map(i -> i.get("store").get("id").asString()).toList())
                .doesNotContain(String.valueOf(base)); // 기준 가게는 후보가 아님
    }

    @Test
    void 지역_인기_가게가_있으면_공공데이터_출처와_기준_기간을_준다_NFR_10_2() throws Exception {
        recommend(base, 0)
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.hasItem("local_popular")))
                .andExpect(jsonPath("$.publicData.source").value("서울시 상권분석서비스 추정매출-상권 (OA-15572)"))
                .andExpect(jsonPath("$.publicData.period").value("2025년 4분기"));
    }

    @Test
    void 묶음이_방문_데이터_기반뿐이면_publicData는_null_NFR_10_2() throws Exception {
        visits(10, pub);
        jdbc.update("UPDATE store SET business_status = 'paused' WHERE id IN (?, ?)", dessert, bookstore);

        recommend(base, 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].store.id").value(String.valueOf(pub)))
                .andExpect(jsonPath("$.items[0].badge").value("visit_data"))
                .andExpect(jsonPath("$.publicData").value(Matchers.nullValue()));
    }

    @Test
    void 후보가_없으면_빈_목록_묶음_0개이고_publicData는_null() throws Exception {
        jdbc.update("UPDATE store SET business_status = 'paused' WHERE id IN (?, ?, ?)", dessert, pub, bookstore);

        recommend(base, 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.pageCount").value(0))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.publicData").value(Matchers.nullValue()));
    }

    @Test
    void 쿠폰_행사를_켠_가게는_예약_혜택이_켜지고_순위는_같다_FR_CPN_02_1() throws Exception {
        List<String> before = order(recommend(base, 0));
        insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + bookstore + ", 'fixed_discount', 3000, 7, 10, 0, UTC_TIMESTAMP(6))");

        ResultActions after = recommend(base, 0);

        assertThat(order(after)).isEqualTo(before);
        after.andExpect(jsonPath("$.items[?(@.store.id == '" + bookstore + "')].couponBenefit").value(Matchers.contains(true)))
                .andExpect(jsonPath("$.items[?(@.store.id == '" + dessert + "')].couponBenefit").value(Matchers.contains(false)));
    }

    @Test
    void A에서_B로_5명_이상이고_A_방문_10명이면_방문_데이터_기반_FR_CRS_10_1() throws Exception {
        visits(10, pub);

        String pubCard = "$.items[?(@.store.id == '" + pub + "')]";
        recommend(base, 0)
                .andExpect(jsonPath(pubCard + ".badge").value(Matchers.contains("visit_data")))
                .andExpect(jsonPath(pubCard + ".reasonType").value(Matchers.contains("visit_data")))
                .andExpect(jsonPath(pubCard + ".reasonText").value(Matchers.contains("이 가게 손님들이 같은 날 자주 찾는 참여 가게예요")))
                .andExpect(jsonPath("$.items[?(@.store.id == '" + dessert + "')].badge").value(Matchers.contains("local_popular")));
    }

    @Test
    void A에서_B로_5명_이상이어도_A_방문_8명이면_지역_인기_가게_FR_CRS_10_2() throws Exception {
        visits(5, pub);
        visits(3, null);

        recommend(base, 0)
                .andExpect(jsonPath("$.items[?(@.store.id == '" + pub + "')].badge").value(Matchers.contains("local_popular")));
    }

    @Test
    void 묶음은_설정값만큼_끝까지_보면_처음으로_돌아온다_FR_CRS_06() throws Exception {
        settings.set(region, SettingKey.RECOMMEND_COUNT, "2");

        recommend(base, 0).andExpect(jsonPath("$.pageCount").value(2)).andExpect(jsonPath("$.items.length()").value(2));
        recommend(base, 1).andExpect(jsonPath("$.page").value(1)).andExpect(jsonPath("$.items[0].rank").value(3));
        recommend(base, 2).andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.items[0].rank").value(1));
    }

    @Test
    void 방문_기반_2곳과_인기_1곳을_방문_기반_먼저_유형_안_순위로_묶고_한_바퀴_뒤_처음으로_E22() throws Exception {
        long noodle = store("골목 국수", "restaurant", 80);
        long craft = store("손뜨개 공방", "workshop", 90);
        visitsTo(10, pub, bookstore);

        JsonNode first = body(recommend(base, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.pageCount").value(2))
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("visit_data", "visit_data", "local_popular")))
                .andExpect(jsonPath("$.items[*].rank").value(Matchers.contains(1, 2, 1)))
                .andExpect(jsonPath("$.publicData").isNotEmpty()));
        assertThat(storeIds(first).subList(0, 2)).containsExactlyInAnyOrder(String.valueOf(pub), String.valueOf(bookstore));

        JsonNode last = body(recommend(base, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("local_popular", "local_popular")))
                .andExpect(jsonPath("$.items[*].rank").value(Matchers.contains(2, 3))));
        List<String> cycle = new ArrayList<>(storeIds(first));
        cycle.addAll(storeIds(last));
        assertThat(cycle).doesNotHaveDuplicates().containsExactlyInAnyOrder(String.valueOf(dessert), String.valueOf(pub),
                String.valueOf(bookstore), String.valueOf(noodle), String.valueOf(craft));

        JsonNode again = body(recommend(base, 2).andExpect(jsonPath("$.page").value(0)));
        assertThat(again.get("items")).isEqualTo(first.get("items"));
    }

    @Test
    void 설정값_2면_방문_1곳과_인기_1곳_1이면_방문_기반부터_한_곳씩_E22() throws Exception {
        visitsTo(10, pub, bookstore);

        settings.set(region, SettingKey.RECOMMEND_COUNT, "2");
        recommend(base, 0)
                .andExpect(jsonPath("$.pageCount").value(2))
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("visit_data", "local_popular")));
        recommend(base, 1)
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("visit_data")))
                .andExpect(jsonPath("$.items[*].rank").value(Matchers.contains(2)));

        settings.set(region, SettingKey.RECOMMEND_COUNT, "1");
        recommend(base, 0).andExpect(jsonPath("$.pageCount").value(3))
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("visit_data")));
        recommend(base, 1).andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("visit_data")));
        recommend(base, 2).andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("local_popular")));
    }

    @Test
    void 설정값이_1_3_밖이면_기본값_3으로_묶고_경고를_남긴다_E22(CapturedOutput output) throws Exception {
        visits(10, pub);
        settings.set(region, SettingKey.RECOMMEND_COUNT, "3");
        String expected = body(recommend(base, 0)).get("items").toString();

        for (String invalid : new String[] {"0", "-1", "4"}) {
            settings.set(region, SettingKey.RECOMMEND_COUNT, invalid);
            JsonNode actual = body(recommend(base, 0).andExpect(status().isOk()).andExpect(jsonPath("$.pageCount").value(1)));
            assertThat(actual.get("items").toString()).isEqualTo(expected);
            assertThat(output.getOut()).contains("recommend_count " + invalid + "는 허용 범위(1 ~ 3) 밖이라 기본값 3으로");
        }
        assertThat(settings.getInt(region, SettingKey.RECOMMEND_COUNT)).isEqualTo(4); // 설정 값은 바꾸지 않는다
    }

    @Test
    void 방문_기반이_1곳이면_인기_2곳으로_보완하고_없으면_인기만_E22() throws Exception {
        visits(10, pub);

        recommend(base, 0)
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("visit_data", "local_popular", "local_popular")))
                .andExpect(jsonPath("$.items[0].store.id").value(String.valueOf(pub)))
                .andExpect(jsonPath("$.items[*].rank").value(Matchers.contains(1, 1, 2)));

        jdbc.update("UPDATE store SET business_status = 'paused' WHERE id = ?", pub);
        recommend(base, 0)
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.everyItem(Matchers.is("local_popular"))))
                .andExpect(jsonPath("$.items[*].rank").value(Matchers.contains(1, 2)));
    }

    @Test
    void 노출_기록은_응답과_같은_유형_안_순위_배지를_남기고_같은_displayId_재전송은_한_번만_E22() throws Exception {
        visitsTo(10, pub, bookstore);
        JsonNode drawn = body(recommend(base, 0));
        JsonNode items = drawn.get("items");
        List<Long> shown = storeIds(drawn).stream().map(Long::parseLong).toList();
        String displayId = UUID.randomUUID().toString();

        MvcResult first = expose(displayId, base, shown).andExpect(status().isOk()).andReturn();
        Cookie visitor = visitorCookie(first);
        MvcResult resent = expose(displayId, base, shown, visitor).andExpect(status().isOk()).andReturn();
        String firstIds = json.readTree(first.getResponse().getContentAsString()).get("items").toString();
        String resentIds = json.readTree(resent.getResponse().getContentAsString()).get("items").toString();

        assertThat(resentIds).isEqualTo(firstIds);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recommendation_exposure WHERE display_id = ?", Integer.class,
                displayId)).isEqualTo(shown.size());
        for (JsonNode item : items) {
            assertThat(jdbc.queryForMap("SELECT `rank`, badge FROM recommendation_exposure WHERE display_id = ? "
                    + "AND recommended_store_id = ?", displayId, item.get("store").get("id").asString()))
                    .containsEntry("rank", item.get("rank").asInt())
                    .containsEntry("badge", item.get("badge").asString());
        }
    }

    @Test
    void 기준_가게가_없거나_보이지_않으면_404_값이_틀리면_400() throws Exception {
        long requested = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES ("
                + region + ", '신청 중', 'cafe', 'center', 'requested')");
        for (long id : new long[] {requested, 999_999_999L}) {
            recommend(id, 0).andExpect(status().isNotFound());
        }
        for (String q : new String[] {"", "baseStoreId=abc", "baseStoreId=" + base + "&page=-1"}) {
            mvc.perform(get("/api/v1/recommendations?" + q).session(member))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("invalid"));
        }
    }

    @Test
    void 그린_카드를_기록하면_노출_ID를_주고_다시_계산한_순위_배지를_남긴다() throws Exception {
        String displayId = UUID.randomUUID().toString();

        String body = expose(displayId, base, List.of(dessert, pub))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].storeId").value(Matchers.contains(String.valueOf(dessert), String.valueOf(pub))))
                .andExpect(jsonPath("$.items[0].exposureId").isString())
                .andReturn().getResponse().getContentAsString();

        long exposureId = Long.parseLong(json.readTree(body).get("items").get(0).get("exposureId").asString());
        assertThat(jdbc.queryForObject("SELECT badge FROM recommendation_exposure WHERE id = ?", String.class, exposureId))
                .isEqualTo("local_popular");
        assertThat(jdbc.queryForObject("SELECT `rank` FROM recommendation_exposure WHERE id = ?", Integer.class, exposureId))
                .isPositive();
    }

    @Test
    void 후보가_아닌_가게가_있으면_409이고_아무것도_기록하지_않는다() throws Exception {
        long otherRegion = insert("INSERT INTO region (name) VALUES ('다른 권역')");
        long outside = insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES ("
                + otherRegion + ", '밖', 'cafe', 'center', 'approved')");

        expose(UUID.randomUUID().toString(), base, List.of(dessert, outside))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        expose(UUID.randomUUID().toString(), base, List.of(base)).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recommendation_exposure WHERE base_store_id = ?",
                Integer.class, base)).isZero();
    }

    @Test
    void 표시_기록_값이_틀리면_400_CSRF가_없으면_403() throws Exception {
        expose("not-a-uuid", base, List.of(dessert)).andExpect(status().isBadRequest());
        expose(UUID.randomUUID().toString(), base, List.of(dessert, pub, bookstore, dessert)).andExpect(status().isBadRequest());
        expose(UUID.randomUUID().toString(), base, List.of(dessert, dessert)).andExpect(status().isBadRequest());
        expose(UUID.randomUUID().toString(), base, List.of()).andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/recommendation-exposures").session(member).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayId\":\"" + UUID.randomUUID() + "\",\"baseStoreId\":\"" + base
                                + "\",\"storeIds\":[\"" + dessert + "\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("csrf_invalid"));
    }

    @Test
    void 탈퇴_신청_중인_가게는_추천_카드에서_빠지고_승인으로_돌아오면_다시_나온다() throws Exception {
        assertThat(order(recommend(base, 0))).contains(String.valueOf(pub)); // 정상 운영 가게는 그대로

        withdrawRequested(pub);
        assertThat(order(recommend(base, 0).andExpect(status().isOk())))
                .containsExactlyInAnyOrder(String.valueOf(dessert), String.valueOf(bookstore));

        jdbc.update("UPDATE store SET join_status = 'approved' WHERE id = ?", pub); // 철회 API는 없지만 상태만으로 판단
        assertThat(order(recommend(base, 0))).contains(String.valueOf(pub));
    }

    @Test
    void 기준_가게가_탈퇴_신청_중이어도_다른_가게는_추천한다() throws Exception {
        withdrawRequested(base);

        recommend(base, 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baseStoreId").value(String.valueOf(base)))
                .andExpect(jsonPath("$.items.length()").value(3));
        expose(UUID.randomUUID().toString(), base, List.of(dessert)).andExpect(status().isOk());
    }

    @Test
    void 탈퇴_신청_전에_그린_카드를_뒤에_기록하면_409이고_아무것도_기록하지_않는다() throws Exception {
        assertThat(order(recommend(base, 0))).contains(String.valueOf(pub)); // 신청 전에 받은 묶음
        withdrawRequested(pub);

        expose(UUID.randomUUID().toString(), base, List.of(dessert, pub))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recommendation_exposure WHERE base_store_id = ?",
                Integer.class, base)).isZero();
        expose(UUID.randomUUID().toString(), base, List.of(dessert)).andExpect(status().isOk()); // 남은 후보는 그대로
    }

    @Test
    void 탈퇴_신청_전에_남은_노출_기록은_그대로다() throws Exception {
        expose(UUID.randomUUID().toString(), base, List.of(pub)).andExpect(status().isOk());

        withdrawRequested(pub);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recommendation_exposure WHERE recommended_store_id = ?",
                Integer.class, pub)).isEqualTo(1);
    }

    // ---- 준비 ----

    private void withdrawRequested(long storeId) {
        jdbc.update("UPDATE store SET join_status = 'withdraw_requested' WHERE id = ?", storeId);
    }

    private ResultActions recommend(long baseStoreId, int page) throws Exception {
        return mvc.perform(get("/api/v1/recommendations").param("baseStoreId", String.valueOf(baseStoreId))
                .param("page", String.valueOf(page)).session(member));
    }

    private ResultActions expose(String displayId, long baseStoreId, List<Long> storeIds) throws Exception {
        return expose(displayId, baseStoreId, storeIds, null);
    }

    /** {@code visitor}가 있으면 그 방문자로 보낸다(같은 표시의 재전송). TestCsrf가 쿠키를 바꾸므로 그 뒤에 덧붙인다. */
    private ResultActions expose(String displayId, long baseStoreId, List<Long> storeIds, Cookie visitor) throws Exception {
        String ids = String.join(",", storeIds.stream().map(id -> "\"" + id + "\"").toList());
        return mvc.perform(post("/api/v1/recommendation-exposures").session(member).with(TestCsrf.csrf(mvc))
                .with(request -> {
                    if (visitor != null) {
                        List<Cookie> cookies = new ArrayList<>(List.of(request.getCookies()));
                        cookies.add(visitor);
                        request.setCookies(cookies.toArray(Cookie[]::new));
                    }
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayId\":\"" + displayId + "\",\"baseStoreId\":\"" + baseStoreId
                        + "\",\"page\":0,\"storeIds\":[" + ids + "]}"));
    }

    private List<String> order(ResultActions result) throws Exception {
        return storeIds(body(result));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private static List<String> storeIds(JsonNode body) {
        return body.get("items").valueStream().map(i -> i.get("store").get("id").asString()).toList();
    }

    /** nexts마다 손님 {@code countEach}명이 같은 날 기준 가게를 방문하고 바로 이어서 그 가게를 방문. */
    private void visitsTo(int countEach, long... nexts) {
        for (long next : nexts) {
            visits(countEach, next);
        }
    }

    /** 첫 응답이 준 방문자 쿠키(`Set-Cookie` 헤더). */
    private static Cookie visitorCookie(MvcResult result) {
        String header = result.getResponse().getHeaders("Set-Cookie").stream()
                .filter(h -> h.startsWith(VisitorCookie.NAME + "=")).findFirst().orElseThrow();
        return new Cookie(VisitorCookie.NAME, header.substring(VisitorCookie.NAME.length() + 1, header.indexOf(';')));
    }

    /** 손님 {@code count}명이 같은 날 기준 가게를 방문하고(next가 있으면) 이어서 next를 방문. */
    private void visits(int count, Long next) {
        for (int i = 0; i < count; i++) {
            long customer = insert("INSERT INTO customer (type) VALUES ('member')");
            visit(customer, base, LocalDateTime.of(2026, 10, 2, 3, 0));
            if (next != null) {
                visit(customer, next, LocalDateTime.of(2026, 10, 2, 5, 0));
            }
        }
    }

    private void visit(long customer, long store, LocalDateTime startUtc) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, 'visited', ?)
                """, "R" + UUID.randomUUID().toString().substring(0, 12), store, customer, startUtc, startUtc.minusDays(1));
    }

    private long store(String name, String category, int x) {
        return insert("INSERT INTO store (region_id, name, category, alley, join_status, map_x, map_y) VALUES ("
                + region + ", '" + name + "', '" + category + "', 'center', 'approved', " + x + ", 0)");
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

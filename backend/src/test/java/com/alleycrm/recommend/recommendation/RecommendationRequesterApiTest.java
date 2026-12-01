package com.alleycrm.recommend.recommendation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.recommend.score.DefaultScoreCalculator.Profile;
import com.alleycrm.recommend.score.RecommendScoreService;
import com.alleycrm.reservation.request.SlotRules;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 추천 요청자 식별(CONTRACTS_API 3.1 「손님 식별에 따른 차이」, #329 후속). 요청자는 세션으로만 정하고, 지도 추천 조회와 표시 기록이
 * 같은 기준을 쓴다. 비회원 제한 세션(C13)은 그 전화번호의 예약과 예약 때 고른 성별 · 연령대를 쓴다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class RecommendationRequesterApiTest {

    private static final String PASSWORD = "password1";
    private static final String PHONE = "01055551234";
    private static final String OTHER_PHONE = "01055559876";
    private static final Profile GUEST_PROFILE = new Profile("female", "age_30s");

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    @Autowired
    AccountService accounts;

    @MockitoSpyBean
    RecommendScoreService scores;

    long region;
    long base;
    long dessert;
    long pub;
    long bookstore;
    long guestCustomer;
    MockHttpSession guest;

    @BeforeEach
    void seed() throws Exception {
        region = insert("INSERT INTO region (name) VALUES ('추천 요청자 권역')");
        base = store("기준 카페", "cafe", 0);
        dessert = store("구름 디저트", "dessert", 10);
        pub = store("달빛 포차", "pub", 50);
        bookstore = store("책갈피", "bookstore", 120);
        guestCustomer = guestCustomer(PHONE, GUEST_PROFILE);
        // 비회원 제한 세션은 예약번호 + 전화번호 확인으로만 받는다(C13). 이 예약은 다음 주라 같은 날 제외와 상관없다
        String reservationNo = reservation(guestCustomer, bookstore, todayNoonUtc().plusDays(7), "confirmed");
        guest = lookup(reservationNo, PHONE);
        clearInvocations(scores);
    }

    @Test
    void 비회원_제한_세션은_그_전화번호의_같은_날_예약_가게를_뺀다_FR_CRS_01_2() throws Exception {
        reservation(guestCustomer, dessert, todayNoonUtc(), "requested");
        reservation(guestCustomer(OTHER_PHONE, Profile.UNKNOWN), pub, todayNoonUtc(), "confirmed"); // 다른 전화번호의 예약

        assertThat(storeIds(recommend(null))).contains(id(dessert), id(pub), id(bookstore));
        assertThat(storeIds(recommend(guest))).doesNotContain(id(dessert)).contains(id(pub), id(bookstore));
    }

    @Test
    void 비회원의_추천_조회와_표시_기록은_같은_요청자로_계산한다() throws Exception {
        reservation(guestCustomer, dessert, todayNoonUtc(), "requested");
        String display = UUID.randomUUID().toString();

        // 조회에서 빠진 가게는 표시 기록에서도 후보가 아니다 → 409, 아무것도 남기지 않음
        expose(guest, display, List.of(dessert)).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recommendation_exposure WHERE display_id = ?",
                Integer.class, display)).isZero();
        // 조회에 나온 가게는 그대로 기록된다
        List<Long> shown = storeIds(recommend(guest)).stream().map(Long::parseLong).toList();
        expose(guest, display, shown).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(shown.size()));
        // 익명은 식별하지 않아 같은 가게가 후보다
        expose(null, UUID.randomUUID().toString(), List.of(dessert)).andExpect(status().isOk());
    }

    @Test
    void 비회원이_기준_가게에_예약이_있으면_기준_시각은_그_예약_시각_R_6() throws Exception {
        LocalDateTime reserved = todayNoonUtc().plusDays(2);
        reservation(guestCustomer, base, reserved, "confirmed");

        recommend(guest).andExpect(jsonPath("$.baseTimeSource").value("reservation"))
                .andExpect(jsonPath("$.baseTime").value(reserved.toInstant(ZoneOffset.UTC).toString()));
        recommend(null).andExpect(jsonPath("$.baseTimeSource").value("now"));
    }

    @Test
    void 비회원은_예약_때_고른_성별_연령대를_쓰고_공유를_끄면_쓰지_않는다_FR_CUS_06_1() throws Exception {
        recommend(guest).andExpect(status().isOk());
        verify(scores).score(eq(base), anyList(), any(Instant.class), eq(GUEST_PROFILE));

        clearInvocations(scores);
        jdbc.update("INSERT INTO share_policy (region_id, item, enabled) VALUES (?, 'gender_age_group', FALSE)", region);
        recommend(guest).andExpect(status().isOk());
        verify(scores).score(eq(base), anyList(), any(Instant.class), eq(Profile.UNKNOWN));
    }

    @Test
    void 회원_익명_사장님_상인회의_식별은_그대로다() throws Exception {
        String memberId = "rq" + System.nanoTime();
        accounts.signupCustomer(memberId, PASSWORD, "회원", "male", "age_20s");
        long memberCustomer = jdbc.queryForObject(
                "SELECT c.id FROM customer c JOIN account a ON a.id = c.account_id WHERE a.login_id = ?", Long.class, memberId);
        reservation(memberCustomer, dessert, todayNoonUtc(), "requested");
        reservation(guestCustomer, pub, todayNoonUtc(), "requested");
        String ownerId = "rqo" + System.nanoTime();
        accounts.createOwner(bookstore, ownerId, PASSWORD);
        String associationId = "rqa" + System.nanoTime();
        accounts.createAssociation(region, associationId, PASSWORD);

        // 회원: 계정의 예약으로 빼고, 회원정보의 성별 · 연령대
        assertThat(storeIds(recommend(login(memberId)))).doesNotContain(id(dessert)).contains(id(pub));
        verify(scores).score(eq(base), anyList(), any(Instant.class), eq(new Profile("male", "age_20s")));
        // 익명 · 사장님 · 상인회: 식별하지 않아 빼지 않고, 성별 · 연령대 없이
        for (MockHttpSession session : new MockHttpSession[] {null, login(ownerId), login(associationId)}) {
            clearInvocations(scores);
            assertThat(storeIds(recommend(session))).contains(id(dessert), id(pub), id(bookstore));
            verify(scores).score(eq(base), anyList(), any(Instant.class), eq(Profile.UNKNOWN));
        }
    }

    @Test
    void 요청_인자로_보낸_전화번호로는_식별하지_않는다() throws Exception {
        reservation(guestCustomer, dessert, todayNoonUtc(), "requested");

        ResultActions anonymous = mvc.perform(get("/api/v1/recommendations").param("baseStoreId", String.valueOf(base))
                .param("phone", PHONE).param("guestPhone", PHONE));

        assertThat(storeIds(anonymous)).contains(id(dessert));
        verify(scores).score(eq(base), anyList(), any(Instant.class), eq(Profile.UNKNOWN));
    }

    // ---- 준비 ----

    private ResultActions recommend(MockHttpSession session) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/v1/recommendations").param("baseStoreId", String.valueOf(base));
        return mvc.perform(session == null ? request : request.session(session)).andExpect(status().isOk());
    }

    private ResultActions expose(MockHttpSession session, String displayId, List<Long> storeIds) throws Exception {
        String ids = String.join(",", storeIds.stream().map(id -> "\"" + id + "\"").toList());
        MockHttpServletRequestBuilder request = post("/api/v1/recommendation-exposures").with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayId\":\"" + displayId + "\",\"baseStoreId\":\"" + base + "\",\"page\":0,\"storeIds\":[" + ids + "]}");
        return mvc.perform(session == null ? request : request.session(session));
    }

    private List<String> storeIds(ResultActions result) throws Exception {
        JsonNode items = json.readTree(result.andReturn().getResponse().getContentAsString()).get("items");
        return items.valueStream().map(i -> i.get("store").get("id").asString()).toList();
    }

    private MockHttpSession lookup(String reservationNo, String phone) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/guest/lookup").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("reservationNo", reservationNo, "phone", phone))))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    /** 오늘(서비스 시간대) 12:00을 UTC로. 지도 추천의 기준 시각(지금)과 같은 날이다. */
    private static LocalDateTime todayNoonUtc() {
        Instant noon = LocalDate.now(SlotRules.SERVICE_ZONE).atTime(12, 0).atZone(SlotRules.SERVICE_ZONE).toInstant();
        return LocalDateTime.ofInstant(noon.truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC);
    }

    private long guestCustomer(String phone, Profile profile) {
        jdbc.update("INSERT INTO customer (type, name, phone, gender, age_group) VALUES ('guest', '비회원', ?, ?, ?)",
                phone, profile.gender(), profile.ageGroup());
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 예약을 만들고 예약번호를 돌려준다. */
    private String reservation(long customer, long store, LocalDateTime startUtc, String status) {
        String no = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, NOW(6))
                """, no, store, customer, startUtc, status);
        return no;
    }

    private long store(String name, String category, int x) {
        return insert("INSERT INTO store (region_id, name, category, alley, join_status, map_x, map_y) VALUES ("
                + region + ", '" + name + "', '" + category + "', 'center', 'approved', " + x + ", 0)");
    }

    private static String id(long value) {
        return String.valueOf(value);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

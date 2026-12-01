package com.alleycrm.recommend.visitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * 로그인한 상태에서 처음 남기는 탐색 기록의 방문자(CONTRACTS_API 3.3, FR-CRS-07). 쿠키 없이 로그인하면(새 브라우저 · 로그아웃 뒤 다시
 * 로그인) 로그인 때 이을 방문자가 없어, 그 뒤 탐색이 회원에 이어지지 않던 것의 회귀 테스트. 기존 연결 규칙(로그인 · 로그아웃 · 다른
 * 회원)은 그대로인지 함께 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class VisitorLoginLinkTest {

    static final String PASSWORD = "password1";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AccountService accountService;

    long regionId;
    long storeId;
    String memberA;
    long customerA;
    String memberB;
    long customerB;
    String owner;
    final List<String> anonIds = new ArrayList<>();

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO region (name) VALUES ('로그인 방문자 권역')");
        regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, capacity_per_slot)
                VALUES (?, '로그인 방문자 가게', 'cafe', 'center', 'approved', '10:00', '22:00', 5)
                """, regionId);
        storeId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        memberA = "vlla" + System.nanoTime();
        customerA = customerOf(accountService.signupCustomer(memberA, PASSWORD, "회원A", null, null).id());
        memberB = "vllb" + System.nanoTime();
        customerB = customerOf(accountService.signupCustomer(memberB, PASSWORD, "회원B", null, null).id());
        owner = "vllo" + System.nanoTime();
        accountService.createOwner(storeId, owner, PASSWORD);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM recommendation_feedback WHERE exposure_id IN (SELECT id FROM recommendation_exposure WHERE base_store_id = ?)", storeId);
        jdbc.update("DELETE FROM recommendation_exposure WHERE base_store_id = ?", storeId);
        jdbc.update("DELETE FROM store_click WHERE store_id = ?", storeId);
        for (String anonId : anonIds) {
            jdbc.update("DELETE FROM visitor WHERE anon_id = ?", anonId);
        }
        jdbc.update("DELETE FROM visitor WHERE customer_id IN (?, ?)", customerA, customerB);
        List<Long> guests = jdbc.queryForList("SELECT customer_id FROM reservation WHERE store_id = ?", Long.class, storeId);
        jdbc.update("DELETE FROM reservation WHERE store_id = ?", storeId);
        for (long g : guests) {
            jdbc.update("DELETE FROM visitor WHERE customer_id = ?", g);
            jdbc.update("DELETE FROM customer WHERE id = ? AND type = 'guest'", g);
        }
        jdbc.update("DELETE FROM customer WHERE id IN (?, ?)", customerA, customerB);
        jdbc.update("DELETE FROM account WHERE login_id LIKE 'vll%'");
        jdbc.update("DELETE FROM store WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM region WHERE id = ?", regionId);
    }

    @Test
    void 쿠키_없이_로그인한_회원의_첫_탐색_기록은_그_회원에_이어진다() throws Exception {
        MockHttpSession session = login(memberA, null);

        String anonId = click(session, null);

        assertThat(anonId).as("새로 발급").isNotNull();
        assertThat(linkedCustomer(anonId)).isEqualTo(customerA);
        assertThat(linkedAtSet(anonId)).isTrue();
        // 같은 쿠키로 이어서 남기면 같은 방문자
        assertThat(click(session, anonId)).isNull();
        assertThat(clicks(anonId)).isEqualTo(2);
    }

    @Test
    void 로그인_안_한_첫_탐색_기록은_익명_방문자다() throws Exception {
        String anonId = click(null, null);

        assertThat(linkedCustomer(anonId)).isNull();
    }

    @Test
    void 로그인_전_방문자는_로그인_때_이어지고_로그인_뒤에도_같은_방문자다() throws Exception {
        String anonId = click(null, null);
        MockHttpSession session = login(memberA, anonId);

        assertThat(click(session, anonId)).as("새로 발급하지 않음").isNull();
        assertThat(linkedCustomer(anonId)).isEqualTo(customerA);
        assertThat(clicks(anonId)).isEqualTo(2);
    }

    @Test
    void 로그아웃_뒤_다른_회원으로_로그인해도_기록이_섞이지_않는다() throws Exception {
        MockHttpSession a = login(memberA, null);
        String visitorA = click(a, null);
        MockHttpServletResponse out = mvc.perform(withVisitor(post("/api/v1/auth/logout").session(a), visitorA))
                .andExpect(status().isNoContent()).andReturn().getResponse();
        assertThat(out.getCookie(VisitorCookie.NAME).getMaxAge()).isZero(); // 로그아웃은 쿠키를 지운다(그대로)

        // 로그아웃 뒤 익명 탐색은 새 익명 방문자
        String anonymous = click(null, null);
        assertThat(anonymous).isNotEqualTo(visitorA);
        assertThat(linkedCustomer(anonymous)).isNull();

        // 그 브라우저에서 B가 로그인하면 익명 방문자는 B에 이어지고, A의 방문자 · 기록은 그대로
        MockHttpSession b = login(memberB, anonymous);
        assertThat(click(b, anonymous)).isNull();
        assertThat(linkedCustomer(anonymous)).isEqualTo(customerB);
        assertThat(linkedCustomer(visitorA)).isEqualTo(customerA);
        assertThat(clicks(visitorA)).isEqualTo(1);
        assertThat(clicks(anonymous)).isEqualTo(2);

        // 쿠키 없이 B가 다시 로그인한 다른 브라우저도 B의 새 방문자
        MockHttpSession b2 = login(memberB, null);
        String visitorB2 = click(b2, null);
        assertThat(visitorB2).isNotIn(visitorA, anonymous);
        assertThat(linkedCustomer(visitorB2)).isEqualTo(customerB);
    }

    @Test
    void 쿠키_없이_로그인해_생긴_방문자의_노출은_그_회원만_자기_것으로_다룬다() throws Exception {
        MockHttpSession a = login(memberA, null);
        String visitorA = click(a, null);
        long exposure = exposureOf(visitorA);

        // A가 다른 브라우저(쿠키 없음)에서 로그인해도 A에 이어진 방문자의 노출이라 거절할 수 있다(3.11 소유 확인)
        feedback(login(memberA, null), null, exposure).andExpect(status().isNoContent());
        // B는 A의 노출을 다룰 수 없다(존재를 숨김)
        feedback(login(memberB, null), null, exposure).andExpect(status().isNotFound());
        // 로그인하지 않은 다른 브라우저도 마찬가지
        feedback(null, null, exposure).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recommendation_feedback WHERE exposure_id = ?", Integer.class,
                exposure)).isEqualTo(1);
    }

    @Test
    void 로그인한_상태에서_서버에_없는_쿠키면_새_방문자를_그_회원에_잇는다() throws Exception {
        MockHttpSession session = login(memberA, null);

        String anonId = click(session, UUID.randomUUID().toString());

        assertThat(anonId).isNotNull();
        assertThat(linkedCustomer(anonId)).isEqualTo(customerA);
    }

    @Test
    void 사장님_로그인_상태의_첫_탐색_기록은_잇지_않는다() throws Exception {
        MockHttpSession session = login(owner, null);

        String anonId = click(session, null);

        assertThat(linkedCustomer(anonId)).isNull();
    }

    @Test
    void 비회원_제한_세션의_첫_탐색_기록은_잇지_않는다_예약_신청_때만_잇는다() throws Exception {
        long guest = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '비회원', '01077771234')");
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES ('VLLGUEST', ?, ?, '2026-12-20 03:00:00', 2, 'confirmed', '2026-12-01 03:00:00')
                """, storeId, guest);
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/v1/guest/lookup").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reservationNo\":\"VLLGUEST\",\"phone\":\"01077771234\"}"))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);

        String anonId = click(session, null);

        assertThat(linkedCustomer(anonId)).isNull();
    }

    /** 가게 클릭 한 번. 응답에서 새로 발급한 방문자 쿠키 값(없으면 null). */
    private String click(MockHttpSession session, String anonId) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/store-clicks").contentType(MediaType.APPLICATION_JSON)
                .content("{\"storeId\":\"" + storeId + "\"}");
        if (session != null) {
            request = request.session(session);
        }
        MockHttpServletResponse response = mvc.perform(withVisitor(request, anonId)).andExpect(status().isNoContent())
                .andReturn().getResponse();
        Cookie issued = response.getCookie(VisitorCookie.NAME);
        if (issued == null) {
            return null;
        }
        anonIds.add(issued.getValue());
        return issued.getValue();
    }

    /** 그 방문자의 노출 한 건(기록 경로는 RecommendationApiTest가 본다. 여기서는 소유 확인만). */
    private long exposureOf(String anonId) {
        jdbc.update("""
                INSERT INTO recommendation_exposure (visitor_id, display_id, base_store_id, recommended_store_id, `rank`, page,
                                                     badge, shown_at)
                SELECT id, ?, ?, ?, 1, 0, 'local_popular', UTC_TIMESTAMP(6) FROM visitor WHERE anon_id = ?
                """, UUID.randomUUID().toString(), storeId, storeId, anonId);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private org.springframework.test.web.servlet.ResultActions feedback(MockHttpSession session, String anonId, long exposure)
            throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/recommendation-feedback").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"reject\",\"exposureIds\":[\"" + exposure + "\"]}");
        if (session != null) {
            request = request.session(session);
        }
        return mvc.perform(withVisitor(request, anonId));
    }

    private MockHttpSession login(String loginId, String anonId) throws Exception {
        return (MockHttpSession) mvc.perform(withVisitor(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"), anonId))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    /** TestCsrf는 요청 쿠키를 CSRF 쿠키로 바꿔 놓으므로, 그 뒤에 방문자 쿠키를 더한다 */
    private MockHttpServletRequestBuilder withVisitor(MockHttpServletRequestBuilder request, String anonId) throws Exception {
        RequestPostProcessor csrf = TestCsrf.csrf(mvc);
        return request.with(r -> {
            MockHttpServletRequest withCsrf = csrf.postProcessRequest(r);
            if (anonId == null) {
                return withCsrf;
            }
            Cookie[] cookies = withCsrf.getCookies() == null ? new Cookie[0] : withCsrf.getCookies();
            Cookie[] all = Arrays.copyOf(cookies, cookies.length + 1);
            all[cookies.length] = new Cookie(VisitorCookie.NAME, anonId);
            withCsrf.setCookies(all);
            return withCsrf;
        });
    }

    private Long linkedCustomer(String anonId) {
        return jdbc.queryForObject("SELECT customer_id FROM visitor WHERE anon_id = ?", Long.class, anonId);
    }

    private boolean linkedAtSet(String anonId) {
        return jdbc.queryForObject("SELECT linked_at IS NOT NULL FROM visitor WHERE anon_id = ?", Boolean.class, anonId);
    }

    private int clicks(String anonId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM store_click s JOIN visitor v ON v.id = s.visitor_id WHERE v.anon_id = ?",
                Integer.class, anonId);
    }

    private long customerOf(long accountId) {
        return jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, accountId);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

package com.alleycrm.store;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

/** C27 가게 대표 메뉴 공개 조회(#508, FR-STO-02 #10 ~ #12). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class StoreMenuApiTest {

    static final String PATH = "/api/v1/stores/{storeId}/menu-items";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AccountService accountService;

    long regionId;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO region (name) VALUES ('메뉴 테스트 권역')");
        regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM customer WHERE account_id IN (SELECT id FROM account WHERE login_id LIKE 'menuuser%')");
        jdbc.update("DELETE FROM account WHERE login_id LIKE 'menuuser%'");
        jdbc.update("DELETE FROM store WHERE region_id = ?", regionId);
        jdbc.update("DELETE FROM region WHERE id = ?", regionId);
    }

    @Test
    void FR_STO_02_10_로그인_없이_저장_순서대로_가격_사진이_없으면_null() throws Exception {
        long store = store("approved", """
                [{"name": "아이스 아메리카노", "price": 4000, "imageKey": "americano-v1.webp"},
                 {"name": "카페라떼", "price": 4500},
                 {"name": "원두 샘플러", "price": null, "imageKey": null},
                 {"name": "물", "price": 0}]
                """);

        mvc.perform(get(PATH, store))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(4))
                .andExpect(jsonPath("$.items[0].name").value("아이스 아메리카노"))
                .andExpect(jsonPath("$.items[0].price").value(4000))
                .andExpect(jsonPath("$.items[0].imageUrl").value("/images/menus/americano-v1.webp"))
                .andExpect(jsonPath("$.items[1].name").value("카페라떼"))
                .andExpect(jsonPath("$.items[1].imageUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[2].price").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[3].price").value(0)); // 0은 등록값
    }

    @Test
    void 이름이_없거나_가격이_음수_정수가_아닌_항목은_빼고_사진_이름_형식이_틀리면_null() throws Exception {
        long store = store("approved", """
                [{"price": 1000},
                 {"name": "  ", "price": 1000},
                 {"name": "음수", "price": -1},
                 {"name": "소수", "price": 1000.5},
                 {"name": "문자 가격", "price": "1000"},
                 {"name": "경로 조작", "price": 1000, "imageKey": "../secret.webp"},
                 {"name": "외부 주소", "price": 1000, "imageKey": "https://evil.example/a.webp"},
                 {"name": "대문자 · 다른 형식", "price": 1000, "imageKey": "Latte.PNG"},
                 {"name": "정상", "price": 1000, "imageKey": "latte-2.webp"}]
                """);

        mvc.perform(get(PATH, store))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].name").value(Matchers.contains("경로 조작", "외부 주소", "대문자 · 다른 형식", "정상")))
                .andExpect(jsonPath("$.items[0].imageUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[1].imageUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[2].imageUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[3].imageUrl").value("/images/menus/latte-2.webp"));
    }

    @Test
    void FR_STO_02_11_메뉴가_없으면_빈_목록이고_탈퇴_신청_중인_가게도_보인다() throws Exception {
        mvc.perform(get(PATH, store("approved", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get(PATH, store("approved", "[]")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get(PATH, store("withdraw_requested", "[{\"name\": \"남은 메뉴\", \"price\": 3000}]")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("남은 메뉴"));
    }

    @Test
    void FR_STO_02_12_참여_가게가_아니거나_없는_가게는_404() throws Exception {
        String menu = "[{\"name\": \"숨길 메뉴\", \"price\": 3000}]";
        for (String joinStatus : new String[] {"requested", "rejected", "withdrawn"}) {
            mvc.perform(get(PATH, store(joinStatus, menu)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("not_found"));
        }
        mvc.perform(get(PATH, 999_999_999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("not_found"));
    }

    @Test
    void 숫자가_아닌_가게_ID는_예약_가능_시간과_같은_400() throws Exception {
        mvc.perform(get(PATH, "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("invalid"));
        mvc.perform(get("/api/v1/stores/{storeId}/available-slots", "abc").param("date", "2026-12-10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("invalid"));
    }

    @Test
    void 회원도_비회원과_같은_응답을_받는다() throws Exception {
        long store = store("approved", "[{\"name\": \"아메리카노\", \"price\": 4000}]");
        String loginId = "menuuser" + System.nanoTime();
        accountService.signupCustomer(loginId, "password1", "회원", null, null);
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"password1\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);

        mvc.perform(get(PATH, store).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("아메리카노"));
    }

    private long store(String joinStatus, String menuItems) {
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, menu_items)
                VALUES (?, '메뉴 가게', 'cafe', 'center', ?, '10:00', '22:00', ?)
                """, regionId, joinStatus, menuItems);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

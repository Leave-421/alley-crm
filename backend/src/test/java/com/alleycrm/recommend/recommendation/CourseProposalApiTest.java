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
import com.alleycrm.common.time.AppClock;
import com.alleycrm.setting.SettingKey;
import com.alleycrm.setting.SettingService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 정식 코스 제안 API(CONTRACTS_API 3.1, FR-CRS-02 · FR-ANL-06). 기준 가게 · 기준 시각 · 같은 날은 기준 예약에서 정한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class CourseProposalApiTest {

    private static final String PASSWORD = "password1";
    /** 2026-12-04 19:00 KST. 신청 마감은 2026-12-05 00:00 KST = 2026-12-04T15:00Z. */
    private static final LocalDateTime BASE_START_UTC = LocalDateTime.of(2026, 12, 4, 10, 0);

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

    @Autowired
    AppClock clock;

    long region;
    long base;
    long dessert;
    long pub;
    long bookstore;
    long memberCustomer;
    long baseReservation;
    MockHttpSession member;

    @BeforeEach
    void seed() throws Exception {
        region = insert("INSERT INTO region (name) VALUES ('코스 제안 권역')");
        base = store("기준 카페", "cafe", 0);
        dessert = store("구름 디저트", "dessert", 10);
        pub = store("달빛 포차", "pub", 50);
        bookstore = store("책갈피", "bookstore", 120);
        String loginId = "c" + System.nanoTime();
        long accountId = accounts.signupCustomer(loginId, PASSWORD, "회원", null, null).id();
        memberCustomer = jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, accountId);
        baseReservation = reservation(memberCustomer, base, BASE_START_UTC, "confirmed");
        member = login(loginId);
    }

    @Test
    void 기준_가게와_기준_시각은_그_예약에서_정하고_신청_마감을_준다() throws Exception {
        proposals(member, baseReservation, 0)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.baseReservationId").value(String.valueOf(baseReservation)))
                .andExpect(jsonPath("$.baseStoreId").value(String.valueOf(base)))
                .andExpect(jsonPath("$.baseTime").value("2026-12-04T10:00:00Z"))
                .andExpect(jsonPath("$.applyDeadline").value("2026-12-04T15:00:00Z"))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.pageCount").value(1))
                .andExpect(jsonPath("$.items[*].rank").value(Matchers.contains(1, 2, 3)))
                .andExpect(jsonPath("$.items[0].badge").isString())
                .andExpect(jsonPath("$.items[0].reasonText").isString())
                .andExpect(jsonPath("$.baseTimeSource").doesNotExist());
    }

    @Test
    void 지역_인기_가게가_있으면_공공데이터_출처와_기준_기간을_준다_NFR_10_2() throws Exception {
        publicStats();

        proposals(member, baseReservation, 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.everyItem(Matchers.is("local_popular"))))
                .andExpect(jsonPath("$.publicData.source").value("서울시 상권분석서비스 추정매출-상권 (OA-15572)"))
                .andExpect(jsonPath("$.publicData.period").value("2025년 4분기"));
    }

    @Test
    void 제안할_가게가_없으면_빈_목록_묶음_0개이고_publicData는_null() throws Exception {
        publicStats();
        jdbc.update("UPDATE store SET business_status = 'paused' WHERE id IN (?, ?, ?)", dessert, pub, bookstore);

        proposals(member, baseReservation, 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.pageCount").value(0))
                .andExpect(jsonPath("$.publicData").value(Matchers.nullValue()));
    }

    /** 이 테스트 트랜잭션 안에서만 공공데이터 출처를 정해 둔다(끝나면 되돌아감). */
    private void publicStats() {
        jdbc.update("DELETE FROM public_stat");
        jdbc.update("""
                INSERT INTO public_stat (kind, category_to, value, source, period)
                VALUES ('attractiveness', 'dessert', 0.6, '서울시 상권분석서비스 추정매출-상권 (OA-15572)', '2025년 4분기')
                """);
    }

    @Test
    void 같은_날_제외는_기준_예약_날짜로_한다() throws Exception {
        reservation(memberCustomer, dessert, BASE_START_UTC.plusHours(2), "requested"); // 같은 KST 날짜
        reservation(memberCustomer, pub, BASE_START_UTC.plusDays(6), "confirmed"); // 다른 날

        List<String> ids = storeIds(proposals(member, baseReservation, 0).andExpect(status().isOk()));

        assertThat(ids).doesNotContain(String.valueOf(dessert), String.valueOf(base))
                .contains(String.valueOf(pub), String.valueOf(bookstore));
    }

    @Test
    void 묶음은_설정값만큼_끝까지_보면_처음으로_돌아온다() throws Exception {
        settings.set(region, SettingKey.RECOMMEND_COUNT, "2");

        proposals(member, baseReservation, 1).andExpect(jsonPath("$.pageCount").value(2))
                .andExpect(jsonPath("$.items[0].rank").value(3));
        proposals(member, baseReservation, 2).andExpect(jsonPath("$.page").value(0));
    }

    @Test
    void 정식_제안도_방문_기반을_먼저_유형_안_순위로_묶는다_E22() throws Exception {
        long noodle = store("골목 국수", "restaurant", 80);
        for (int i = 0; i < 10; i++) { // 손님 10명이 같은 날 기준 가게 → 달빛 포차: 달빛 포차만 방문 데이터 기반
            long customer = insert("INSERT INTO customer (type) VALUES ('member')");
            reservation(customer, base, LocalDateTime.of(2026, 10, 2, 3, 0), "visited");
            reservation(customer, pub, LocalDateTime.of(2026, 10, 2, 5, 0), "visited");
        }

        proposals(member, baseReservation, 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pageCount").value(2))
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("visit_data", "local_popular", "local_popular")))
                .andExpect(jsonPath("$.items[0].store.id").value(String.valueOf(pub)))
                .andExpect(jsonPath("$.items[*].rank").value(Matchers.contains(1, 1, 2)));
        List<String> cycle = new ArrayList<>(storeIds(proposals(member, baseReservation, 0)));
        cycle.addAll(storeIds(proposals(member, baseReservation, 1)
                .andExpect(jsonPath("$.items[*].badge").value(Matchers.contains("local_popular")))
                .andExpect(jsonPath("$.items[*].rank").value(Matchers.contains(3)))));
        assertThat(cycle).doesNotHaveDuplicates().containsExactlyInAnyOrder(String.valueOf(dessert), String.valueOf(pub),
                String.valueOf(bookstore), String.valueOf(noodle));
    }

    @Test
    void 남의_예약이나_없는_예약은_404_값이_틀리면_400() throws Exception {
        long other = insert("INSERT INTO customer (type) VALUES ('member')");
        long othersReservation = reservation(other, base, BASE_START_UTC, "confirmed");

        for (long id : new long[] {othersReservation, 999_999_999L}) {
            proposals(member, id, 0).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("not_found"));
            record(member, id, List.of(dessert)).andExpect(status().isNotFound());
        }
        for (String q : new String[] {"", "baseReservationId=abc", "baseReservationId=" + baseReservation + "&page=-1"}) {
            mvc.perform(get("/api/v1/course-proposals?" + q).session(member))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("invalid"));
        }
        assertThat(count(othersReservation)).isZero();
    }

    @Test
    void 비로그인은_401_사장님은_403() throws Exception {
        mvc.perform(get("/api/v1/course-proposals").param("baseReservationId", String.valueOf(baseReservation)))
                .andExpect(status().isUnauthorized());
        String ownerId = "o" + System.nanoTime();
        accounts.createOwner(base, ownerId, PASSWORD);
        MockHttpSession owner = login(ownerId);

        proposals(owner, baseReservation, 0).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        record(owner, baseReservation, List.of(dessert)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden_role"));
    }

    @Test
    void 표시_기록은_조합당_1건이고_다시_보내면_같은_ID와_처음_시각을_준다_FR_CRS_02_3() throws Exception {
        JsonNode first = items(record(member, baseReservation, List.of(dessert, pub)).andExpect(status().isOk()));
        JsonNode again = items(record(member, baseReservation, List.of(pub, bookstore)).andExpect(status().isOk()));

        assertThat(first.get(0).get("storeId").asString()).isEqualTo(String.valueOf(dessert));
        assertThat(first.get(1).get("firstShownAt").asString()).endsWith("Z");
        assertThat(again.get(0).get("courseProposalId").asString()).isEqualTo(first.get(1).get("courseProposalId").asString());
        assertThat(again.get(0).get("firstShownAt").asString()).isEqualTo(first.get(1).get("firstShownAt").asString());
        assertThat(again.get(1).get("courseProposalId").asString())
                .isNotIn(first.get(0).get("courseProposalId").asString(), first.get(1).get("courseProposalId").asString());
        assertThat(count(baseReservation)).isEqualTo(3); // 리롤로 처음 나온 책갈피만 새로
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recommendation_exposure WHERE base_store_id = ?",
                Integer.class, base)).isZero(); // 탐색 노출은 남기지 않는다
    }

    @Test
    void 후보가_아닌_가게가_있으면_409이고_아무것도_기록하지_않는다() throws Exception {
        reservation(memberCustomer, dessert, BASE_START_UTC.plusHours(2), "requested"); // 같은 날 예약 → 후보 아님

        record(member, baseReservation, List.of(pub, dessert))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        record(member, baseReservation, List.of(base)).andExpect(status().isConflict());
        assertThat(count(baseReservation)).isZero();
    }

    @Test
    void 표시_기록_값이_틀리면_400_CSRF가_없으면_403() throws Exception {
        record(member, baseReservation, List.of()).andExpect(status().isBadRequest());
        record(member, baseReservation, List.of(dessert, dessert)).andExpect(status().isBadRequest());
        record(member, baseReservation, List.of(dessert, pub, bookstore, base)).andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/course-proposals").session(member).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseReservationId\":\"" + baseReservation + "\",\"storeIds\":[\"" + dessert + "\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("csrf_invalid"));
        assertThat(count(baseReservation)).isZero();
    }

    @Test
    void 탈퇴_신청_중인_가게는_새_제안에서_빠지고_이미_남은_제안은_그대로다() throws Exception {
        record(member, baseReservation, List.of(pub)).andExpect(status().isOk()); // 신청 전 제안

        jdbc.update("UPDATE store SET join_status = 'withdraw_requested' WHERE id = ?", pub);

        assertThat(storeIds(proposals(member, baseReservation, 0).andExpect(status().isOk())))
                .containsExactlyInAnyOrder(String.valueOf(dessert), String.valueOf(bookstore));
        record(member, baseReservation, List.of(dessert, pub)).andExpect(status().isConflict());
        assertThat(count(baseReservation)).isEqualTo(1); // 과거 제안(수락률 분모)은 지우지 않는다
    }

    @Test
    void 기준_예약의_가게가_탈퇴_신청_중이어도_다른_가게를_제안한다() throws Exception {
        jdbc.update("UPDATE store SET join_status = 'withdraw_requested' WHERE id = ?", base);

        assertThat(storeIds(proposals(member, baseReservation, 0).andExpect(status().isOk())))
                .containsExactlyInAnyOrder(String.valueOf(dessert), String.valueOf(pub), String.valueOf(bookstore));
        record(member, baseReservation, List.of(dessert)).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"requested", "confirmed", "visited", "canceled"})
    void 상태와_관계없이_본인의_공개_가게_예약은_정식_제안_조회와_기록을_허용한다(String reservationStatus) throws Exception {
        jdbc.update("UPDATE reservation SET status = ? WHERE id = ?", reservationStatus, baseReservation);

        proposals(member, baseReservation, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.baseStoreId").value(String.valueOf(base)));
        assertThat(count(baseReservation)).isZero();
        record(member, baseReservation, List.of(dessert)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].storeId").value(String.valueOf(dessert)));
        assertThat(count(baseReservation)).isEqualTo(1);
    }

    @Test
    void 비공개_기준_가게의_예약은_조회와_기록이_404다() throws Exception {
        jdbc.update("UPDATE store SET join_status = 'requested' WHERE id = ?", base);

        proposals(member, baseReservation, 0).andExpect(status().isNotFound());
        record(member, baseReservation, List.of(dessert)).andExpect(status().isNotFound());
        assertThat(count(baseReservation)).isZero();
    }

    @Test
    void 조회_후_기준일에_휴업하는_후보가_생기면_묶음은_409이고_재조회한_카드만_기록한다() throws Exception {
        clock.setTo(Instant.parse("2026-12-01T01:00:00Z"));
        try {
            assertThat(storeIds(proposals(member, baseReservation, 0).andExpect(status().isOk())))
                    .containsExactlyInAnyOrder(String.valueOf(dessert), String.valueOf(pub), String.valueOf(bookstore));
            jdbc.update("UPDATE store SET closure_start_date = '2026-12-04', closure_expected_end_date = '2026-12-06' WHERE id = ?", pub);
            jdbc.update("UPDATE store SET reservation_enabled = FALSE WHERE id = ?", bookstore);

            record(member, baseReservation, List.of(dessert, pub, bookstore)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("conflict"));
            assertThat(count(baseReservation)).isZero();
            assertThat(storeIds(proposals(member, baseReservation, 0).andExpect(status().isOk())))
                    .containsExactly(String.valueOf(dessert));
            record(member, baseReservation, List.of(dessert)).andExpect(status().isOk());
            assertThat(count(baseReservation)).isEqualTo(1);
        } finally {
            clock.reset();
        }
    }

    @Test
    void 리롤은_새_후보만_추가하고_첫_묶음을_다시_표시하면_같은_ID를_쓴다() throws Exception {
        store("리롤 가게 A", "pub", 200);
        store("리롤 가게 B", "cafe", 230);
        var first = storeIds(proposals(member, baseReservation, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.pageCount").value(2))).stream().map(Long::parseLong).toList();
        var next = storeIds(proposals(member, baseReservation, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))).stream().map(Long::parseLong).toList();
        assertThat(first).hasSize(3);
        assertThat(next).hasSize(2).doesNotContainAnyElementsOf(first);
        assertThat(count(baseReservation)).isZero();

        JsonNode displayed = items(record(member, baseReservation, first).andExpect(status().isOk()));
        record(member, baseReservation, next).andExpect(status().isOk());
        var refreshed = storeIds(proposals(member, baseReservation, 0).andExpect(status().isOk()))
                .stream().map(Long::parseLong).toList();
        assertThat(refreshed).isEqualTo(first);
        assertThat(items(record(member, baseReservation, refreshed).andExpect(status().isOk()))).isEqualTo(displayed);
        assertThat(count(baseReservation)).isEqualTo(5);
    }

    // ---- 비회원 제한 세션(C13, 3.1 「손님 식별에 따른 차이」) ----

    @Test
    void 비회원은_자기_예약과_같은_전화번호의_다른_비회원_예약으로_조회하고_기록한다() throws Exception {
        String phone = phone();
        long guest = guestCustomer(phone);
        long own = reservation(guest, base, BASE_START_UTC, "confirmed");
        long sibling = reservation(guestCustomer(phone), base, BASE_START_UTC.plusDays(3), "requested"); // 손님 ID가 다른 같은 전화번호
        MockHttpSession session = lookup(own, phone);

        for (long id : new long[] {own, sibling}) {
            proposals(session, id, 0).andExpect(status().isOk())
                    .andExpect(jsonPath("$.baseReservationId").value(String.valueOf(id)))
                    .andExpect(jsonPath("$.baseStoreId").value(String.valueOf(base)));
            assertThat(count(id)).isZero(); // 조회는 기록하지 않는다
            record(session, id, List.of(dessert)).andExpect(status().isOk());
        }
        proposals(session, own, 0).andExpect(jsonPath("$.baseTime").value("2026-12-04T10:00:00Z"))
                .andExpect(jsonPath("$.applyDeadline").value("2026-12-04T15:00:00Z"));
        proposals(session, sibling, 0).andExpect(jsonPath("$.baseTime").value("2026-12-07T10:00:00Z"));
        assertThat(count(own)).isEqualTo(1);
        assertThat(count(sibling)).isEqualTo(1);
    }

    @Test
    void 비회원은_다른_전화번호_예약과_회원_예약을_404로_본다() throws Exception {
        String phone = phone();
        MockHttpSession session = lookup(reservation(guestCustomer(phone), base, BASE_START_UTC, "confirmed"), phone);
        long otherPhone = reservation(guestCustomer(phone()), base, BASE_START_UTC, "confirmed");
        long purgedSamePhone = reservation(guestCustomer(phone), base, BASE_START_UTC, "confirmed");
        jdbc.update("UPDATE customer SET purged_at = '2026-11-01 00:00:00' WHERE id = "
                + "(SELECT customer_id FROM reservation WHERE id = ?)", purgedSamePhone);

        for (long id : new long[] {otherPhone, baseReservation, purgedSamePhone, 999_999_999L}) {
            proposals(session, id, 0).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("not_found"));
            record(session, id, List.of(dessert)).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("not_found"));
            assertThat(count(id)).isZero();
        }
        // 요청 인자의 전화번호로 요청자를 바꾸지 않는다
        mvc.perform(get("/api/v1/course-proposals").session(session).param("baseReservationId", String.valueOf(otherPhone))
                        .param("phone", phone).param("guestPhone", phone))
                .andExpect(status().isNotFound());
    }

    @Test
    void 비회원은_그_전화번호의_같은_날_예약을_빼고_기준_시각은_예약_시각이다() throws Exception {
        String phone = phone();
        long own = reservation(guestCustomer(phone), base, BASE_START_UTC, "confirmed");
        reservation(guestCustomer(phone), dessert, BASE_START_UTC.plusHours(2), "requested"); // 같은 전화번호 · 같은 날
        reservation(guestCustomer(phone()), pub, BASE_START_UTC.plusHours(1), "requested"); // 다른 전화번호는 빼지 않음
        MockHttpSession session = lookup(own, phone);

        assertThat(storeIds(proposals(session, own, 0).andExpect(status().isOk())
                        .andExpect(jsonPath("$.baseTime").value("2026-12-04T10:00:00Z"))))
                .containsExactlyInAnyOrder(String.valueOf(pub), String.valueOf(bookstore));
        record(session, own, List.of(pub, dessert)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        record(session, own, List.of(base)).andExpect(status().isConflict());
        assertThat(count(own)).isZero(); // 부분 저장 없음
    }

    @Test
    void 비회원_표시_기록도_조합당_1건이다() throws Exception {
        String phone = phone();
        long own = reservation(guestCustomer(phone), base, BASE_START_UTC, "confirmed");
        MockHttpSession session = lookup(own, phone);

        JsonNode first = items(record(session, own, List.of(dessert, pub)).andExpect(status().isOk()));
        JsonNode again = items(record(session, own, List.of(pub)).andExpect(status().isOk()));

        assertThat(again.get(0).get("courseProposalId").asString()).isEqualTo(first.get(1).get("courseProposalId").asString());
        assertThat(again.get(0).get("firstShownAt").asString()).isEqualTo(first.get(1).get("firstShownAt").asString());
        assertThat(count(own)).isEqualTo(2);
    }

    @Test
    void 비회원_표시_기록도_CSRF가_없으면_403() throws Exception {
        String phone = phone();
        long own = reservation(guestCustomer(phone), base, BASE_START_UTC, "confirmed");
        MockHttpSession session = lookup(own, phone);

        mvc.perform(post("/api/v1/course-proposals").session(session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseReservationId\":\"" + own + "\",\"storeIds\":[\"" + dessert + "\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("csrf_invalid"));
        assertThat(count(own)).isZero();
    }

    @Test
    void 비회원_정식_제안은_같은_예약을_기준으로_여는_지도_추천과_같은_계산이다() throws Exception {
        clock.setTo(java.time.Instant.parse("2026-12-01T01:00:00Z")); // 기준 예약(12-04)이 아직 앞에 있다
        try {
            String phone = phone();
            jdbc.update("INSERT INTO customer (type, name, phone, gender, age_group) VALUES ('guest', '비회원', ?, 'female', 'age_20_or_under')",
                    phone);
            long own = reservation(jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class), base, BASE_START_UTC, "confirmed");
            MockHttpSession session = lookup(own, phone);

            JsonNode map = json.readTree(mvc.perform(get("/api/v1/recommendations").session(session)
                    .param("baseStoreId", String.valueOf(base))).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString());
            JsonNode course = json.readTree(proposals(session, own, 0).andReturn().getResponse().getContentAsString());

            assertThat(map.get("baseTimeSource").asString()).isEqualTo("reservation");
            assertThat(map.get("baseTime").asString()).isEqualTo(course.get("baseTime").asString());
            assertThat(map.get("items").toString()).isEqualTo(course.get("items").toString());
        } finally {
            clock.reset();
        }
    }

    @Test
    void 비회원_제한_세션은_다른_로그인_필요_API에서_그대로_403이다() throws Exception {
        String phone = phone();
        MockHttpSession session = lookup(reservation(guestCustomer(phone), base, BASE_START_UTC, "confirmed"), phone);

        for (String path : new String[] {"/api/v1/coupons/mine", "/api/v1/reservations/mine"}) {
            mvc.perform(get(path).session(session)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        }
    }

    @Test
    void 상인회는_403() throws Exception {
        String associationId = "a" + System.nanoTime();
        accounts.createAssociation(region, associationId, PASSWORD);
        MockHttpSession association = login(associationId);

        proposals(association, baseReservation, 0).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        record(association, baseReservation, List.of(dessert)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        assertThat(count(baseReservation)).isZero();
    }

    @Test
    void 비로그인_표시_기록은_401() throws Exception {
        mvc.perform(post("/api/v1/course-proposals").with(TestCsrf.csrf(mvc)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseReservationId\":\"" + baseReservation + "\",\"storeIds\":[\"" + dessert + "\"]}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));
        assertThat(count(baseReservation)).isZero();
    }

    // ---- 준비 ----

    private static String phone() {
        return "0108" + String.format("%07d", System.nanoTime() % 10_000_000);
    }

    private long guestCustomer(String phone) {
        jdbc.update("INSERT INTO customer (type, name, phone) VALUES ('guest', '비회원', ?)", phone);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 예약번호 + 전화번호로 시작한 비회원 제한 세션(C13). */
    private MockHttpSession lookup(long reservationId, String phone) throws Exception {
        String no = jdbc.queryForObject("SELECT reservation_no FROM reservation WHERE id = ?", String.class, reservationId);
        return (MockHttpSession) mvc.perform(post("/api/v1/guest/lookup").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reservationNo\":\"" + no + "\",\"phone\":\"" + phone + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private ResultActions proposals(MockHttpSession session, long reservationId, int page) throws Exception {
        return mvc.perform(get("/api/v1/course-proposals").param("baseReservationId", String.valueOf(reservationId))
                .param("page", String.valueOf(page)).session(session));
    }

    private ResultActions record(MockHttpSession session, long reservationId, List<Long> storeIds) throws Exception {
        String ids = String.join(",", storeIds.stream().map(id -> "\"" + id + "\"").toList());
        return mvc.perform(post("/api/v1/course-proposals").session(session).with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"baseReservationId\":\"" + reservationId + "\",\"storeIds\":[" + ids + "]}"));
    }

    private JsonNode items(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).get("items");
    }

    private List<String> storeIds(ResultActions result) throws Exception {
        return items(result).valueStream().map(i -> i.get("store").get("id").asString()).toList();
    }

    private int count(long reservationId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM course_proposal WHERE base_reservation_id = ?", Integer.class,
                reservationId);
    }

    private long reservation(long customer, long store, LocalDateTime startUtc, String status) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, ?)
                """, "R" + UUID.randomUUID().toString().substring(0, 12), store, customer, startUtc, status,
                startUtc.minusDays(1));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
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

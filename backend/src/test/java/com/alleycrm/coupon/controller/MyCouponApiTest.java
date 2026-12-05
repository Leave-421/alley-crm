package com.alleycrm.coupon.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.coupon.repository.MyCouponReader;
import com.alleycrm.coupon.service.CouponExpiryService;
import jakarta.persistence.EntityManagerFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 회원 쿠폰 목록(E24 #403, CONTRACTS_API 「회원 쿠폰 목록」). {@code GET /api/v1/coupons/mine}.
 *
 * <p>준비 데이터는 실제 흐름에서 생길 수 있는 시각만 쓴다: 행사 확정 → 다운로드(같은 행사는 30 × 24시간 간격, 적용 중이면 못 받음) →
 * 기한 안 예약 신청(신청 단계 90에서 적용) → 예약 시작 → 방문 처리 → 사장님 사용 확인. 휴업 · 운영 중단 · 탈퇴 가게에는 다운로드됨 ·
 * 적용됨 쿠폰을 두지 않는다(그때 적용 취소된다).
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class MyCouponApiTest {

    private static final String PASSWORD = "password1";
    private static final Instant NOW = Instant.parse("2026-11-30T03:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    /** 준비 데이터의 행사 확정 시각. 모든 다운로드보다 앞선다. */
    private static final LocalDateTime EVENT_CONFIRMED = NOW_UTC.minusDays(120);

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AccountService accounts;
    @Autowired
    AppClock clock;
    @Autowired
    CouponExpiryService expiry;
    @Autowired
    EntityManagerFactory entityManagerFactory;
    @MockitoSpyBean
    MyCouponReader reader;

    long region;
    long storeA;
    long storeB;
    long eventA;
    long eventB;
    long customer;
    MockHttpSession member;

    @BeforeEach
    void seed() throws Exception {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('쿠폰 목록 권역')");
        storeA = store("구름 디저트");
        storeB = store("달빛 포차");
        eventA = activeEvent(storeA, 3000);
        eventB = activeEvent(storeB, 2000);
        String loginId = "mc" + System.nanoTime();
        long accountId = accounts.signupCustomer(loginId, PASSWORD, "회원", null, null).id();
        customer = jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, accountId);
        member = login(loginId);
        clearInvocations(reader);
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    // ---- 권한 · 본인 ----

    @Test
    void 비로그인은_401_사장님_상인회_비회원_세션은_403() throws Exception {
        mvc.perform(get("/api/v1/coupons/mine")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));

        String owner = "mo" + System.nanoTime();
        accounts.createOwner(storeA, owner, PASSWORD);
        String association = "ma" + System.nanoTime();
        accounts.createAssociation(region, association, PASSWORD);
        for (MockHttpSession session : new MockHttpSession[] {login(owner), login(association), guestSession()}) {
            mvc.perform(get("/api/v1/coupons/mine").session(session)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        }
    }

    @Test
    void 쿠폰이_없으면_빈_목록과_서버_시각() throws Exception {
        mine().andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.serverTime").value(Matchers.startsWith("2026-11-30T03:0"))) // 시연 시계(setTo 뒤 흐름)
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.stores").isEmpty());
    }

    @Test
    void 다른_회원의_쿠폰과_예약은_보이지_않는다() throws Exception {
        long other = insert("INSERT INTO customer (type) VALUES ('member')");
        // 다른 회원: 받음(3일 전) → 예약 신청(2일 전, 적용) → 시작 1일 뒤
        long othersReservation = reservation(other, storeA, "confirmed", NOW_UTC.minusDays(2), NOW_UTC.plusDays(1));
        storeCoupon(other, eventA, storeA, NOW_UTC.minusDays(3), "applied", othersReservation);
        long mine = storeCoupon(customer, eventB, storeB, NOW_UTC.minusDays(1), "downloaded", null);

        mine().andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].couponId").value(String.valueOf(mine)))
                .andExpect(jsonPath("$.items[0].reservation").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.stores[*].storeId").value(Matchers.contains(String.valueOf(storeB))));
    }

    @Test
    void 쿠폰의_예약이_다른_손님_것이면_예약을_붙이지_않는다() throws Exception {
        // 정상 흐름에서는 생기지 않는 행(적용은 본인 예약 신청 단계에서만). 저장값이 어긋나도 남의 예약이 새지 않게 막는 방어 확인
        long other = insert("INSERT INTO customer (type) VALUES ('member')");
        long othersReservation = reservation(other, storeA, "confirmed", NOW_UTC.minusDays(1), NOW_UTC.plusDays(1));
        long coupon = storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(2), "applied", othersReservation);

        String body = mine().andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].couponId").value(id(coupon)))
                .andExpect(jsonPath("$.items[0].status").value("applied"))
                .andExpect(jsonPath("$.items[0].reservation").value(Matchers.nullValue()))
                .andReturn().getResponse().getContentAsString();
        String othersNo = jdbc.queryForObject("SELECT reservation_no FROM reservation WHERE id = ?", String.class,
                othersReservation);
        assertThat(body).doesNotContain(othersNo);
    }

    // ---- 모양 · 상태 ----

    @Test
    void 가게_쿠폰과_상인회_쿠폰을_같은_목록에_준다() throws Exception {
        long store = storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(2), "downloaded", null);
        long association = associationCoupon(associationEvent(), NOW_UTC.minusDays(1), "downloaded", null);

        mine().andExpect(jsonPath("$.items.length()").value(2))
                // 받은 시각이 늦은 것부터
                .andExpect(jsonPath("$.items[0].couponId").value(String.valueOf(association)))
                .andExpect(jsonPath("$.items[0].issuerKind").value("association"))
                .andExpect(jsonPath("$.items[0].eventId").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[0].storeId").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[0].store").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[0].associationEvent.title").value("연말 골목 쿠폰"))
                .andExpect(jsonPath("$.items[0].associationEvent.validEndAt").value("2026-12-31T15:00:00Z"))
                .andExpect(jsonPath("$.items[0].benefitType").value("percent_discount"))
                .andExpect(jsonPath("$.items[0].discountPercent").value(10))
                .andExpect(jsonPath("$.items[0].maxDiscountAmount").value(5000))
                .andExpect(jsonPath("$.items[1].couponId").value(String.valueOf(store)))
                .andExpect(jsonPath("$.items[1].issuerKind").value("store"))
                .andExpect(jsonPath("$.items[1].eventId").value(String.valueOf(eventA)))
                .andExpect(jsonPath("$.items[1].associationCouponEventId").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[1].storeId").value(String.valueOf(storeA)))
                .andExpect(jsonPath("$.items[1].store.name").value("구름 디저트"))
                .andExpect(jsonPath("$.items[1].store.joinStatus").value("approved"))
                .andExpect(jsonPath("$.items[1].associationEvent").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[1].discountAmount").value(3000))
                // 재다운로드는 가게 쿠폰의 가게만(상인회 쿠폰은 행사당 1장)
                .andExpect(jsonPath("$.stores.length()").value(1))
                .andExpect(jsonPath("$.stores[0].storeId").value(String.valueOf(storeA)));
    }

    @Test
    void 상태_5개와_사용_시각_실제_할인액을_저장값_그대로_준다() throws Exception {
        long storeC = store("책갈피");
        long eventC = activeEvent(storeC, 1000);
        long storeD = store("국수");
        long eventD = activeEvent(storeD, 1000);

        // 사용: 받음(6일 전, 기한 1일 뒤) → 예약 신청(5일 전) → 시작(3일 전) → 방문 처리(시작 1시간 뒤) → 사용 확인(5분 뒤)
        LocalDateTime visitedAt = NOW_UTC.minusDays(3).plusHours(1);
        LocalDateTime usedAt = visitedAt.plusMinutes(5);
        long visited = reservation(storeA, "visited", NOW_UTC.minusDays(5), NOW_UTC.minusDays(3));
        visit(visited, visitedAt);
        long used = storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(6), "used", visited);
        use(used, usedAt, 3000);
        // 적용: 받음(5일 전, 기한 2일 뒤) → 예약 신청(1일 전) → 시작 1일 뒤(방문 전)
        long applied = reservation(storeB, "confirmed", NOW_UTC.minusDays(1), NOW_UTC.plusDays(1));
        long app = storeCoupon(customer, eventB, storeB, NOW_UTC.minusDays(5), "applied", applied);
        // 적용 취소: 받음(4일 전) → 예약 신청(2일 전) → 시작(지금) 전 손님 취소(1일 전) → 쿠폰 적용 취소
        LocalDateTime canceledAt = NOW_UTC.minusDays(1).plusHours(1);
        long canceled = reservation(storeC, "canceled", NOW_UTC.minusDays(2), NOW_UTC);
        jdbc.update("UPDATE reservation SET canceled_at = ? WHERE id = ?", canceledAt, canceled);
        long cancel = storeCoupon(customer, eventC, storeC, NOW_UTC.minusDays(4), "apply_canceled", canceled);
        // 만료(40일 전 받아 33일 전 만료) → 30일이 지나 같은 행사에서 다시 받음(1일 전)
        long exp = storeCoupon(customer, eventD, storeD, NOW_UTC.minusDays(40), "expired", null);
        long down = storeCoupon(customer, eventD, storeD, NOW_UTC.minusDays(1), "downloaded", null);

        Map<String, JsonNode> items = itemsById(mine());
        JsonNode u = items.get(id(used));
        assertThat(u.get("status").asString()).isEqualTo("used");
        assertThat(u.get("usedAt").asString()).isEqualTo(instant(usedAt));
        assertThat(u.get("discountApplied").asInt()).isEqualTo(3000);
        assertThat(u.get("reservation").get("visitedAt").asString()).isEqualTo(instant(visitedAt));
        // 적용(예약 신청)은 받은 뒤 · 기한 전, 방문은 시작 뒤, 사용 확인은 방문 뒤
        assertOrdered(u.get("downloadedAt"), u.get("reservation").get("requestedAt"), u.get("expiresAt"));
        assertOrdered(u.get("reservation").get("startAt"), u.get("reservation").get("visitedAt"), u.get("usedAt"));

        JsonNode a = items.get(id(app));
        assertThat(a.get("status").asString()).isEqualTo("applied");
        assertThat(a.get("usedAt").isNull()).isTrue();
        // 처음 적용 시각은 예약 신청 시각
        assertThat(a.get("reservation").get("requestedAt").asString()).isEqualTo(instant(NOW_UTC.minusDays(1)));
        assertThat(a.get("reservation").get("status").asString()).isEqualTo("confirmed");
        assertOrdered(a.get("downloadedAt"), a.get("reservation").get("requestedAt"), a.get("expiresAt"));

        JsonNode c = items.get(id(cancel));
        assertThat(c.get("status").asString()).isEqualTo("apply_canceled");
        // 예약 취소 시각은 예약 저장값으로만 주고, 쿠폰 적용 취소 시각 칸은 없다
        assertThat(c.get("reservation").get("canceledAt").asString()).isEqualTo(instant(canceledAt));
        assertThat(c.has("canceledAt")).isFalse();
        assertOrdered(c.get("downloadedAt"), c.get("reservation").get("requestedAt"), c.get("reservation").get("canceledAt"),
                c.get("reservation").get("startAt"));

        assertThat(items.get(id(exp)).get("status").asString()).isEqualTo("expired");
        assertThat(items.get(id(exp)).get("reservation").isNull()).isTrue();
        assertThat(items.get(id(down)).get("status").asString()).isEqualTo("downloaded");
    }

    @Test
    void 다운로드됨은_기한이_지나면_만료로_보이고_조회로_저장값을_바꾸지_않는다() throws Exception {
        // 정각 경계(expiresAt = 지금 → 만료)는 MyCouponServiceTest에서 고정 시각으로 확인한다. 행사마다 한 장씩.
        long storeC = store("책갈피");
        long eventC = activeEvent(storeC, 1000);
        long before = storeCouponExpiring(storeA, eventA, NOW_UTC.plusHours(1));
        long at = storeCouponExpiring(storeB, eventB, NOW_UTC);
        long after = storeCouponExpiring(storeC, eventC, NOW_UTC.minusSeconds(1));

        Map<String, JsonNode> items = itemsById(mine());
        assertThat(items.get(id(before)).get("status").asString()).isEqualTo("downloaded");
        assertThat(items.get(id(at)).get("status").asString()).isEqualTo("expired");
        assertThat(items.get(id(after)).get("status").asString()).isEqualTo("expired");
        // 조회는 읽기만: 만료 작업 전이라 저장값은 그대로
        assertThat(statusOf(at)).isEqualTo("downloaded");
        assertThat(statusOf(after)).isEqualTo("downloaded");

        // 만료 작업(expiresAt ≤ 지금) 뒤에도 같은 응답
        expiry.expireDue();
        assertThat(statusOf(at)).isEqualTo("expired");
        assertThat(statusOf(after)).isEqualTo("expired");
        assertThat(statusOf(before)).isEqualTo("downloaded");
        Map<String, JsonNode> again = itemsById(mine());
        for (long coupon : new long[] {before, at, after}) {
            assertThat(again.get(id(coupon)).get("status")).isEqualTo(items.get(id(coupon)).get("status"));
        }
    }

    @Test
    void 적용된_쿠폰은_기한이_지나도_적용됨() throws Exception {
        // 받음(8일 전, 기한 1일 전) → 기한 안에 예약 신청(2일 전, 적용) → 예약 시작 1일 뒤
        long r = reservation(storeA, "confirmed", NOW_UTC.minusDays(2), NOW_UTC.plusDays(1));
        long applied = storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(8), "applied", r);

        mine().andExpect(jsonPath("$.items[0].couponId").value(id(applied)))
                .andExpect(jsonPath("$.items[0].status").value("applied"))
                .andExpect(jsonPath("$.items[0].expiresAt").value(instant(NOW_UTC.minusDays(1))))
                .andExpect(jsonPath("$.items[0].reservation.requestedAt").value(instant(NOW_UTC.minusDays(2))));
    }

    @Test
    void 종료된_행사와_탈퇴한_가게의_과거_쿠폰도_보인다() throws Exception {
        long stopped = storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(40), "expired", null);
        long withdrawn = storeCoupon(customer, eventB, storeB, NOW_UTC.minusDays(40), "expired", null);
        jdbc.update("UPDATE coupon_policy SET stopped_at = ? WHERE id = ?", NOW_UTC.minusDays(10), eventA);
        jdbc.update("UPDATE store SET join_status = 'withdrawn' WHERE id = ?", storeB);

        Map<String, JsonNode> items = itemsById(mine());
        assertThat(items).containsKeys(id(stopped), id(withdrawn));
        assertThat(items.get(id(withdrawn)).get("store").get("name").asString()).isEqualTo("달빛 포차");
        assertThat(items.get(id(withdrawn)).get("store").get("joinStatus").asString()).isEqualTo("withdrawn");
    }

    // ---- 재다운로드 ----

    @Test
    void 재다운로드는_30일_제한_적용_후_미사용_행사_변경을_3_4와_같게_판단한다() throws Exception {
        // A: 10일 전 받아 3일 전 만료 → 30일 안이라 waiting
        storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(10), "expired", null);
        // B: 5일 전 받아 4일 전 예약 신청(적용), 시작 1일 뒤 → applied_unused
        long r = reservation(storeB, "confirmed", NOW_UTC.minusDays(4), NOW_UTC.plusDays(1));
        storeCoupon(customer, eventB, storeB, NOW_UTC.minusDays(5), "applied", r);
        // C: 31일 전 받아 쓰지 않고 만료 → 30일이 지나 available
        long storeC = store("책갈피");
        long eventC = activeEvent(storeC, 1000);
        storeCoupon(customer, eventC, storeC, NOW_UTC.minusDays(31), "expired", null);

        Map<String, JsonNode> stores = storesById(mine());
        assertThat(stores.get(id(storeA)).get("downloadStatus").asString()).isEqualTo("waiting");
        assertThat(stores.get(id(storeA)).get("nextDownloadableAt").asString()).isEqualTo(instant(NOW_UTC.plusDays(20)));
        assertThat(stores.get(id(storeB)).get("downloadStatus").asString()).isEqualTo("applied_unused");
        assertThat(stores.get(id(storeB)).get("nextDownloadableAt").isNull()).isTrue();
        assertThat(stores.get(id(storeC)).get("downloadStatus").asString()).isEqualTo("available");
        assertThat(stores.get(id(storeC)).get("nextDownloadableAt").isNull()).isTrue();

        // 가게 A가 행사를 바꾸면(어제 종료 → 새 행사 확정) 이전 행사 쿠폰과 상관없이 받을 수 있다(행사 단위 제한)
        jdbc.update("UPDATE coupon_policy SET stopped_at = ? WHERE id = ?", NOW_UTC.minusDays(1), eventA);
        activeEvent(storeA, 4000, NOW_UTC.minusDays(1).plusMinutes(1));
        assertThat(storesById(mine()).get(id(storeA)).get("downloadStatus").asString()).isEqualTo("available");
    }

    @Test
    void 운영_중단_휴업_탈퇴_신청_탈퇴_가게는_받을_수_없고_휴업_뒤_다시_열어도_기존_제한은_그대로_FR_CPN_04_5() throws Exception {
        storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(10), "expired", null);
        long storeC = store("책갈피");
        long storeD = store("국수");
        long eventC = activeEvent(storeC, 1000);
        long eventD = activeEvent(storeD, 1000);
        storeCoupon(customer, eventB, storeB, NOW_UTC.minusDays(40), "expired", null);
        storeCoupon(customer, eventC, storeC, NOW_UTC.minusDays(40), "expired", null);
        storeCoupon(customer, eventD, storeD, NOW_UTC.minusDays(40), "expired", null);
        jdbc.update("UPDATE store SET business_status = 'paused', business_status_changed_at = ? WHERE id = ?",
                NOW_UTC.minusDays(2), storeB);
        jdbc.update("UPDATE store SET join_status = 'withdraw_requested' WHERE id = ?", storeC);
        jdbc.update("UPDATE store SET join_status = 'withdrawn' WHERE id = ?", storeD);

        Map<String, JsonNode> stores = storesById(mine());
        assertThat(stores.get(id(storeA)).get("downloadStatus").asString()).isEqualTo("waiting");
        for (long s : new long[] {storeB, storeC, storeD}) {
            assertThat(stores.get(id(s)).get("downloadStatus").asString()).as("store " + s).isEqualTo("unavailable");
        }

        // 가게 A가 휴업 · 영업 재개로 영업 상태가 바뀌어도 그 전에 받은 쿠폰의 30일 제한은 그대로다(FR-CPN-04 #5, E28 #492)
        jdbc.update("UPDATE store SET business_status = 'open', business_status_changed_at = ? WHERE id = ?",
                NOW_UTC.minusDays(1), storeA);
        assertThat(storesById(mine()).get(id(storeA)).get("downloadStatus").asString()).isEqualTo("waiting");
    }

    @Test
    void 재다운로드_판단은_쿠폰_상세_API와_같다() throws Exception {
        // A: 30일 안 → waiting
        storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(10), "expired", null);
        // B: 같은 행사 미사용 적용 → applied_unused
        long r = reservation(storeB, "confirmed", NOW_UTC.minusDays(4), NOW_UTC.plusDays(1));
        storeCoupon(customer, eventB, storeB, NOW_UTC.minusDays(5), "applied", r);
        // C: 30일 지남 → available
        long storeC = store("책갈피");
        long eventC = activeEvent(storeC, 1000);
        storeCoupon(customer, eventC, storeC, NOW_UTC.minusDays(31), "expired", null);
        // D: 행사 바뀜(받은 쿠폰은 이전 행사) → available
        long storeD = store("국수");
        long oldD = activeEvent(storeD, 1000);
        storeCoupon(customer, oldD, storeD, NOW_UTC.minusDays(5), "downloaded", null);
        jdbc.update("UPDATE coupon_policy SET stopped_at = ? WHERE id = ?", NOW_UTC.minusDays(1), oldD);
        activeEvent(storeD, 1500, NOW_UTC.minusDays(1).plusMinutes(1));
        // E: 휴업 → unavailable
        long storeE = store("꽃집");
        long eventE = activeEvent(storeE, 1000);
        storeCoupon(customer, eventE, storeE, NOW_UTC.minusDays(40), "expired", null);
        jdbc.update("UPDATE store SET business_status = 'paused', business_status_changed_at = ? WHERE id = ?",
                NOW_UTC.minusDays(2), storeE);
        // F: 탈퇴 신청 중 → unavailable
        long storeF = store("문구점");
        long eventF = activeEvent(storeF, 1000);
        storeCoupon(customer, eventF, storeF, NOW_UTC.minusDays(40), "expired", null);
        jdbc.update("UPDATE store SET join_status = 'withdraw_requested' WHERE id = ?", storeF);
        // G: 운영 중단으로 실제 적용 취소된 쿠폰(적용 취소 · 예약 연결 없음) 뒤 다시 엶(1일 전) — 그 쿠폰은 세지 않음 → available
        //    (FR-CPN-04 #10, E28 #492)
        long storeG = store("빵집");
        long eventG = activeEvent(storeG, 1000);
        storeCoupon(customer, eventG, storeG, NOW_UTC.minusDays(10), "apply_canceled", null);
        jdbc.update("UPDATE store SET business_status_changed_at = ? WHERE id = ?", NOW_UTC.minusDays(1), storeG);
        // H: 수량 끝 → unavailable
        long storeH = store("분식");
        long eventH = activeEvent(storeH, 1000);
        storeCoupon(customer, eventH, storeH, NOW_UTC.minusDays(40), "expired", null);
        jdbc.update("UPDATE coupon_policy SET issued_count = total_quantity WHERE id = ?", eventH);

        Map<String, JsonNode> mineStores = storesById(mine());
        Map<Long, String> expected = Map.of(storeA, "waiting", storeB, "applied_unused", storeC, "available",
                storeD, "available", storeE, "unavailable", storeF, "unavailable", storeG, "available",
                storeH, "unavailable");
        assertThat(mineStores).hasSize(expected.size());
        for (Map.Entry<Long, String> e : expected.entrySet()) {
            JsonNode offer = body(mvc.perform(get("/api/v1/coupon-offers/" + e.getKey()).session(member)));
            JsonNode listed = mineStores.get(id(e.getKey()));
            assertThat(listed.get("downloadStatus").asString()).as("store " + e.getKey()).isEqualTo(e.getValue());
            assertThat(listed.get("downloadStatus")).as("store " + e.getKey()).isEqualTo(offer.get("downloadStatus"));
            assertThat(listed.get("nextDownloadableAt")).as("store " + e.getKey())
                    .isEqualTo(offer.get("nextDownloadableAt"));
        }

        // 탈퇴한 가게: 쿠폰 상세는 손님에게 보이지 않아 404, 목록은 과거 쿠폰의 가게로 unavailable
        jdbc.update("UPDATE store SET join_status = 'withdrawn' WHERE id = ?", storeF);
        mvc.perform(get("/api/v1/coupon-offers/" + storeF).session(member)).andExpect(status().isNotFound());
        assertThat(storesById(mine()).get(id(storeF)).get("downloadStatus").asString()).isEqualTo("unavailable");
    }

    @Test
    void 재다운로드는_실제_영업_상태로_판단하고_받아_둔_쿠폰은_그대로_E28() throws Exception {
        // 지금 = 11-30 12:00 KST. 모두 30일 넘게 지난 만료 쿠폰만 있어 영업 상태만 판단을 가른다
        long held = storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(2), "downloaded", null);
        String heldExpiresAt = itemsById(mine()).get(id(held)).get("expiresAt").asString();
        storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(40), "expired", null);
        // A: 저장값은 open인데 오늘부터 휴업 일정 → 실제 paused
        jdbc.update("UPDATE store SET closure_start_date = '2026-11-30', closure_expected_end_date = '2026-12-02' WHERE id = ?",
                storeA);
        // B: 12-03부터 휴업 예정, 지금은 영업 중
        storeCoupon(customer, eventB, storeB, NOW_UTC.minusDays(40), "expired", null);
        jdbc.update("UPDATE store SET closure_start_date = '2026-12-03', closure_expected_end_date = '2026-12-05' WHERE id = ?",
                storeB);
        // C: 종료 예정일이 지났는데 재개하지 않음(재개 지연)
        long storeC = store("책갈피");
        long eventC = activeEvent(storeC, 1000);
        storeCoupon(customer, eventC, storeC, NOW_UTC.minusDays(40), "expired", null);
        jdbc.update("UPDATE store SET business_status = 'paused', closure_start_date = '2026-11-20', "
                + "closure_expected_end_date = '2026-11-25' WHERE id = ?", storeC);
        // D: 무기한 휴업
        long storeD = store("국수");
        long eventD = activeEvent(storeD, 1000);
        storeCoupon(customer, eventD, storeD, NOW_UTC.minusDays(40), "expired", null);
        jdbc.update("UPDATE store SET business_status = 'paused', closure_start_date = '2026-11-28' WHERE id = ?", storeD);
        // E: 영업 중 + 예약 받기만 끔 → 발급은 계속
        long storeE = store("꽃집");
        long eventE = activeEvent(storeE, 1000);
        storeCoupon(customer, eventE, storeE, NOW_UTC.minusDays(40), "expired", null);
        jdbc.update("UPDATE store SET reservation_enabled = FALSE WHERE id = ?", storeE);
        // 상인회 쿠폰은 가게 영업 상태로 막지 않는다(stores에 넣지 않음)
        long association = associationCoupon(associationEvent(), NOW_UTC.minusDays(1), "downloaded", null);

        Map<String, JsonNode> mineStores = storesById(mine());
        Map<Long, String> expected = Map.of(storeA, "unavailable", storeB, "available", storeC, "unavailable",
                storeD, "unavailable", storeE, "available");
        assertThat(mineStores).hasSize(expected.size());
        for (Map.Entry<Long, String> e : expected.entrySet()) {
            JsonNode offer = body(mvc.perform(get("/api/v1/coupon-offers/" + e.getKey()).session(member)));
            JsonNode listed = mineStores.get(id(e.getKey()));
            assertThat(listed.get("downloadStatus").asString()).as("store " + e.getKey()).isEqualTo(e.getValue());
            assertThat(listed.get("downloadStatus")).as("store " + e.getKey()).isEqualTo(offer.get("downloadStatus"));
        }

        // 휴업이 시작된 가게의 받아 둔 쿠폰은 상태 · 기한 그대로(연장 · 취소 없음), 상인회 쿠폰도 그대로
        Map<String, JsonNode> items = itemsById(mine());
        assertThat(items.get(id(held)).get("status").asString()).isEqualTo("downloaded");
        assertThat(items.get(id(held)).get("expiresAt").asString()).isEqualTo(heldExpiresAt);
        assertThat(statusOf(held)).isEqualTo("downloaded");
        assertThat(items.get(id(association)).get("status").asString()).isEqualTo("downloaded");
    }

    // ---- 필터 ----

    @Test
    void 필터는_화면_기준_상태와_발급_주체로_걸고_재다운로드는_필터와_상관없다() throws Exception {
        long expiredByTime = storeCouponExpiring(storeB, eventB, NOW_UTC.minusMinutes(1)); // 저장값 downloaded, 화면 expired
        long down = storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(1), "downloaded", null);
        long association = associationCoupon(associationEvent(), NOW_UTC.minusDays(1), "downloaded", null);
        JsonNode all = body(mine());

        assertThat(ids(body(mine("status", "expired")))).containsExactly(id(expiredByTime));
        assertThat(ids(body(mine("status", "downloaded")))).containsExactlyInAnyOrder(id(down), id(association));
        assertThat(ids(body(mine("status", "downloaded,expired")))).hasSize(3);
        assertThat(ids(body(mine("issuerKind", "association")))).containsExactly(id(association));
        assertThat(ids(body(mine("issuerKind", "store", "status", "downloaded")))).containsExactly(id(down));
        // 재다운로드(stores)는 필터와 상관없이 같다
        for (JsonNode filtered : List.of(body(mine("issuerKind", "association")), body(mine("status", "expired")))) {
            assertThat(filtered.get("stores")).isEqualTo(all.get("stores"));
        }
        assertThat(all.get("stores").get(0).get("downloadStatus").asString()).isEqualTo("waiting");
    }

    @Test
    void 필터_값이_틀리면_400() throws Exception {
        for (String[] q : new String[][] {{"status", "foo"}, {"status", ""}, {"status", "used,"}, {"issuerKind", "owner"}}) {
            mine(q).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("invalid"));
        }
    }

    // ---- 쿼리 수 ----

    @Test
    void 쿠폰_수가_늘어도_쿼리_수는_같다() throws Exception {
        storeCoupon(customer, eventA, storeA, NOW_UTC.minusDays(1), "downloaded", null);
        associationCoupon(associationEvent(), NOW_UTC.minusDays(1), "downloaded", null);
        long few = queriesOfOneCall();

        // 가게마다 받음 → 예약 신청 → 시작 → 방문 → 사용 확인을 마친 쿠폰
        for (int i = 0; i < 3; i++) {
            long storeI = store("가게" + i);
            long eventI = activeEvent(storeI, 1000);
            LocalDateTime start = NOW_UTC.minusDays(10 + i);
            long r = reservation(storeI, "visited", start.minusDays(1), start);
            visit(r, start.plusHours(1));
            long c = storeCoupon(customer, eventI, storeI, start.minusDays(2), "used", r);
            use(c, start.plusHours(1).plusMinutes(5), 1000);
        }
        storeCoupon(customer, eventB, storeB, NOW_UTC.minusDays(2), "downloaded", null);
        long many = queriesOfOneCall();

        assertThat(many).isEqualTo(few);
        // 네이티브 읽기도 요청당 한 번씩
        clearInvocations(reader);
        mine().andExpect(status().isOk());
        verify(reader, times(1)).stores(anyCollection());
        verify(reader, times(1)).reservations(anyLong(), anyCollection());
        verify(reader, times(1)).pastDownloads(anyLong(), anyCollection());
    }

    // ---- 준비 ----

    /** 한 번 조회할 때 JPA가 보낸 문장 수 + 네이티브 읽기 호출 수. */
    private long queriesOfOneCall() throws Exception {
        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        clearInvocations(reader);
        long before = stats.getPrepareStatementCount();
        mine().andExpect(status().isOk());
        long jpa = stats.getPrepareStatementCount() - before;
        long nativeCalls = org.mockito.Mockito.mockingDetails(reader).getInvocations().size();
        return jpa * 100 + nativeCalls;
    }

    /** 시각 문자열이 앞에서 뒤로 늦어지는지(같아도 된다). */
    private static void assertOrdered(JsonNode... instants) {
        for (int i = 0; i + 1 < instants.length; i++) {
            Instant earlier = Instant.parse(instants[i].asString());
            Instant later = Instant.parse(instants[i + 1].asString());
            assertThat(earlier).as("%s ≤ %s", earlier, later).isBeforeOrEqualTo(later);
        }
    }

    private ResultActions mine(String... query) throws Exception {
        var request = get("/api/v1/coupons/mine").session(member);
        for (int i = 0; i + 1 < query.length; i += 2) {
            request = request.param(query[i], query[i + 1]);
        }
        return mvc.perform(request);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private List<String> ids(JsonNode body) {
        return body.get("items").valueStream().map(i -> i.get("couponId").asString()).toList();
    }

    private Map<String, JsonNode> itemsById(ResultActions result) throws Exception {
        return body(result).get("items").valueStream()
                .collect(java.util.stream.Collectors.toMap(i -> i.get("couponId").asString(), i -> i));
    }

    private Map<String, JsonNode> storesById(ResultActions result) throws Exception {
        return body(result).get("stores").valueStream()
                .collect(java.util.stream.Collectors.toMap(s -> s.get("storeId").asString(), s -> s));
    }

    private long store(String name) {
        return insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time) VALUES ("
                + region + ", '" + name + "', 'cafe', 'center', 'approved', '10:00', '22:00')");
    }

    private long activeEvent(long storeId, int discount) {
        return activeEvent(storeId, discount, EVENT_CONFIRMED);
    }

    private long activeEvent(long storeId, int discount, LocalDateTime confirmedAt) {
        jdbc.update("""
                INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity,
                                           issued_count, conditions, confirmed_at)
                VALUES (?, 'fixed_discount', ?, 7, 100, 1, '2인 이상', ?)
                """, storeId, discount, confirmedAt);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long associationEvent() {
        return insert("""
                INSERT INTO association_coupon_event (region_id, title, benefit_type, discount_rate, max_discount_amount,
                    total_quantity, issued_count, eligible_store_scope, issue_start_at, issue_end_at, valid_start_at,
                    valid_end_at, reserved_budget, confirmed_at)
                VALUES (%d, '연말 골목 쿠폰', 'percent_discount', 10, 5000, 10, 1, 'all', '2026-11-29 00:00:00',
                    '2026-12-07 00:00:00', '2026-12-01 00:00:00', '2026-12-31 15:00:00', 50000, '2026-11-28 00:00:00')
                """.formatted(region));
    }

    /** 가게 쿠폰. 기한은 행사 유효 일수(7일)대로 받은 시각 + 7일. */
    private long storeCoupon(long customerId, long eventId, long storeId, LocalDateTime downloadedAt, String status,
            Long reservation) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status,
                                    reservation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, customerId, eventId, storeId, downloadedAt, downloadedAt.plusDays(7), status, reservation);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 다운로드됨 가게 쿠폰, 기한을 직접 정한다(받은 시각 = 기한 − 7일). */
    private long storeCouponExpiring(long storeId, long eventId, LocalDateTime expiresAt) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status)
                VALUES (?, ?, ?, ?, ?, 'downloaded')
                """, customer, eventId, storeId, expiresAt.minus(Duration.ofDays(7)), expiresAt);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long associationCoupon(long eventId, LocalDateTime downloadedAt, String status, Long reservation) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, issuer_kind, association_event_id, downloaded_at, expires_at, status,
                                    reservation_id)
                VALUES (?, 'association', ?, ?, '2026-12-31 15:00:00', ?, ?)
                """, customer, eventId, downloadedAt, status, reservation);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long reservation(long storeId, String status, LocalDateTime requestedAt, LocalDateTime startAt) {
        return reservation(customer, storeId, status, requestedAt, startAt);
    }

    private long reservation(long customerId, long storeId, String status, LocalDateTime requestedAt,
            LocalDateTime startAt) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, ?)
                """, "R" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(), storeId, customerId, startAt,
                status, requestedAt);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void visit(long reservation, LocalDateTime visitedAt) {
        jdbc.update("UPDATE reservation SET visited_at = ? WHERE id = ?", visitedAt, reservation);
    }

    private void use(long coupon, LocalDateTime usedAt, int discountApplied) {
        jdbc.update("UPDATE coupon SET used_at = ?, discount_applied = ? WHERE id = ?", usedAt, discountApplied, coupon);
    }

    private String statusOf(long coupon) {
        return jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon);
    }

    private MockHttpSession guestSession() throws Exception {
        long guest = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '비회원', '01077770000')");
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES ('GUESTMC1', ?, ?, ?, 2, 'confirmed', ?)
                """, storeA, guest, NOW_UTC.plusDays(1), NOW_UTC.minusDays(1));
        return (MockHttpSession) mvc.perform(post("/api/v1/guest/lookup").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reservationNo\":\"GUESTMC1\",\"phone\":\"01077770000\"}"))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private static String instant(LocalDateTime utc) {
        return utc.toInstant(ZoneOffset.UTC).toString();
    }

    private static String id(long value) {
        return String.valueOf(value);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

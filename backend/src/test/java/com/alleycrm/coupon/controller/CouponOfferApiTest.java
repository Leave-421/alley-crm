package com.alleycrm.coupon.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.store.StoreBusinessStatusChangedEvent;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

/**
 * 쿠폰 상세 · 다운로드 API(CONTRACTS_API 3.4, FR-CPN-03 · 04 · 10). 계정은 DB에 넣고 실제 로그인 흐름으로 세션을 받는다.
 * 다운로드는 대상 가게 {@code storeId}로만 받고 추천 출처를 남기지 않는다(E23 #361).
 * 쿠폰 상세를 로그인 없이 여는 보안 설정은 C(3.4 K-1) 뒤라, 여기서는 로그인한 요청으로 확인한다.
 * 동시 요청 검증은 E9(#106).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class CouponOfferApiTest {

    private static final String PASSWORD = "password1";
    private static final Duration CLOCK_DRIFT = Duration.ofSeconds(10);

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    Clock clock;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    EntityManager em;

    long region;
    long storeA;
    long storeB;
    long storeC;
    long eventB;
    long customerId;
    MockHttpSession member;
    MockHttpSession otherMember;
    MockHttpSession owner;
    MockHttpSession association;
    Cookie browser;
    long visitorId;

    @BeforeEach
    void seed() throws Exception {
        region = insert("INSERT INTO region (name) VALUES ('쿠폰 발급 권역')");
        storeA = store("A", "approved");
        storeB = store("B", "approved");
        storeC = store("C", "approved");
        eventB = fixedEvent(storeB, 10, 0, 7);

        String memberLogin = account("customer", null, null);
        customerId = memberCustomer(memberLogin);
        member = login(memberLogin);
        String otherLogin = account("customer", null, null);
        memberCustomer(otherLogin);
        otherMember = login(otherLogin);
        owner = login(account("owner", storeB, null));
        association = login(account("association", null, region));

        UUID anonId = UUID.randomUUID();
        visitorId = insert("INSERT INTO visitor (anon_id) VALUES ('" + anonId + "')");
        browser = new Cookie("alley_vid", anonId.toString());
    }

    // ---- 쿠폰 상세 ----

    @Test
    void 쿠폰_상세는_혜택과_받을_수_있는지를_준다() throws Exception {
        long percent = insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_rate, max_discount_amount, "
                + "valid_days, conditions, service_value, total_quantity, issued_count, confirmed_at) "
                + "VALUES (" + storeC + ", 'percent_discount', 10, 5000, 3, '2인 이상', 1234, 50, 0, UTC_TIMESTAMP(6))");

        mvc.perform(get("/api/v1/coupon-offers/" + storeC).session(member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.storeId").value(String.valueOf(storeC)))
                .andExpect(jsonPath("$.event.eventId").value(String.valueOf(percent)))
                .andExpect(jsonPath("$.event.benefitType").value("percent_discount"))
                .andExpect(jsonPath("$.event.discountAmount").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.event.discountPercent").value(10))
                .andExpect(jsonPath("$.event.maxDiscountAmount").value(5000))
                .andExpect(jsonPath("$.event.validDays").value(3))
                .andExpect(jsonPath("$.event.conditions").value("2인 이상"))
                .andExpect(jsonPath("$.event.serviceValue").doesNotExist())
                .andExpect(jsonPath("$.event.remainingQuantity").doesNotExist())
                .andExpect(jsonPath("$.event.totalQuantity").doesNotExist())
                .andExpect(jsonPath("$.downloadStatus").value("available"))
                .andExpect(jsonPath("$.nextDownloadableAt").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.myCoupons").isEmpty());
    }

    @Test
    void 행사가_없거나_다_나갔거나_가게가_휴업이면_unavailable() throws Exception {
        mvc.perform(get("/api/v1/coupon-offers/" + storeA).session(member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.event").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.downloadStatus").value("unavailable"));

        fixedEvent(storeC, 1, 1, 7);
        mvc.perform(get("/api/v1/coupon-offers/" + storeC).session(member))
                .andExpect(jsonPath("$.downloadStatus").value("unavailable"));

        jdbc.update("UPDATE store SET business_status = 'paused' WHERE id = ?", storeB);
        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.event.eventId").value(String.valueOf(eventB)))
                .andExpect(jsonPath("$.downloadStatus").value("unavailable"));
    }

    @Test
    void 쿠폰_상세는_사장님과_상인회에게_403() throws Exception {
        for (MockHttpSession session : new MockHttpSession[] {owner, association}) {
            mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(session))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        }
    }

    @Test
    void 보이지_않는_가게나_없는_가게의_쿠폰_상세는_404() throws Exception {
        long requested = store("신청 중", "requested");
        fixedEvent(requested, 10, 0, 7);

        for (String id : new String[] {String.valueOf(requested), "999999999", "abc"}) {
            mvc.perform(get("/api/v1/coupon-offers/" + id).session(member))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("not_found"));
        }
    }

    // ---- 다운로드 ----

    @Test
    void 다운로드하면_201이고_만료_시각을_저장하며_추천_출처는_비운다_FR_CPN_10_E23() throws Exception {
        LocalDateTime before = now();

        mvc.perform(download(storeB).session(member))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.couponId").isString())
                .andExpect(jsonPath("$.eventId").value(String.valueOf(eventB)))
                .andExpect(jsonPath("$.storeId").value(String.valueOf(storeB)))
                .andExpect(jsonPath("$.status").value("downloaded"))
                .andExpect(jsonPath("$.benefitType").value("fixed_discount"))
                .andExpect(jsonPath("$.discountAmount").value(3000))
                .andExpect(jsonPath("$.discountPercent").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.downloadedAt").value(Matchers.endsWith("Z")))
                .andExpect(jsonPath("$.expiresAt").value(Matchers.endsWith("Z")))
                .andExpect(jsonPath("$.sourceBaseStoreId").doesNotExist());

        Map<String, Object> saved = jdbc.queryForMap("SELECT * FROM coupon WHERE customer_id = ?", customerId);
        assertThat(saved.get("coupon_policy_id")).isEqualTo(eventB);
        assertThat(saved.get("target_store_id")).isEqualTo(storeB);
        assertThat(saved.get("source_base_store_id")).isNull();
        assertThat(saved.get("source_exposure_id")).isNull();
        assertThat(saved.get("status")).isEqualTo("downloaded");
        LocalDateTime downloadedAt = jdbc.queryForObject(
                "SELECT downloaded_at FROM coupon WHERE customer_id = ?", LocalDateTime.class, customerId);
        LocalDateTime expiresAt = jdbc.queryForObject(
                "SELECT expires_at FROM coupon WHERE customer_id = ?", LocalDateTime.class, customerId);
        assertThat(downloadedAt).isBetween(before.minus(CLOCK_DRIFT), now().plus(CLOCK_DRIFT));
        assertThat(expiresAt).isEqualTo(downloadedAt.plusHours(7 * 24));
        assertThat(issuedCount(eventB)).isEqualTo(1);
    }

    @Test
    void 받은_뒤_다시_받으면_409이고_상세는_30일_대기와_다음_가능일을_준다_FR_CPN_04_1() throws Exception {
        mvc.perform(download(storeB).session(member)).andExpect(status().isCreated());
        LocalDateTime downloadedAt = jdbc.queryForObject(
                "SELECT downloaded_at FROM coupon WHERE customer_id = ?", LocalDateTime.class, customerId);

        mvc.perform(download(storeB).session(member))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        // 거절 때 발급 수가 되돌아가는지는 테스트 트랜잭션 없이 CouponDownloadCommitTest가 본다
        assertThat(couponCount()).isEqualTo(1);

        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.downloadStatus").value("waiting"))
                .andExpect(jsonPath("$.nextDownloadableAt")
                        .value(downloadedAt.plusDays(30).toInstant(ZoneOffset.UTC).toString()))
                .andExpect(jsonPath("$.myCoupons.length()").value(1))
                .andExpect(jsonPath("$.myCoupons[0].eventId").value(String.valueOf(eventB)))
                .andExpect(jsonPath("$.myCoupons[0].status").value("downloaded"));
        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(otherMember))
                .andExpect(jsonPath("$.downloadStatus").value("available"))
                .andExpect(jsonPath("$.myCoupons").isEmpty());
    }

    @Test
    void 추천_카드에서_노출과_함께_보내도_같은_행사면_제한을_공유하고_출처는_비어_있다_FR_CPN_04_2() throws Exception {
        mvc.perform(downloadFrom(storeB, exposure(visitorId, storeA, storeB)).session(member)).andExpect(status().isCreated());

        mvc.perform(downloadFrom(storeB, exposure(visitorId, storeC, storeB)).session(member))
                .andExpect(status().isConflict());
        assertThat(couponCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM coupon WHERE customer_id = ? AND (source_base_store_id IS NOT NULL "
                + "OR source_exposure_id IS NOT NULL)", Integer.class, customerId)).isZero();
    }

    @Test
    void 받은_지_31일이어도_미사용_적용_쿠폰이_있으면_409_FR_CPN_04_3() throws Exception {
        pastCoupon(eventB, storeB, now().minusDays(31), "applied");

        mvc.perform(download(storeB).session(member))
                .andExpect(status().isConflict());
        assertThat(couponCount()).isEqualTo(1);
        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.downloadStatus").value("applied_unused"))
                .andExpect(jsonPath("$.myCoupons[0].status").value("applied"));
    }

    @Test
    void 받은_지_31일이고_만료됐으면_다시_받는다_FR_CPN_04_4() throws Exception {
        pastCoupon(eventB, storeB, now().minusDays(31), "expired");

        mvc.perform(download(storeB).session(member))
                .andExpect(status().isCreated());
    }

    @Test
    void 휴업_뒤_영업을_재개해도_기존_30일_제한과_쿠폰_상태는_그대로_FR_CPN_04_5_9() throws Exception {
        pastCoupon(eventB, storeB, now().minusDays(10), "downloaded");
        jdbc.update("UPDATE store SET business_status = 'paused', business_status_changed_at = ? WHERE id = ?",
                now().minusDays(3), storeB);

        mvc.perform(download(storeB).session(member)).andExpect(status().isConflict());

        jdbc.update("UPDATE store SET business_status = 'open', business_status_changed_at = ? WHERE id = ?",
                now().minusDays(1), storeB);
        mvc.perform(download(storeB).session(member)).andExpect(status().isConflict());
        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.downloadStatus").value("waiting"));
        assertThat(couponCount()).isEqualTo(1);
    }

    @Test
    void 운영_중단으로_실제_적용_취소된_쿠폰의_제한만_풀려_재개_뒤_다시_받는다_FR_CPN_04_10() throws Exception {
        pastCoupon(eventB, storeB, now().minusDays(3), "downloaded"); // 기한 안의 미예약 쿠폰
        // 운영 중단(C22 이벤트 → 쿠폰 쪽 적용 취소). 테스트 트랜잭션 안이라 상태 변경 대신 같은 처리를 직접 부른다
        jdbc.update("UPDATE store SET business_status = 'closed', business_status_changed_at = ? WHERE id = ?",
                now().minusDays(3), storeB);
        events.publishEvent(new StoreBusinessStatusChangedEvent(storeB, "closed"));
        mvc.perform(download(storeB).session(member)).andExpect(status().isConflict()); // 운영 중단 중에는 발급 없음

        jdbc.update("UPDATE store SET business_status = 'open', business_status_changed_at = ? WHERE id = ?",
                now().minusDays(1), storeB);
        mvc.perform(download(storeB).session(member)).andExpect(status().isCreated());
    }

    @Test
    void 운영_중단에도_보호된_적용됨_쿠폰은_재개_뒤에도_미사용_적용_제한이_그대로_FR_CPN_04_9() throws Exception {
        long reservation = insertReservation(storeB, "confirmed");
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status,
                                    reservation_id)
                VALUES (?, ?, ?, ?, ?, 'applied', ?)
                """, customerId, eventB, storeB, now().minusDays(10), now().minusDays(3), reservation);
        jdbc.update("UPDATE store SET business_status = 'closed', business_status_changed_at = ? WHERE id = ?",
                now().minusDays(3), storeB);
        events.publishEvent(new StoreBusinessStatusChangedEvent(storeB, "closed"));

        jdbc.update("UPDATE store SET business_status = 'open', business_status_changed_at = ? WHERE id = ?",
                now().minusDays(1), storeB);
        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.downloadStatus").value("applied_unused"));
        mvc.perform(download(storeB).session(member)).andExpect(status().isConflict());
    }

    @Test
    void 이전_행사_쿠폰은_새_행사_다운로드를_막지_않고_두_장을_가진다_FR_CPN_04_6_8() throws Exception {
        // 이전 행사 쿠폰: 30일 안에 받았고 아직 기한 안(쿠폰 기간 7일)
        pastCoupon(eventB, storeB, now().minusDays(3), "downloaded");
        jdbc.update("UPDATE coupon_policy SET stopped_at = UTC_TIMESTAMP(6) WHERE id = ?", eventB);
        long newEvent = fixedEvent(storeB, 10, 0, 7);

        mvc.perform(download(storeB).session(member))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.eventId").value(String.valueOf(newEvent)));
        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.myCoupons.length()").value(2));
    }

    @Test
    void 같은_행사_쿠폰이_만료돼도_30일_안이면_409_FR_CPN_04_7() throws Exception {
        pastCoupon(eventB, storeB, now().minusDays(10), "expired");

        mvc.perform(download(storeB).session(member))
                .andExpect(status().isConflict());
    }

    @Test
    void 행사가_없거나_중단됐거나_다_나갔거나_가게가_영업_중이_아니면_409() throws Exception {
        mvc.perform(download(storeA).session(member)).andExpect(status().isConflict());

        long soldOut = fixedEvent(storeC, 1, 1, 7);
        mvc.perform(download(storeC).session(member)).andExpect(status().isConflict());
        assertThat(issuedCount(soldOut)).isEqualTo(1);

        jdbc.update("UPDATE store SET business_status = 'closed' WHERE id = ?", storeB);
        mvc.perform(download(storeB).session(member)).andExpect(status().isConflict());
        jdbc.update("UPDATE store SET business_status = 'open' WHERE id = ?", storeB);

        jdbc.update("UPDATE coupon_policy SET stopped_at = UTC_TIMESTAMP(6) WHERE id = ?", eventB);
        mvc.perform(download(storeB).session(member)).andExpect(status().isConflict());
        assertThat(couponCount()).isZero();
    }

    @Test
    void 휴업_일정이_시작됐거나_재개_지연_무기한_휴업이면_상세는_unavailable이고_다운로드는_409_E28() throws Exception {
        LocalDate today = todayKst();
        String[] blocked = {
            // 저장값은 open이지만 오늘부터 휴업 일정 → 실제 paused
            "business_status = 'open', closure_start_date = '" + today + "', closure_expected_end_date = '" + today.plusDays(2) + "'",
            // 종료 예정일이 지났는데 재개하지 않음
            "business_status = 'paused', closure_start_date = '" + today.minusDays(10) + "', closure_expected_end_date = '"
                    + today.minusDays(2) + "'",
            // 무기한 휴업
            "business_status = 'paused', closure_start_date = '" + today.minusDays(3) + "', closure_expected_end_date = NULL",
            "business_status = 'closed', closure_start_date = NULL, closure_expected_end_date = NULL",
        };
        for (String state : blocked) {
            jdbc.update("UPDATE store SET " + state + " WHERE id = ?", storeB);
            mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                    .andExpect(jsonPath("$.event.eventId").value(String.valueOf(eventB)))
                    .andExpect(jsonPath("$.downloadStatus").value("unavailable"));
            mvc.perform(download(storeB).session(member)).andExpect(status().isConflict());
        }
        assertThat(issuedCount(eventB)).isZero();
        assertThat(couponCount()).isZero();
    }

    @Test
    void 휴업_예정이지만_아직_영업_중이거나_예약_받기만_끈_가게는_계속_발급한다_E28() throws Exception {
        LocalDate today = todayKst();
        jdbc.update("UPDATE store SET closure_start_date = ?, closure_expected_end_date = ? WHERE id = ?",
                today.plusDays(1), today.plusDays(3), storeB);
        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.downloadStatus").value("available"));
        mvc.perform(download(storeB).session(member)).andExpect(status().isCreated());

        long eventC = fixedEvent(storeC, 10, 0, 7);
        jdbc.update("UPDATE store SET reservation_enabled = FALSE WHERE id = ?", storeC);
        mvc.perform(get("/api/v1/coupon-offers/" + storeC).session(member))
                .andExpect(jsonPath("$.downloadStatus").value("available"));
        mvc.perform(download(storeC).session(member)).andExpect(status().isCreated());
        assertThat(issuedCount(eventB)).isEqualTo(1);
        assertThat(issuedCount(eventC)).isEqualTo(1);
    }

    @Test
    void 휴업_중_가게를_사장님이_직접_재개하면_바로_다시_발급한다_E28() throws Exception {
        LocalDate today = todayKst();
        jdbc.update("UPDATE store SET business_status = 'paused', closure_start_date = ?, closure_expected_end_date = NULL "
                + "WHERE id = ?", today.minusDays(1), storeB);
        mvc.perform(download(storeB).session(member)).andExpect(status().isConflict());

        mvc.perform(put("/api/v1/owner/store/status").session(owner).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"businessStatus\":\"open\",\"reservationEnabled\":true}"))
                .andExpect(status().isOk());
        em.flush(); // 테스트 트랜잭션 안이라 커밋 대신 반영(가게 영업 상태는 JPA, 휴업 일정은 JDBC로 바뀐다)

        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.downloadStatus").value("available"));
        mvc.perform(download(storeB).session(member)).andExpect(status().isCreated());
    }

    @Test
    void 예전_요청처럼_노출_ID만_보내면_내_노출이어도_400이고_발급하지_않는다_E23() throws Exception {
        long linked = insert("INSERT INTO visitor (anon_id, customer_id, linked_at) VALUES ('"
                + UUID.randomUUID() + "', " + customerId + ", UTC_TIMESTAMP(6))");
        long strangerVisitor = insert("INSERT INTO visitor (anon_id) VALUES ('" + UUID.randomUUID() + "')");

        for (long exposure : new long[] {exposure(visitorId, storeA, storeB), exposure(linked, storeA, storeB),
                exposure(strangerVisitor, storeA, storeB), 999999999L}) {
            mvc.perform(post("/api/v1/coupons").session(member).with(csrf(browser))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"exposureId\":\"" + exposure + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("invalid"));
        }
        assertThat(issuedCount(eventB)).isZero();
        assertThat(couponCount()).isZero();
    }

    @Test
    void 대상_가게가_손님에게_보이지_않으면_404() throws Exception {
        jdbc.update("UPDATE store SET join_status = 'withdrawn' WHERE id = ?", storeB);

        mvc.perform(download(storeB).session(member)).andExpect(status().isNotFound());
    }

    @Test
    void 가게_클릭만으로는_쿠폰이_발급되지_않는다_FR_CPN_03_2() throws Exception {
        mvc.perform(post("/api/v1/store-clicks").session(member).with(csrf(browser))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"storeId\":\"" + storeB + "\"}"))
                .andExpect(status().isNoContent());

        assertThat(couponCount()).isZero();
        assertThat(issuedCount(eventB)).isZero();
    }

    @Test
    void 로그인하지_않으면_401_FR_CPN_03_1() throws Exception {
        mvc.perform(download(storeB))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));
    }

    @Test
    void 사장님과_상인회는_다운로드할_수_없다_403() throws Exception {
        for (MockHttpSession session : new MockHttpSession[] {owner, association}) {
            mvc.perform(download(storeB).session(session))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        }
    }

    // ---- 추천 없이 받기(E21 #330, 11-29) ----

    @Test
    void 추천_노출_없이_가게_ID로_받으면_201이고_출처를_비우고_노출을_만들지_않는다_FR_CPN_03_3_FR_CPN_10_3() throws Exception {
        int exposuresBefore = exposureCount();
        int referralRowsBefore = referralRowCount();

        mvc.perform(downloadFrom(storeB, null).session(member))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.eventId").value(String.valueOf(eventB)))
                .andExpect(jsonPath("$.storeId").value(String.valueOf(storeB)))
                .andExpect(jsonPath("$.status").value("downloaded"));

        Map<String, Object> saved = jdbc.queryForMap("SELECT * FROM coupon WHERE customer_id = ?", customerId);
        assertThat(saved.get("target_store_id")).isEqualTo(storeB);
        assertThat(saved.get("source_base_store_id")).isNull();
        assertThat(saved.get("source_exposure_id")).isNull();
        assertThat(exposureCount()).isEqualTo(exposuresBefore);
        assertThat(issuedCount(eventB)).isEqualTo(1);
        assertThat(referralRowCount()).isEqualTo(referralRowsBefore);
    }

    @Test
    void 쿠폰_상세를_본_뒤_행사가_중단되고_새_행사가_생기면_새_행사_쿠폰이_발급된다() throws Exception {
        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.event.eventId").value(String.valueOf(eventB)));
        jdbc.update("UPDATE coupon_policy SET stopped_at = UTC_TIMESTAMP(6) WHERE id = ?", eventB);
        long renewed = fixedEvent(storeB, 10, 0, 3);

        mvc.perform(downloadFrom(storeB, null).session(member))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.eventId").value(String.valueOf(renewed)));
        assertThat(issuedCount(eventB)).isZero();
        assertThat(issuedCount(renewed)).isEqualTo(1);
    }

    @Test
    void 일반_가게_화면과_추천_카드는_같은_행사_제한을_함께_쓴다_FR_CPN_03_4() throws Exception {
        mvc.perform(downloadFrom(storeB, null).session(member)).andExpect(status().isCreated());

        mvc.perform(downloadFrom(storeB, exposure(visitorId, storeA, storeB)).session(member))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        mvc.perform(downloadFrom(storeB, null).session(member)).andExpect(status().isConflict());
        assertThat(couponCount()).isEqualTo(1);
        mvc.perform(get("/api/v1/coupon-offers/" + storeB).session(member))
                .andExpect(jsonPath("$.downloadStatus").value("waiting"));
    }

    @Test
    void 가게_ID와_맞는_내_노출을_함께_보내도_노출은_읽지_않고_출처_없이_발급한다_E23() throws Exception {
        long exposure = exposure(visitorId, storeA, storeB);
        int exposuresBefore = exposureCount();

        mvc.perform(downloadFrom(storeB, exposure).session(member))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.storeId").value(String.valueOf(storeB)));

        Map<String, Object> saved = jdbc.queryForMap("SELECT * FROM coupon WHERE customer_id = ?", customerId);
        assertThat(saved.get("source_base_store_id")).isNull();
        assertThat(saved.get("source_exposure_id")).isNull();
        assertThat(exposureCount()).isEqualTo(exposuresBefore);
    }

    @Test
    void 함께_온_노출_ID는_형식이_틀려도_읽지_않는다_E23() throws Exception {
        for (String exposureId : new String[] {"\"x\"", "\"0\"", "null", "12", "{}"}) {
            jdbc.update("DELETE FROM coupon WHERE customer_id = ?", customerId);
            mvc.perform(post("/api/v1/coupons").session(member).with(csrf(browser)).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"storeId\":\"" + storeB + "\",\"exposureId\":" + exposureId + "}"))
                    .andExpect(status().isCreated());
        }
    }

    @Test
    void 가게_ID가_맞으면_노출이_다른_가게거나_남의_것이거나_없어도_출처_없이_발급한다() throws Exception {
        long strangerVisitor = insert("INSERT INTO visitor (anon_id) VALUES ('" + UUID.randomUUID() + "')");
        long eventC = fixedEvent(storeC, 10, 0, 7);
        long eventA = fixedEvent(storeA, 10, 0, 7);
        long[][] cases = {
            {storeB, exposure(visitorId, storeA, storeC), eventB},       // 다른 가게를 추천한 내 노출
            {storeC, exposure(strangerVisitor, storeA, storeC), eventC}, // 남의 노출
            {storeA, 999999999L, eventA},                                 // 없는 노출
        };
        int exposuresBefore = exposureCount();

        for (long[] c : cases) {
            mvc.perform(downloadFrom(c[0], c[1]).session(member))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.storeId").value(String.valueOf(c[0])))
                    .andExpect(jsonPath("$.eventId").value(String.valueOf(c[2])));
            Map<String, Object> saved = jdbc.queryForMap(
                    "SELECT * FROM coupon WHERE customer_id = ? AND target_store_id = ?", customerId, c[0]);
            assertThat(saved.get("source_base_store_id")).isNull();
            assertThat(saved.get("source_exposure_id")).isNull();
        }
        assertThat(exposureCount()).isEqualTo(exposuresBefore);
    }

    @Test
    void 보이지_않거나_없는_가게_ID로_받으면_404() throws Exception {
        long requested = store("신청 중", "requested");
        fixedEvent(requested, 10, 0, 7);

        for (long storeId : new long[] {requested, 999999999L}) {
            mvc.perform(downloadFrom(storeId, null).session(member))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("not_found"));
        }
    }

    @Test
    void 추천_없이_받아도_행사가_없거나_중단됐거나_다_나갔거나_가게가_영업_중이_아니면_409() throws Exception {
        mvc.perform(downloadFrom(storeA, null).session(member)).andExpect(status().isConflict());
        long soldOut = fixedEvent(storeC, 1, 1, 7);
        mvc.perform(downloadFrom(storeC, null).session(member)).andExpect(status().isConflict());
        jdbc.update("UPDATE coupon_policy SET stopped_at = UTC_TIMESTAMP(6), total_quantity = 10 WHERE id = ?", soldOut);
        mvc.perform(downloadFrom(storeC, null).session(member)).andExpect(status().isConflict());
        jdbc.update("UPDATE store SET business_status = 'paused' WHERE id = ?", storeB);
        mvc.perform(downloadFrom(storeB, null).session(member)).andExpect(status().isConflict());
        assertThat(couponCount()).isZero();
    }

    @Test
    void 추천_없이_받기도_로그인하지_않으면_401이고_사장님_상인회는_403() throws Exception {
        mvc.perform(downloadFrom(storeB, null))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));
        for (MockHttpSession session : new MockHttpSession[] {owner, association}) {
            mvc.perform(downloadFrom(storeB, null).session(session))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        }
    }

    @Test
    void 가게_ID가_없거나_숫자_ID가_아니면_400_invalid() throws Exception {
        for (String body : new String[] {"{}", "{\"exposureId\":\"abc\"}", "{\"exposureId\":\"0\"}", "",
                "{\"storeId\":\"abc\"}", "{\"storeId\":\"0\"}", "{\"storeId\":null}", "{\"storeId\":\"\"}"}) {
            mvc.perform(post("/api/v1/coupons").session(member).with(csrf(browser))
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("invalid"));
        }
    }

    @Test
    void CSRF_토큰이_없으면_403_csrf_invalid() throws Exception {
        mvc.perform(post("/api/v1/coupons").session(member).cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"storeId\":\"" + storeB + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("csrf_invalid"));
    }

    // ---- 준비 ----

    /** 이 브라우저(방문자 쿠키)에서 가게 ID와 (있으면, 예전 추천 카드처럼) 노출 ID로 다운로드. 세션은 부르는 쪽이 붙인다. */
    private MockHttpServletRequestBuilder downloadFrom(long storeId, Long exposureId) throws Exception {
        String body = exposureId == null
                ? "{\"storeId\":\"" + storeId + "\"}"
                : "{\"storeId\":\"" + storeId + "\",\"exposureId\":\"" + exposureId + "\"}";
        return post("/api/v1/coupons").with(csrf(browser)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** 소개 판정 · 수수료 기록(정식 코스 제안 + 소개 수수료) 수. 쿠폰 다운로드는 둘 다 만들지 않는다. */
    private int referralRowCount() {
        return jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM course_proposal) + (SELECT COUNT(*) FROM referral_fee)",
                Integer.class);
    }

    private int exposureCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM recommendation_exposure", Integer.class);
    }

    /** 이 브라우저(방문자 쿠키)에서 가게 ID로 다운로드. 세션은 부르는 쪽이 붙인다. */
    private MockHttpServletRequestBuilder download(long storeId) throws Exception {
        return downloadFrom(storeId, null);
    }

    private long store(String name, String joinStatus) {
        return insert("INSERT INTO store (region_id, name, category, alley, join_status) VALUES ("
                + region + ", '" + name + "', 'cafe', 'center', '" + joinStatus + "')");
    }

    /** 확정된 정액 할인 3,000원 행사. */
    private long fixedEvent(long storeId, int total, int issued, int validDays) {
        return insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + storeId + ", 'fixed_discount', 3000, " + validDays + ", "
                + total + ", " + issued + ", UTC_TIMESTAMP(6))");
    }

    private long exposure(long visitor, long baseStoreId, long recommendedStoreId) {
        jdbc.update("""
                INSERT INTO recommendation_exposure
                    (visitor_id, display_id, base_store_id, recommended_store_id, `rank`, page, badge, shown_at)
                VALUES (?, ?, ?, ?, 1, 0, 'visit_data', ?)
                """, visitor, UUID.randomUUID().toString(), baseStoreId, recommendedStoreId, now());
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 이 회원이 전에 받은 쿠폰. */
    private void pastCoupon(long eventId, long storeId, LocalDateTime downloadedAt, String status) {
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status)
                VALUES (?, ?, ?, ?, ?, ?)
                """, customerId, eventId, storeId, downloadedAt, downloadedAt.plusDays(7), status);
    }

    private int issuedCount(long eventId) {
        return jdbc.queryForObject("SELECT issued_count FROM coupon_policy WHERE id = ?", Integer.class, eventId);
    }

    private int couponCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM coupon WHERE customer_id = ?", Integer.class, customerId);
    }

    /** 서버 시계의 오늘(KST). C26 휴업 일정 날짜와 같은 기준 */
    private LocalDate todayKst() {
        return LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Seoul"));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    /** 계정을 넣고 로그인 아이디를 돌려준다. 테스트끼리 같은 DB를 쓰므로 아이디가 겹치지 않게 만든다. */
    private String account(String role, Long storeId, Long regionId) {
        String loginId = "o" + System.nanoTime();
        jdbc.update("INSERT INTO account (login_id, password_hash, role, store_id, region_id) VALUES (?, ?, ?, ?, ?)",
                loginId, passwordEncoder.encode(PASSWORD), role, storeId, regionId);
        return loginId;
    }

    /** 회원가입이 만드는 회원 손님 정보(C2). */
    private long memberCustomer(String loginId) {
        long accountId = jdbc.queryForObject("SELECT id FROM account WHERE login_id = ?", Long.class, loginId);
        return insert("INSERT INTO customer (type, account_id) VALUES ('member', " + accountId + ")");
    }

    private MockHttpSession login(String loginId) throws Exception {
        ResultActions result = mvc.perform(post("/api/v1/auth/login").with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"));
        return (MockHttpSession) result.andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    /**
     * 프론트와 같은 흐름: GET /api/v1/csrf의 XSRF-TOKEN 쿠키를 X-XSRF-TOKEN 헤더로 보낸다. 다른 쿠키(방문자)도 함께 싣는다.
     * spring-security-test의 csrf()는 공유 컨텍스트의 CSRF 저장소를 바꿔 다른 테스트를 깨뜨릴 수 있어 쓰지 않는다(AuthApiTest와 같음).
     */
    private RequestPostProcessor csrf(Cookie... others) throws Exception {
        Cookie token = mvc.perform(get("/api/v1/csrf")).andReturn().getResponse().getCookie("XSRF-TOKEN");
        return request -> {
            Cookie[] cookies = new Cookie[others.length + 1];
            cookies[0] = token;
            System.arraycopy(others, 0, cookies, 1, others.length);
            request.setCookies(cookies);
            request.addHeader("X-XSRF-TOKEN", token.getValue());
            return request;
        };
    }

    /** 그 가게 예약(내일 시작). */
    private long insertReservation(long storeId, String status) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, ?)
                """, "R" + UUID.randomUUID().toString().substring(0, 12), storeId, customerId, now().plusDays(1), status,
                now().minusDays(1));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

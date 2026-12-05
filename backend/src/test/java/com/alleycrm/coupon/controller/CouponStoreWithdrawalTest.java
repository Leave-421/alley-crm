package com.alleycrm.coupon.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.coupon.repository.CouponLimitRepository;
import com.alleycrm.reservation.ReservationStateService;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * 가게 탈퇴 → 그 가게 미사용 가게 쿠폰 적용 취소(FR-CPN-07 #4, E14 #45, CONTRACTS_API 3.6). 탈퇴는 C7의 실제 경로
 * (사장님 신청 {@code POST /api/v1/owner/store/withdrawal} → 상인회 처리 {@code POST /api/v1/store-joins/{id}/withdraw},
 * {@code StoreJoinService.withdraw})로 부르고, 미정산 확인 같은 선행 조건을 건너뛰지 않는다.
 * 탈퇴 신청 중에는 새 가게 쿠폰 발급만 막고 받은 · 적용된 쿠폰은 그대로 둔다(D25 협의, CONTRACTS_API 3.4).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class CouponStoreWithdrawalTest {

    private static final String PASSWORD = "password1";
    /** 2026-12-01 10:00 Asia/Seoul */
    private static final Instant NOW = Instant.parse("2026-12-01T01:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AccountService accounts;

    @Autowired
    AppClock clock;

    @Autowired
    ReservationStateService reservationStates;

    @Autowired
    EntityManager entityManager;

    @Autowired
    CouponLimitRepository limits;

    long region;
    long store;
    long otherStore;
    long event;
    long otherEvent;
    long customer;
    MockHttpSession owner;
    MockHttpSession association;

    @BeforeEach
    void seed() throws Exception {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('쿠폰 탈퇴 권역')");
        store = store("탈퇴 가게");
        otherStore = store("다른 가게");
        event = event(store);
        otherEvent = event(otherStore);
        customer = insert("INSERT INTO customer (type) VALUES ('member')");
        String ownerLogin = "cw" + System.nanoTime();
        accounts.createOwner(store, ownerLogin, PASSWORD);
        owner = login(ownerLogin);
        String associationLogin = "cw" + System.nanoTime();
        accounts.createAssociation(region, associationLogin, PASSWORD);
        association = login(associationLogin);
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void 탈퇴_처리하면_그_가게의_미예약_다운로드됨만_적용_취소되고_방문한_적용됨_사용_완료_다른_가게_쿠폰은_그대로_FR_CPN_07_4_9()
            throws Exception {
        long downloaded = coupon(event, store, "downloaded", null);
        // 최종 탈퇴는 남은 신청 · 확정 예약이 없어야 하므로(#401) 방문 처리 뒤 사용 확인 전인 적용 쿠폰.
        // 방문 할인 · 수수료 · 정정이 그 할인을 계속 읽으므로 그대로 둔다(F11, E28 #492)
        long applied = coupon(event, store, "applied", visited(store));
        long used = coupon(event, store, "used", visited(store));
        // 예약 취소로 이미 적용 취소된 쿠폰(연결 유지)과 기한이 지났지만 아직 만료 처리 전인 쿠폰도 건드리지 않는다
        long canceledByReservation = coupon(event, store, "apply_canceled", reservation(store, "canceled"));
        long dueNotYetExpired = coupon(event, store, "downloaded", null);
        jdbc.update("UPDATE coupon SET expires_at = ? WHERE id = ?", NOW_UTC, dueNotYetExpired);
        long otherDownloaded = coupon(otherEvent, otherStore, "downloaded", null);
        long otherApplied = coupon(otherEvent, otherStore, "applied", reservation(otherStore, "confirmed"));
        // 예약이 있는 달의 정산도 확정돼야 한다(#401)
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-12', 'confirmed', ?)",
                region, NOW_UTC);

        requestWithdrawal().andExpect(status().isOk());
        withdraw().andExpect(status().isOk()).andExpect(jsonPath("$.joinStatus").value("withdrawn"));

        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
        assertThat(statusOf(applied)).isEqualTo("applied");
        assertThat(statusOf(used)).isEqualTo("used");
        assertThat(statusOf(canceledByReservation)).isEqualTo("apply_canceled");
        assertThat(statusOf(dueNotYetExpired)).isEqualTo("downloaded"); // 만료 작업이 기간 만료로 바꾼다
        assertThat(statusOf(otherDownloaded)).isEqualTo("downloaded");
        assertThat(statusOf(otherApplied)).isEqualTo("applied");
    }

    @Test
    void 탈퇴로_적용_취소된_쿠폰만_30일_제한에서_빠지고_예약_취소로_적용_취소된_쿠폰은_계속_센다_FR_CPN_04_10() throws Exception {
        Member released = member();
        long downloaded = coupon(released.customerId(), event, store, "downloaded", null);
        Member kept = member();
        coupon(kept.customerId(), event, store, "apply_canceled", reservation(store, "canceled"));
        jdbc.update("INSERT INTO settlement (region_id, month, status, confirmed_at) VALUES (?, '2026-12', 'confirmed', ?)",
                region, NOW_UTC);

        requestWithdrawal().andExpect(status().isOk());
        withdraw().andExpect(status().isOk());

        assertThat(statusOf(downloaded)).isEqualTo("apply_canceled");
        assertThat(jdbc.queryForObject("SELECT reservation_id FROM coupon WHERE id = ?", Long.class, downloaded)).isNull();
        // 탈퇴한 가게는 손님에게 보이지 않아 상세는 404, 내 쿠폰의 재다운로드 판단은 가게 상태로 unavailable이다.
        // 제한 계산 자체는 다운로드 · 쿠폰 상세가 쓰는 읽기로 본다
        assertThat(countedForLimit(released.customerId())).isZero();
        assertThat(countedForLimit(kept.customerId())).isEqualTo(1);
    }

    @Test
    void 탈퇴_신청만_했거나_처리가_거절되면_쿠폰은_그대로() throws Exception {
        long downloaded = coupon(event, store, "downloaded", null);
        long applied = coupon(event, store, "applied", reservation(store, "confirmed"));

        withdraw().andExpect(status().isConflict()); // 신청 전이라 처리할 수 없다
        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
        assertThat(statusOf(applied)).isEqualTo("applied");

        requestWithdrawal().andExpect(status().isOk()); // 신청만으로는 받은 쿠폰을 취소하지 않는다(최종 탈퇴 때만, FR-STO-03 #3)
        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
        assertThat(statusOf(applied)).isEqualTo("applied");
    }

    @Test
    void 탈퇴_신청_중이면_쿠폰_상세는_unavailable이고_내_쿠폰은_보이며_새_발급은_409이고_발급_수는_그대로() throws Exception {
        Member holder = member();
        long held = coupon(holder.customerId(), event, store, "downloaded", null);
        Member fresh = member();
        offer(fresh, store).andExpect(jsonPath("$.downloadStatus").value("available")); // 신청 전

        requestWithdrawal().andExpect(status().isOk());

        offer(fresh, store)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.event.eventId").value(String.valueOf(event)))
                .andExpect(jsonPath("$.downloadStatus").value("unavailable"));
        offer(holder, store)
                .andExpect(jsonPath("$.downloadStatus").value("unavailable"))
                .andExpect(jsonPath("$.myCoupons[*].couponId").value(Matchers.contains(String.valueOf(held))));
        download(fresh, store)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        assertThat(issuedCount(event)).isZero();
        assertThat(couponCount(fresh.customerId())).isZero();
        assertThat(statusOf(held)).isEqualTo("downloaded");

        // 정상 운영 가게의 발급은 그대로
        download(fresh, otherStore).andExpect(status().isCreated());
        assertThat(issuedCount(otherEvent)).isEqualTo(1);
    }

    @Test
    void 가입_상태가_승인으로_돌아오면_새_발급이_다시_된다() throws Exception {
        Member member = member();
        requestWithdrawal().andExpect(status().isOk());
        download(member, store).andExpect(status().isConflict());

        jdbc.update("UPDATE store SET join_status = 'approved' WHERE id = ?", store); // 철회 API는 없다. 상태만으로 판단

        offer(member, store).andExpect(jsonPath("$.downloadStatus").value("available"));
        download(member, store).andExpect(status().isCreated());
        assertThat(issuedCount(event)).isEqualTo(1);
    }

    @Test
    void 탈퇴_신청_전에_적용된_쿠폰은_신청_뒤에도_방문_할인과_사용_확인이_된다() throws Exception {
        long reservation = reservation(store, "confirmed");
        long applied = coupon(event, store, "applied", reservation);
        requestWithdrawal().andExpect(status().isOk());

        mvc.perform(post("/api/v1/owner/reservations/" + reservation + "/visit").session(owner).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"visitAmount\": 30000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.couponDiscountAmount").value(3000));
        mvc.perform(post("/api/v1/owner/reservations/" + reservation + "/coupon-use").session(owner)
                        .with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("used"));
        assertThat(statusOf(applied)).isEqualTo("used");
    }

    @Test
    void 탈퇴_신청_뒤_기존_예약이_가게_측_취소되면_그_예약의_쿠폰만_되돌린다() throws Exception {
        long requested = reservation(store, "confirmed");
        long applied = coupon(event, store, "applied", requested);
        long downloaded = coupon(event, store, "downloaded", null);
        requestWithdrawal().andExpect(status().isOk());

        reservationStates.cancelByOwner(store, requested, "가게 사정"); // 사장님 확정 취소(D28)

        // 12-04 최종 계약 6장(D30 #491): 가게 측 취소는 복원 후보. 탈퇴 신청 중은 최종 탈퇴가 아니라 막지 않는다(예전: 적용 취소)
        assertThat(statusOf(applied)).isEqualTo("downloaded");
        assertThat(jdbc.queryForObject("SELECT reservation_id FROM coupon WHERE id = ?", Long.class, applied)).isNull();
        assertThat(statusOf(downloaded)).isEqualTo("downloaded");
    }

    // ---- 준비 ----

    private record Member(long customerId, MockHttpSession session) {
    }

    /** 로그인한 회원(회원가입이 손님 정보를 만든다). */
    private Member member() throws Exception {
        String loginId = "cm" + System.nanoTime();
        long accountId = accounts.signupCustomer(loginId, PASSWORD, "회원", null, null).id();
        long customerId = jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, accountId);
        return new Member(customerId, login(loginId));
    }

    private ResultActions offer(Member member, long storeId) throws Exception {
        return mvc.perform(get("/api/v1/coupon-offers/" + storeId).session(member.session()));
    }

    private ResultActions download(Member member, long storeId) throws Exception {
        return mvc.perform(post("/api/v1/coupons").session(member.session()).with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON).content("{\"storeId\":\"" + storeId + "\"}"));
    }

    private int issuedCount(long eventId) {
        return jdbc.queryForObject("SELECT issued_count FROM coupon_policy WHERE id = ?", Integer.class, eventId);
    }

    /** 30일 발급 제한에 세는 이 회원의 그 행사 쿠폰 수(쿠폰 상세 · 다운로드가 쓰는 읽기 그대로). */
    private int countedForLimit(long customerId) {
        return limits.findPastDownloads(customerId, event).size();
    }

    private int couponCount(long customerId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM coupon WHERE customer_id = ?", Integer.class, customerId);
    }

    /**
     * 사장님 탈퇴 신청. 테스트 트랜잭션 안이라 커밋 대신 flush해서, 네이티브 SQL로 읽는 쿠폰 발급 판단이 바뀐 가입 상태를
     * 보게 한다(실제로는 신청이 커밋된 뒤의 요청이다).
     */
    private ResultActions requestWithdrawal() throws Exception {
        ResultActions result = mvc.perform(post("/api/v1/owner/store/withdrawal").session(owner).with(TestCsrf.csrf(mvc)));
        entityManager.flush();
        return result;
    }

    private ResultActions withdraw() throws Exception {
        return mvc.perform(post("/api/v1/store-joins/{id}/withdraw", store).session(association).with(TestCsrf.csrf(mvc)));
    }

    private long store(String name) {
        return insert("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, closed_days)
                VALUES (%d, '%s', 'cafe', 'center', 'approved', '10:00', '22:00', '')
                """.formatted(region, name));
    }

    /** 확정된 정액 할인 3,000원 행사(쿠폰 기간 7일). */
    private long event(long storeId) {
        return insert("INSERT INTO coupon_policy (store_id, benefit_type, discount_amount, valid_days, total_quantity, "
                + "issued_count, confirmed_at) VALUES (" + storeId + ", 'fixed_discount', 3000, 7, 10, 0, UTC_TIMESTAMP(6))");
    }

    /** 실제 방문 처리된 예약처럼 방문 시각 · 귀속 월(방문 처리 달, D #427)을 채운다 */
    private long visited(long storeId) {
        long id = reservation(storeId, "visited");
        jdbc.update("UPDATE reservation SET visited_at = start_at, settlement_month = '2026-12' WHERE id = ?", id);
        return id;
    }

    private long reservation(long storeId, String status) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at)
                VALUES (?, ?, ?, ?, 2, ?, ?)
                """, "R" + UUID.randomUUID().toString().substring(0, 12), storeId, customer,
                NOW_UTC.plusHours(5), status, NOW_UTC.minusDays(1));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    /** 하루 전에 받은 쿠폰(만료 시각은 다운로드 + 7 × 24시간). */
    private long coupon(long eventId, long storeId, String status, Long reservationId) {
        return coupon(customer, eventId, storeId, status, reservationId);
    }

    private long coupon(long customer, long eventId, long storeId, String status, Long reservationId) {
        LocalDateTime downloadedAt = NOW_UTC.minusDays(1);
        jdbc.update("""
                INSERT INTO coupon (customer_id, coupon_policy_id, target_store_id, downloaded_at, expires_at, status,
                                    reservation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, customer, eventId, storeId, downloadedAt, downloadedAt.plusDays(7), status, reservationId);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private String statusOf(long coupon) {
        return jdbc.queryForObject("SELECT status FROM coupon WHERE id = ?", String.class, coupon);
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

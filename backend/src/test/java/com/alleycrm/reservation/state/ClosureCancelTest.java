package com.alleycrm.reservation.state;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.reservation.ClosureCancelResult;
import com.alleycrm.reservation.ClosureTarget;
import com.alleycrm.reservation.Reservation;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * D30 #491 휴업 취소 · 전액 환불 공통 로직(12-04 최종 계약 1-4 · 1-5 · 5장 · 9장). C26 휴업 PUT이 부를 서비스 메서드를
 * 서비스 경로로 검증한다. 취소 상세(cancelDetail) · 실제 환불액(refundAmount) 기록과 사장님 확정 취소 · 자동 취소 쪽 기록도 같이 고정한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClosureCancelTest {

    /** 2026-12-05 10:00 Asia/Seoul */
    static final Instant NOW = Instant.parse("2026-12-05T01:00:00Z");
    static final LocalDate START = LocalDate.of(2026, 12, 7);
    static final LocalDate END = LocalDate.of(2026, 12, 9);

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    ReservationStateService states;
    @Autowired
    WalletService wallets;
    @Autowired
    PlatformTransactionManager txManager;
    @Autowired
    ObjectMapper json;

    TransactionTemplate tx;
    long region;
    long store;
    long otherStore;
    long member;
    long guest;
    long freeGuest;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        tx = new TransactionTemplate(txManager);
        region = insert("INSERT INTO region (name) VALUES ('휴업 권역')");
        store = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, capacity_per_slot, cancel_deadline_hours)"
                + " VALUES (" + region + ", '휴업 가게', 'cafe', 'center', 'approved', '00:00', '23:59', 10, 2)");
        otherStore = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, capacity_per_slot)"
                + " VALUES (" + region + ", '다른 가게', 'cafe', 'center', 'approved', '00:00', '23:59', 10)");
        jdbc.update("INSERT INTO account (login_id, password_hash, role, store_id) VALUES ('closure-owner', 'x', 'owner', ?)", store);
        long account = insert("INSERT INTO account (login_id, password_hash, role) VALUES ('closure-member', 'x', 'customer')");
        member = insert("INSERT INTO customer (type, account_id, name) VALUES ('member', " + account + ", '김회원')");
        guest = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '이손님', '01011112222')");
        freeGuest = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', '박손님', '01033334444')");
        wallets.post(WalletOwner.customer(member), WalletTxType.CHARGE, 100_000, null);
    }

    @AfterEach
    void clean() {
        clock.reset();
        for (String t : new String[] {"notification", "wallet_tx", "wallet", "reservation", "customer", "account", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    @Test
    void 휴업_범위의_시작_전_확정_예약만_대상이고_미리보기는_아무것도_바꾸지_않는다() {
        long before = confirmed(store, guest, "2026-12-06T14:59:00Z", 0); // 12-06 23:59 서울, 시작일 전
        long first = confirmed(store, guest, "2026-12-06T15:00:00Z", 10_000); // 12-07 00:00 서울, 시작일 포함
        long m = confirmed(store, member, "2026-12-08T03:00:00Z", 20_000);
        long last = confirmed(store, freeGuest, "2026-12-09T14:59:00Z", 0); // 12-09 23:59 서울, 종료 예정일 포함
        long after = confirmed(store, guest, "2026-12-09T15:00:00Z", 0); // 12-10 00:00 서울, 끝 제외
        insertReservation(store, guest, "2026-12-08T04:00:00Z", "canceled", 0);
        insertReservation(store, guest, "2026-12-08T05:00:00Z", "visited", 0);
        confirmed(otherStore, guest, "2026-12-08T03:00:00Z", 0);

        List<ClosureTarget> targets = states.closureTargets(store, START, END);

        assertThat(targets).extracting(ClosureTarget::reservationId).containsExactly(first, m, last);
        assertThat(targets).extracting(ClosureTarget::refundAmount).containsExactly(10_000L, 20_000L, 0L);
        assertThat(targets).extracting(ClosureTarget::depositAmount).containsExactly(10_000, 20_000, 0);
        assertThat(targets.get(1).maskedName()).isEqualTo("김*원");
        assertThat(states.closureTargets(store, START, null)).extracting(ClosureTarget::reservationId)
                .containsExactly(first, m, last, after); // 무기한
        assertThat(statusOf(before)).isEqualTo("confirmed");
        assertThat(count("SELECT COUNT(*) FROM reservation r JOIN store s ON s.id = r.store_id WHERE r.status = 'confirmed' AND s.region_id = " + region)).isEqualTo(6);
        assertThat(refunds("")).isZero();
    }

    @Test
    void 휴업_취소는_가게_측_취소_closure로_남기고_실제_환불액을_기록하며_한_번만_돌려준다() {
        long g = confirmed(store, guest, "2026-12-06T15:00:00Z", 10_000);
        long m = confirmed(store, member, "2026-12-08T03:00:00Z", 20_000);
        long free = confirmed(store, freeGuest, "2026-12-09T03:00:00Z", 0);
        long out = confirmed(store, member, "2026-12-10T03:00:00Z", 20_000);
        long memberBalance = wallets.balance(WalletOwner.customer(member));

        ClosureCancelResult result = tx.execute(t -> states.cancelForClosure(store, START, END));

        assertThat(result.reservationIds()).containsExactly(g, m, free);
        assertThat(result.canceledCount()).isEqualTo(3);
        assertThat(result.totalRefund()).isEqualTo(30_000);
        for (long id : List.of(g, m, free)) {
            Map<String, Object> row = row(id);
            assertThat(row.get("status")).isEqualTo("canceled");
            assertThat(row.get("cancel_reason")).isEqualTo("store_rejected");
            assertThat(row.get("cancel_detail")).isEqualTo("closure");
            assertThat(row.get("cancel_note")).isNull();
        }
        assertThat(row(g).get("refund_amount")).isEqualTo(10_000);
        assertThat(row(m).get("refund_amount")).isEqualTo(20_000);
        assertThat(row(free).get("refund_amount")).isEqualTo(0); // 돌려줄 돈이 없으면 0(null 아님)
        assertThat(statusOf(out)).isEqualTo("confirmed");
        assertThat(wallets.balance(WalletOwner.customer(member))).isEqualTo(memberBalance + 20_000);
        assertThat(refunds(" AND t.guest_phone = '01011112222' AND t.amount = 10000")).isEqualTo(1);
        assertThat(refunds("")).isEqualTo(2);

        // 같은 범위를 다시 처리하면 이미 취소된 예약은 건너뛴다: 0건 · 0원, 환불 거래도 늘지 않는다
        ClosureCancelResult again = tx.execute(t -> states.cancelForClosure(store, START, END));
        assertThat(again.canceledCount()).isZero();
        assertThat(again.totalRefund()).isZero();
        assertThat(refunds("")).isEqualTo(2);
        assertThat(row(m).get("refund_amount")).isEqualTo(20_000);
    }

    @Test
    void 이미_시작한_예약은_건너뛰고_무기한_휴업은_장기_예약까지_취소한다() {
        long started = confirmed(store, guest, "2026-12-05T00:30:00Z", 10_000); // 오늘 09:30 서울, 지금(10:00)보다 앞
        long today = confirmed(store, guest, "2026-12-05T05:00:00Z", 10_000);
        long longTerm = confirmed(store, member, "2027-01-20T03:00:00Z", 20_000); // 기간을 줄이기 전에 받은 장기 예약

        ClosureCancelResult result = tx.execute(t -> states.cancelForClosure(store, LocalDate.of(2026, 12, 5), null));

        assertThat(result.reservationIds()).containsExactly(today, longTerm);
        assertThat(result.totalRefund()).isEqualTo(30_000);
        assertThat(statusOf(started)).isEqualTo("confirmed");
    }

    @Test
    void 트랜잭션_없이_부르면_거절하고_아무것도_바꾸지_않는다() {
        long m = confirmed(store, member, "2026-12-08T03:00:00Z", 20_000);

        assertThatThrownBy(() -> states.cancelForClosure(store, START, END)).isInstanceOf(IllegalTransactionStateException.class);
        assertThat(statusOf(m)).isEqualTo("confirmed");
    }

    @Test
    void 중간에_실패하면_앞서_취소한_예약과_환불까지_모두_롤백된다() {
        long m = confirmed(store, member, "2026-12-07T03:00:00Z", 20_000);
        // 개인정보가 파기돼 전화번호가 없는 비회원: 환불 기록(전화번호도 지갑도 없음)이 DB 제약에 걸린다
        long noPhone = insert("INSERT INTO customer (type, name, phone) VALUES ('guest', NULL, NULL)");
        long broken = confirmed(store, noPhone, "2026-12-08T03:00:00Z", 10_000);
        long memberBalance = wallets.balance(WalletOwner.customer(member));

        assertThatThrownBy(() -> tx.execute(t -> states.cancelForClosure(store, START, END))).isInstanceOf(RuntimeException.class);

        assertThat(statusOf(m)).isEqualTo("confirmed");
        assertThat(statusOf(broken)).isEqualTo("confirmed");
        assertThat(row(m).get("cancel_detail")).isNull();
        assertThat(row(m).get("refund_amount")).isNull();
        assertThat(wallets.balance(WalletOwner.customer(member))).isEqualTo(memberBalance);
        assertThat(refunds("")).isZero();
        assertThat(count("SELECT COUNT(*) FROM notification WHERE JSON_UNQUOTE(JSON_EXTRACT(payload, '$.reservationId')) IN ('" + m + "', '" + broken + "')")).isZero(); // 커밋 뒤 알림도 나가지 않는다
    }

    @Test
    void 휴업_저장이_뒤에서_실패해도_취소와_환불이_같이_롤백된다() {
        long m = confirmed(store, member, "2026-12-08T03:00:00Z", 20_000);

        assertThatThrownBy(() -> tx.executeWithoutResult(t -> {
            states.cancelForClosure(store, START, END);
            throw new IllegalStateException("일정 저장 실패");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(statusOf(m)).isEqualTo("confirmed");
        assertThat(refunds("")).isZero();
    }

    @Test
    void 휴업_취소가_먼저_잠그면_같은_예약의_손님_취소는_기다렸다가_conflict_환불은_한_번() throws Exception {
        long m = confirmed(store, member, "2026-12-08T03:00:00Z", 20_000);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        CompletableFuture<ClosureCancelResult> closure = CompletableFuture.supplyAsync(() -> tx.execute(t -> {
            ClosureCancelResult r = states.cancelForClosure(store, START, END);
            locked.countDown();
            await(release);
            return r;
        }));
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Reservation> customer = CompletableFuture.supplyAsync(() -> states.cancelByCustomer(member, m));
        Thread.sleep(300);
        assertThat(customer).isNotDone(); // 예약 행 잠금에서 기다린다
        release.countDown();

        assertThat(closure.get(10, TimeUnit.SECONDS).canceledCount()).isEqualTo(1);
        assertThatThrownBy(() -> customer.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                .cause().extracting(e -> ((ApiException) e).errorCode()).isEqualTo(ErrorCode.CONFLICT);
        assertThat(row(m).get("cancel_detail")).isEqualTo("closure");
        assertThat(row(m).get("refund_amount")).isEqualTo(20_000);
        assertThat(refunds("")).isEqualTo(1);
    }

    @Test
    void 손님_취소가_먼저_잠그면_휴업_취소는_그_예약을_건너뛰고_환불은_한_번() throws Exception {
        long m = confirmed(store, member, "2026-12-08T03:00:00Z", 20_000);
        long g = confirmed(store, guest, "2026-12-09T03:00:00Z", 10_000);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        CompletableFuture<Reservation> customer = CompletableFuture.supplyAsync(() -> tx.execute(t -> {
            Reservation r = states.cancelByCustomer(member, m);
            locked.countDown();
            await(release);
            return r;
        }));
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<ClosureCancelResult> closure = CompletableFuture.supplyAsync(() -> tx.execute(t -> states.cancelForClosure(store, START, END)));
        Thread.sleep(300);
        assertThat(closure).isNotDone();
        release.countDown();

        customer.get(10, TimeUnit.SECONDS);
        ClosureCancelResult result = closure.get(10, TimeUnit.SECONDS);
        assertThat(result.reservationIds()).containsExactly(g);
        assertThat(result.totalRefund()).isEqualTo(10_000);
        assertThat(row(m).get("cancel_reason")).isEqualTo("customer_canceled");
        assertThat(row(m).get("cancel_detail")).isNull();
        assertThat(refunds(" AND t.reservation_id = " + m)).isEqualTo(1);
    }

    @Test
    void 사장님_확정_취소도_실제_환불액을_남긴다_예약금이_없으면_0() {
        long m = confirmed(store, member, "2026-12-08T03:00:00Z", 20_000);
        long free = confirmed(store, freeGuest, "2026-12-08T04:00:00Z", 0);

        Reservation r = states.cancelByOwner(store, m, "재료 소진");
        states.cancelByOwner(store, free, "재료 소진");

        assertThat(r.getRefundAmount()).isEqualTo(20_000); // 응답에 쓰는 같은 객체
        assertThat(r.getCancelDetail()).isNull();
        assertThat(row(m).get("refund_amount")).isEqualTo(20_000);
        assertThat(row(free).get("refund_amount")).isEqualTo(0);
        assertThat(row(m).get("cancel_detail")).isNull();
    }

    @Test
    void 자동_취소는_휴업이면_closure_운영_중단이면_상세_없이_전액_환불_영업_중이면_환불_없음() {
        long m = confirmed(store, member, "2026-12-02T03:00:00Z", 20_000); // 이틀 전 지남 = 자동 취소 대상
        long g = confirmed(otherStore, guest, "2026-12-02T03:00:00Z", 10_000);
        jdbc.update("UPDATE store SET business_status = 'paused', business_status_changed_at = '2026-12-01 00:00:00' WHERE id = ?", store);
        jdbc.update("UPDATE store SET business_status = 'closed', business_status_changed_at = '2026-12-01 00:00:00' WHERE id = ?", otherStore);
        long normalStore = insert("INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time) VALUES ("
                + region + ", '영업 가게', 'cafe', 'center', 'approved', '00:00', '23:59')");
        long n = confirmed(normalStore, freeGuest, "2026-12-02T03:00:00Z", 10_000);

        assertThat(states.autoCancelDue()).isEqualTo(3);

        assertThat(row(m)).containsEntry("cancel_reason", "store_rejected").containsEntry("cancel_detail", "closure")
                .containsEntry("refund_amount", 20_000);
        assertThat(row(g)).containsEntry("cancel_reason", "store_rejected").containsEntry("refund_amount", 10_000);
        assertThat(row(g).get("cancel_detail")).isNull();
        assertThat(row(n)).containsEntry("cancel_reason", "auto_canceled");
        assertThat(row(n).get("refund_amount")).isNull();
        assertThat(row(n).get("cancel_detail")).isNull();
        assertThat(refunds(" AND t.reservation_id = " + n)).isZero();
    }

    @Test
    void 손님_내_예약과_사장님_목록에_cancelDetail과_refundAmount가_나온다() throws Exception {
        long m = confirmed(store, member, "2026-12-08T03:00:00Z", 20_000);
        tx.execute(t -> states.cancelForClosure(store, START, END));
        confirmed(store, member, "2026-12-08T05:00:00Z", 20_000); // 휴업 뒤 남은 확정 예약(취소 전 값 비교용)

        mvc.perform(get("/api/v1/reservations/mine").with(user("closure-member")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].reservations[0].id").value(String.valueOf(m)))
                .andExpect(jsonPath("$.items[0].reservations[0].cancelReason").value("store_rejected"))
                .andExpect(jsonPath("$.items[0].reservations[0].cancelDetail").value("closure"))
                .andExpect(jsonPath("$.items[0].reservations[0].refundAmount").value(20_000))
                .andExpect(jsonPath("$.items[1].reservations[0].cancelDetail").isEmpty())
                .andExpect(jsonPath("$.items[1].reservations[0].refundAmount").isEmpty());
        mvc.perform(get("/api/v1/owner/reservations").param("date", "2026-12-08").with(user("closure-owner")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].cancelDetail").value("closure"))
                .andExpect(jsonPath("$.items[0].refundAmount").value(20_000))
                .andExpect(jsonPath("$.items[1].cancelDetail").isEmpty())
                .andExpect(jsonPath("$.items[1].refundAmount").isEmpty());
        mvc.perform(get("/api/v1/owner/reservations/" + m).with(user("closure-owner")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancelDetail").value("closure"))
                .andExpect(jsonPath("$.refundAmount").value(20_000));
    }

    @Test
    void 비회원_조회_목록과_손님_내_예약_취소_응답이_휴업_가게_측_일반_미방문_손님_취소를_구분한다() throws Exception {
        // 같은 손님(비회원 · 회원)마다 휴업 취소 · 사장님 확정 취소 · 손님 취소 · 일반 미방문 · 남은 확정 예약
        long gClosure = confirmed(store, guest, "2026-12-08T03:00:00Z", 10_000);
        long gOwner = confirmed(otherStore, guest, "2026-12-08T04:00:00Z", 10_000);
        long gCustomer = confirmed(otherStore, guest, "2026-12-08T05:00:00Z", 10_000);
        long gNoShow = confirmed(otherStore, guest, "2026-12-02T03:00:00Z", 10_000); // 이틀 전 지남 · 영업 중 가게
        long gOpen = confirmed(otherStore, guest, "2026-12-10T03:00:00Z", 10_000);
        long mClosure = confirmed(store, member, "2026-12-08T06:00:00Z", 10_000);
        long mOwner = confirmed(otherStore, member, "2026-12-08T07:00:00Z", 10_000);
        long mCustomer = confirmed(otherStore, member, "2026-12-08T08:00:00Z", 10_000);
        long mNoShow = confirmed(otherStore, member, "2026-12-02T04:00:00Z", 10_000);
        long mOpen = confirmed(otherStore, member, "2026-12-10T04:00:00Z", 10_000);

        tx.execute(t -> states.cancelForClosure(store, START, END));
        states.cancelByOwner(otherStore, gOwner, "재료 소진");
        states.cancelByOwner(otherStore, mOwner, "재료 소진");
        states.cancelByCustomer(guest, gCustomer);
        states.autoCancelDue();

        // 회원 손님 취소 응답(POST)도 같은 Reservation 모양
        mvc.perform(post("/api/v1/reservations/{id}/cancel", mCustomer).with(user("closure-member")).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancelReason").value("customer_canceled"))
                .andExpect(jsonPath("$.cancelDetail").isEmpty())
                .andExpect(jsonPath("$.refundAmount").value(10_000));

        // 비회원 예약 확인(C13): 그 예약 하나
        String reservationNo = jdbc.queryForObject("SELECT reservation_no FROM reservation WHERE id = ?", String.class, gClosure);
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/v1/guest/lookup").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reservationNo\":\"" + reservationNo + "\",\"phone\":\"01011112222\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(String.valueOf(gClosure)))
                .andExpect(jsonPath("$.cancelReason").value("store_rejected"))
                .andExpect(jsonPath("$.cancelDetail").value("closure"))
                .andExpect(jsonPath("$.cancelNote").isEmpty())
                .andExpect(jsonPath("$.refundAmount").value(10_000))
                .andReturn().getRequest().getSession(false);

        // 비회원 예약 목록
        JsonNode guestItems = json.readTree(mvc.perform(get("/api/v1/guest/reservations").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("items");
        Map<Long, JsonNode> guestById = byId(guestItems);
        assertThat(guestById).containsOnlyKeys(gClosure, gOwner, gCustomer, gNoShow, gOpen);
        assertCancel(guestById.get(gClosure), "store_rejected", "closure", null, 10_000);
        assertCancel(guestById.get(gOwner), "store_rejected", null, "재료 소진", 10_000);
        assertCancel(guestById.get(gCustomer), "customer_canceled", null, null, 10_000);
        assertCancel(guestById.get(gNoShow), "auto_canceled", null, null, null);
        assertCancel(guestById.get(gOpen), null, null, null, null);
        assertThat(guestById.get(gOpen).get("status").asString()).isEqualTo("confirmed");

        // 회원 내 예약(G-04 목록 · 상세가 같이 쓰는 응답)
        JsonNode groups = json.readTree(mvc.perform(get("/api/v1/reservations/mine").with(user("closure-member")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("items");
        List<JsonNode> mine = new ArrayList<>();
        groups.forEach(g -> g.get("reservations").forEach(mine::add));
        Map<Long, JsonNode> mineById = byId(mine);
        assertThat(mineById).containsOnlyKeys(mClosure, mOwner, mCustomer, mNoShow, mOpen);
        assertCancel(mineById.get(mClosure), "store_rejected", "closure", null, 10_000);
        assertCancel(mineById.get(mOwner), "store_rejected", null, "재료 소진", 10_000);
        assertCancel(mineById.get(mCustomer), "customer_canceled", null, null, 10_000);
        assertCancel(mineById.get(mNoShow), "auto_canceled", null, null, null);
        assertCancel(mineById.get(mOpen), null, null, null, null);
        assertThat(mineById.get(mOpen).get("status").asString()).isEqualTo("confirmed");
    }

    private static Map<Long, JsonNode> byId(Iterable<JsonNode> items) {
        Map<Long, JsonNode> byId = new HashMap<>();
        items.forEach(i -> byId.put(Long.parseLong(i.get("id").asString()), i));
        return byId;
    }

    /** 계약 「예약 응답」: 취소 사유 · 휴업 여부(cancelDetail) · 사장님 사유 · 실제 환불액. null은 칸이 있고 값이 null이어야 한다 */
    private static void assertCancel(JsonNode r, String reason, String detail, String note, Integer refund) {
        assertThat(text(r, "cancelReason")).as("cancelReason").isEqualTo(reason);
        assertThat(text(r, "cancelDetail")).as("cancelDetail").isEqualTo(detail);
        assertThat(text(r, "cancelNote")).as("cancelNote").isEqualTo(note);
        assertThat(r.has("refundAmount")).as("refundAmount 칸").isTrue();
        assertThat(r.get("refundAmount").isNull() ? null : r.get("refundAmount").asInt()).as("refundAmount").isEqualTo(refund);
    }

    private static String text(JsonNode node, String field) {
        assertThat(node.has(field)).as(field + " 칸").isTrue();
        return node.get(field).isNull() ? null : node.get(field).asString();
    }

    @Test
    void 잘못된_범위는_거절한다() {
        assertThatThrownBy(() -> states.closureTargets(store, END, START)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> states.closureTargets(store, null, END)).isInstanceOf(IllegalArgumentException.class);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("시간 초과");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** 확정 예약 + 예약금 납부 거래(회원은 지갑에서, 비회원은 전화번호 기록) */
    private long confirmed(long storeId, long customerId, String startUtc, int deposit) {
        long id = insertReservation(storeId, customerId, startUtc, "confirmed", deposit);
        if (deposit > 0) {
            String type = jdbc.queryForObject("SELECT type FROM customer WHERE id = ?", String.class, customerId);
            if ("member".equals(type)) {
                wallets.post(WalletOwner.customer(customerId), WalletTxType.DEPOSIT_PAID, -deposit, id);
            } else {
                String phone = jdbc.queryForObject("SELECT phone FROM customer WHERE id = ?", String.class, customerId);
                // 전화번호가 파기된 비회원은 납부 당시 번호로 기록이 남아 있는 상태를 흉내 낸다
                wallets.recordGuest(phone == null ? "01000000000" : phone, WalletTxType.DEPOSIT_PAID, -deposit, id);
            }
        }
        return id;
    }

    private long insertReservation(long storeId, long customerId, String startUtc, String status, int deposit) {
        String extra = switch (status) {
            case "canceled" -> ", cancel_reason, canceled_at) VALUES (%s, 'customer_canceled', '2026-12-04 00:00:00')";
            case "visited" -> ", visit_amount, visited_at) VALUES (%s, 10000, '2026-12-04 00:00:00')";
            default -> ", confirmed_at) VALUES (%s, '2026-12-01 00:00:00')";
        };
        String values = "'" + java.util.UUID.randomUUID().toString().substring(0, 8) + "', " + storeId + ", " + customerId + ", '"
                + startUtc.replace("T", " ").replace("Z", "") + "', 2, '" + status + "', '2026-12-01 00:00:00', " + deposit;
        return insert("INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, deposit_amount"
                + extra.formatted(values));
    }

    private Map<String, Object> row(long id) {
        return jdbc.queryForMap("SELECT status, cancel_reason, cancel_detail, cancel_note, refund_amount FROM reservation WHERE id = ?", id);
    }

    private String statusOf(long id) {
        return jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, id);
    }

    /** 이 테스트 권역 예약의 환불 거래 수(다른 테스트가 남긴 행은 세지 않는다). extra는 wallet_tx 별칭 t 기준 추가 조건 */
    private long refunds(String extra) {
        return count("SELECT COUNT(*) FROM wallet_tx t JOIN reservation r ON r.id = t.reservation_id JOIN store s ON s.id = r.store_id"
                + " WHERE t.type = 'deposit_refunded' AND s.region_id = " + region + extra);
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

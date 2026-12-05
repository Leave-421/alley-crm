package com.alleycrm.reservation.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.common.TestCsrf;
import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.reservation.ReservationStateService;
import java.time.Instant;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

/** D5 예약 운영 설정 · 슬롯 계산(FR-RSV-05 #1 ~ #6). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SlotSettingsTest {

    /** 2026-11-27(금) 10:00 Asia/Seoul */
    static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppClock clock;
    @Autowired
    ObjectMapper json;
    @Autowired
    ReservationStateService reservationStates;

    long storeId;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        jdbc.update("INSERT INTO region (name) VALUES ('권역')");
        long region = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        // 기본값(기간 7일 · 슬롯 30분 · 동시 1건) 그대로, 영업 10:00 ~ 22:00, 월요일 휴무
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time, closed_days)
                VALUES (?, '가게', 'cafe', 'center', 'approved', '10:00', '22:00', 'mon')
                """, region);
        storeId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("INSERT INTO account (login_id, password_hash, role, store_id) VALUES ('owner1', 'x', 'owner', ?)", storeId);
    }

    @AfterEach
    void clean() {
        clock.reset();
        for (String t : new String[] {"share_consent", "reservation", "customer", "account", "store", "region"}) {
            jdbc.update("DELETE FROM " + t);
        }
    }

    // ---- 설정 저장

    @Test
    void FR_RSV_05_1_취소_마감을_24시간보다_이르게_잡으면_거절() throws Exception {
        saveSettings(Map.of("cancelDeadlineHours", 30))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("invalid"));
    }

    @Test
    void FR_RSV_05_6_예약_가능_기간은_1에서_7일만_받는다_D30() throws Exception {
        for (Object bad : new Object[] {8, 0, -1, 60}) {
            saveSettings(Map.of("bookingWindowDays", bad))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("invalid"));
        }
        Map<String, Object> missing = new HashMap<>();
        missing.put("bookingWindowDays", null);
        saveSettings(missing).andExpect(status().isBadRequest());
        saveSettings(Map.of("bookingWindowDays", 1)).andExpect(status().isOk());
        saveSettings(Map.of("bookingWindowDays", 7)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT booking_window_days FROM store WHERE id = ?", Integer.class, storeId)).isEqualTo(7);
    }

    @Test
    void 설정을_저장하고_읽는다_환불_비율을_비우면_권역_기본값() throws Exception {
        saveSettings(Map.of("slotMinutes", 60, "capacityPerSlot", 3, "maxPartySize", 4))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slotMinutes").value(60))
                .andExpect(jsonPath("$.capacityPerSlot").value(3))
                .andExpect(jsonPath("$.maxPartySize").value(4))
                .andExpect(jsonPath("$.lateCancelRefundRate").doesNotExist())
                .andExpect(jsonPath("$.effectiveLateCancelRefundRate").value(0.5));
        mvc.perform(get("/api/v1/owner/reservation-settings").with(user("owner1")))
                .andExpect(jsonPath("$.slotMinutes").value(60));
    }

    // ---- 신청 검사

    @Test
    void FR_RSV_05_2_동시_2건이면_같은_슬롯_세_번째는_거절() throws Exception {
        jdbc.update("UPDATE store SET capacity_per_slot = 2 WHERE id = ?", storeId);
        String slot = "2026-11-28T09:00:00Z"; // 토 18:00
        request(slot, 2, "01000000001").andExpect(status().isCreated());
        request(slot, 2, "01000000002").andExpect(status().isCreated());
        request(slot, 2, "01000000003")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("slot_unavailable"));
    }

    @Test
    void 같은_손님이_같은_가게_같은_시각에_두_번_신청하면_두_번째는_거절() throws Exception {
        jdbc.update("UPDATE store SET capacity_per_slot = 3 WHERE id = ?", storeId);
        String slot = "2026-11-28T09:00:00Z";
        request(slot, 2, "01000000001").andExpect(status().isCreated());
        request(slot, 2, "01000000001")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"));
        request(slot, 2, "01000000002").andExpect(status().isCreated()); // 다른 손님은 자리 있으면 된다
        request("2026-11-28T09:30:00Z", 2, "01000000001").andExpect(status().isCreated()); // 다른 시각은 된다
    }

    @Test
    void FR_RSV_05_3_한_팀_최대_인원을_넘으면_거절() throws Exception {
        jdbc.update("UPDATE store SET max_party_size = 4 WHERE id = ?", storeId);
        request("2026-11-28T09:00:00Z", 5, "01000000001")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("invalid"));
        request("2026-11-28T09:00:00Z", 4, "01000000001").andExpect(status().isCreated());
    }

    @Test
    void FR_RSV_05_4_5_기본_7일은_오늘_포함_7일_6일_뒤는_되고_7일_뒤는_거절_D30() throws Exception {
        assertThat(jdbc.queryForObject("SELECT booking_window_days FROM store WHERE id = ?", Integer.class, storeId)).isEqualTo(7);
        // 오늘 11-27(금) 포함 7일 = 12-03(목)까지. 12-04(금)는 거절
        request("2026-12-03T03:00:00Z", 2, "01000000001").andExpect(status().isCreated()); // 12-03 12:00
        request("2026-12-04T03:00:00Z", 2, "01000000002")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("slot_unavailable"));
        // 슬롯 조회도 같은 경계: 마지막 날은 접수, 다음 날은 접수 안 함(12-04 계약 1-3)
        mvc.perform(get("/api/v1/stores/" + storeId + "/available-slots").param("date", "2026-12-03"))
                .andExpect(jsonPath("$.acceptingReservations").value(true));
        mvc.perform(get("/api/v1/stores/" + storeId + "/available-slots").param("date", "2026-12-04"))
                .andExpect(jsonPath("$.acceptingReservations").value(false))
                .andExpect(jsonPath("$.slots[0].available").value(false));
    }

    @Test
    void 예약_가능_기간_1일이면_오늘만_받고_내일은_거절_D30() throws Exception {
        jdbc.update("UPDATE store SET booking_window_days = 1 WHERE id = ?", storeId);
        request("2026-11-27T04:00:00Z", 2, "01000000001").andExpect(status().isCreated()); // 오늘 13:00
        request("2026-11-28T04:00:00Z", 2, "01000000002")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("slot_unavailable"));
        mvc.perform(get("/api/v1/stores/" + storeId + "/available-slots").param("date", "2026-11-28"))
                .andExpect(jsonPath("$.acceptingReservations").value(false));
    }

    @Test
    void 예약_가능_기간의_오늘은_운영_시간대_KST_자정에_바뀐다_D30() throws Exception {
        jdbc.update("UPDATE store SET booking_window_days = 2 WHERE id = ?", storeId);
        clock.setTo(Instant.parse("2026-11-27T14:59:59Z")); // 11-27(금) 23:59:59 KST → 마지막 날 11-28
        request("2026-11-29T03:00:00Z", 2, "01000000001")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("slot_unavailable"));
        request("2026-11-28T03:00:00Z", 2, "01000000002").andExpect(status().isCreated());
        clock.setTo(Instant.parse("2026-11-27T15:00:00Z")); // 11-28(토) 00:00 KST → 마지막 날 11-29
        request("2026-11-29T03:00:00Z", 2, "01000000003").andExpect(status().isCreated());
    }

    @Test
    void 기간이_줄어도_기존_확정_예약은_그대로이고_변경은_다른_날짜로_옮길_때만_새_기간으로_본다_D30() {
        long customer = insertMember();
        // 예전 30일 설정 때 받은 12-15 예약(지금 기간 7일 밖)
        long far = reservation(customer, "2026-12-15T03:00:00");
        // 같은 날 다른 시각 · 인원 변경은 기간 때문에 막지 않는다
        reservationStates.change(customer, far, Instant.parse("2026-12-15T05:00:00Z"), 3);
        assertThat(jdbc.queryForMap("SELECT status, start_at, party_size FROM reservation WHERE id = ?", far))
                .containsEntry("status", "confirmed").containsEntry("party_size", 3);
        // 다른 날짜로 옮기면 새 기간: 12-16은 거절, 기간 안 12-03은 허용
        assertThatThrownBy(() -> reservationStates.change(customer, far, Instant.parse("2026-12-16T03:00:00Z"), null))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).errorCode()).isEqualTo(ErrorCode.SLOT_UNAVAILABLE));
        reservationStates.change(customer, far, Instant.parse("2026-12-03T03:00:00Z"), null);
        assertThat(jdbc.queryForObject("SELECT DATE(start_at) FROM reservation WHERE id = ?", String.class, far))
                .isEqualTo("2026-12-03");
    }

    private long insertMember() {
        jdbc.update("INSERT INTO customer (type) VALUES ('member')");
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long reservation(long customer, String startAtUtc) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status, requested_at, confirmed_at)
                VALUES (?, ?, ?, ?, 2, 'confirmed', '2026-11-20 01:00:00', '2026-11-20 01:00:00')
                """, "BW" + System.nanoTime() % 1_000_000_000L, storeId, customer, startAtUtc);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @Test
    void 영업시간_밖_휴무일_슬롯_단위가_안_맞으면_거절() throws Exception {
        request("2026-11-28T00:30:00Z", 2, "01000000001").andExpect(status().isConflict()); // 09:30 영업 전
        request("2026-11-28T12:40:00Z", 2, "01000000002").andExpect(status().isConflict()); // 21:40 마지막 슬롯 뒤
        request("2026-11-28T09:15:00Z", 2, "01000000003").andExpect(status().isConflict()); // 18:15 슬롯 단위 아님
        request("2026-11-30T03:00:00Z", 2, "01000000004").andExpect(status().isConflict()); // 월 휴무
        request("2026-11-28T12:30:00Z", 2, "01000000005").andExpect(status().isCreated());  // 21:30 마지막 슬롯
    }

    @Test
    void 자정을_넘겨_영업하면_새벽_슬롯도_전날_영업일() {
        StoreSnapshot pub = new StoreSnapshot(1, 1, "approved", "open", true,
                LocalTime.of(18, 0), LocalTime.of(2, 0), "sat", 60, 1, 30, 0, null, null, null);
        // 금 영업일(11-27): 18:00 ~ 01:00 시작 슬롯 8개
        List<Instant> fri = SlotRules.slotsOf(pub, java.time.LocalDate.of(2026, 11, 27));
        assertThat(fri).hasSize(8);
        assertThat(fri.get(7)).isEqualTo(Instant.parse("2026-11-27T16:00:00Z")); // 11-28 01:00 서울
        // 토요일 새벽 01:00은 금요일 영업일 슬롯이라 토 휴무여도 가능
        assertThat(SlotRules.isSlotStart(pub, Instant.parse("2026-11-27T16:00:00Z"))).isTrue();
        // 토요일 18:00은 휴무
        assertThat(SlotRules.isSlotStart(pub, Instant.parse("2026-11-28T09:00:00Z"))).isFalse();
    }

    // ---- 예약 가능 시간 조회

    @Test
    void 탈퇴_신청_중인_가게는_새_예약을_받지_않고_기존_예약은_그대로() throws Exception {
        request("2026-11-28T01:00:00Z", 2, "01000000001").andExpect(status().isCreated());
        jdbc.update("UPDATE store SET join_status = 'withdraw_requested' WHERE id = ?", storeId);

        request("2026-11-28T02:00:00Z", 2, "01000000002")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("slot_unavailable"));
        mvc.perform(get("/api/v1/stores/" + storeId + "/available-slots").param("date", "2026-11-28"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.acceptingReservations").value(false));
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM reservation WHERE store_id = ? AND status = 'confirmed'", Integer.class, storeId)).isEqualTo(1);
    }

    @Test
    void 예약_가능_시간은_로그인_없이_보고_찬_슬롯은_불가() throws Exception {
        request("2026-11-28T01:00:00Z", 2, "01000000001").andExpect(status().isCreated()); // 토 10:00

        mvc.perform(get("/api/v1/stores/" + storeId + "/available-slots").param("date", "2026-11-28"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.acceptingReservations").value(true))
                .andExpect(jsonPath("$.slots.length()").value(24)) // 10:00 ~ 21:30
                .andExpect(jsonPath("$.slots[0].startAt").value("2026-11-28T01:00:00Z"))
                .andExpect(jsonPath("$.slots[0].available").value(false))
                .andExpect(jsonPath("$.slots[1].available").value(true));
        mvc.perform(get("/api/v1/stores/" + storeId + "/available-slots").param("date", "2026-11-30"))
                .andExpect(jsonPath("$.slots.length()").value(0)); // 월 휴무
    }

    private ResultActions saveSettings(Map<String, Object> overrides) throws Exception {
        Map<String, Object> b = new HashMap<>();
        b.put("slotMinutes", 30);
        b.put("capacityPerSlot", 1);
        b.put("maxPartySize", null);
        b.put("bookingWindowDays", 7);
        b.put("cancelDeadlineHours", 24);
        b.put("lateCancelRefundRate", null);
        b.put("depositPerPerson", 0);
        b.putAll(overrides);
        return mvc.perform(put("/api/v1/owner/reservation-settings").with(TestCsrf.csrf(mvc)).with(user("owner1"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(b)));
    }

    private ResultActions request(String startAt, int party, String phone) throws Exception {
        Map<String, Object> b = Map.of("storeId", String.valueOf(storeId), "startAt", startAt, "partySize", party,
                "shareConsent", true, "guest", Map.of("name", "손님", "phone", phone));
        return mvc.perform(post("/api/v1/reservations").with(TestCsrf.csrf(mvc))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(b)));
    }
}

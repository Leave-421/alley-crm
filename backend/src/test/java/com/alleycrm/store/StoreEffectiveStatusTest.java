package com.alleycrm.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.time.AppClock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/** C26 #490 실제 영업 상태 함수 3종 · 비영업 구간 이력 · 백필(12-04 최종 계약 4장). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class StoreEffectiveStatusTest {

    static final String PASSWORD = "password1";
    /** 2026-12-09 23:59:59 KST */
    static final Instant BEFORE_MIDNIGHT = Instant.parse("2026-12-09T14:59:59Z");
    /** 2026-12-10 00:00:00 KST */
    static final Instant MIDNIGHT = Instant.parse("2026-12-09T15:00:00Z");
    static final LocalDate D10 = LocalDate.of(2026, 12, 10);
    static final LocalDate D14 = LocalDate.of(2026, 12, 14);

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StoreService stores;
    @Autowired
    AccountService accountService;
    @Autowired
    AppClock clock;
    @Autowired
    TransactionTemplate tx;

    long regionId;

    @BeforeEach
    void seed() {
        clock.setTo(BEFORE_MIDNIGHT);
        jdbc.update("INSERT INTO region (name) VALUES ('영업 상태 테스트 권역')");
        regionId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @AfterEach
    void clean() {
        clock.reset();
        jdbc.update("DELETE FROM account WHERE store_id IN (SELECT id FROM store WHERE region_id = ?)", regionId);
        jdbc.update("DELETE FROM store WHERE region_id = ?", regionId); // 구간은 ON DELETE CASCADE
        jdbc.update("DELETE FROM region WHERE id = ?", regionId);
    }

    @Test
    void 단건과_일괄이_같고_KST_자정에_미래_휴업이_시작된다() {
        long open = store("approved", "open", null, null);
        long scheduled = store("approved", "open", D10, D14);
        long paused = store("approved", "paused", null, null);
        long closed = store("withdraw_requested", "closed", null, null);
        long withdrawn = store("withdrawn", "open", null, null); // 가입 상태는 판정에 섞지 않는다

        Map<Long, String> before = stores.effectiveStatuses(List.of(open, scheduled, paused, closed, withdrawn));
        assertThat(before).containsExactlyInAnyOrderEntriesOf(Map.of(
                open, "open", scheduled, "open", paused, "paused", closed, "closed", withdrawn, "open"));
        for (Map.Entry<Long, String> e : before.entrySet()) {
            assertThat(stores.effectiveStatus(e.getKey())).isEqualTo(e.getValue());
        }

        clock.setTo(MIDNIGHT); // 스케줄러 없이 서버 Clock만으로
        assertThat(stores.effectiveStatus(scheduled)).isEqualTo("paused");
        assertThat(stores.effectiveStatus(open)).isEqualTo("open");
    }

    @Test
    void 날짜별_휴업_판단은_양_끝_포함이고_재개_지연이면_계속_막는다() {
        long scheduled = store("approved", "open", D10, D14);
        long indefinite = store("approved", "open", D10, null);
        long closed = store("approved", "closed", null, null);
        long open = store("approved", "open", null, null);
        List<Long> all = List.of(scheduled, indefinite, closed, open);

        assertThat(stores.closedOn(all, D10.minusDays(1))).containsExactlyInAnyOrderEntriesOf(Map.of(
                scheduled, false, indefinite, false, closed, true, open, false));
        assertThat(stores.closedOn(all, D14)).containsEntry(scheduled, true).containsEntry(indefinite, true);
        assertThat(stores.closedOn(all, D14.plusDays(1))).containsEntry(scheduled, false).containsEntry(indefinite, true);

        clock.setTo(Instant.parse("2026-12-14T15:00:00Z")); // 12-15 00:00 KST: 종료 예정일이 지났고 재개하지 않음
        assertThat(stores.closedOn(all, D14.plusDays(1))).containsEntry(scheduled, true);
        assertThat(stores.effectiveStatus(scheduled)).isEqualTo("paused");
    }

    @Test
    void 빈_목록은_SQL_없이_빈_Map_같은_ID는_한_번_없는_ID는_빠지고_단건은_404() {
        long open = store("approved", "open", null, null);
        long missing = 999_999_999L;

        assertThat(selects(() -> assertThat(stores.effectiveStatuses(List.of())).isEmpty())).isZero();
        assertThat(selects(() -> assertThat(stores.closedOn(List.of(), D10)).isEmpty())).isZero();
        assertThat(stores.effectiveStatuses(List.of(open, open, missing))).containsOnlyKeys(open);
        assertThat(stores.closedOn(Arrays.asList(open, missing), D10)).containsOnlyKeys(open);
        assertThatThrownBy(() -> stores.effectiveStatus(missing)).isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).errorCode().code()).isEqualTo("not_found");
    }

    @Test
    void 여러_가게도_SQL_한_번() {
        List<Long> ids = List.of(store("approved", "open", null, null), store("approved", "paused", null, null),
                store("approved", "open", D10, D14), store("approved", "closed", null, null));

        assertThat(selects(() -> stores.effectiveStatuses(ids))).isEqualTo(1);
        assertThat(selects(() -> stores.closedOn(ids, D10))).isEqualTo(1);
    }

    @Test
    void 상태_API로_바꾸면_구간을_닫고_공백_없이_새로_열며_일정과_버전이_따라간다() throws Exception {
        // 이 기능 전에 상태 API로 휴업한 가게(백필된 열린 구간 · 오늘 시작 무기한 일정). 새 휴업은 상태 API로 걸 수 없다(C26 409)
        long id = store("approved", "paused", LocalDate.of(2026, 12, 9), null);
        jdbc.update("INSERT INTO store_closure_period (store_id, type, start_at) VALUES (?, 'paused', ?)", id,
                LocalDateTime.ofInstant(BEFORE_MIDNIGHT.minusSeconds(3600), ZoneOffset.UTC));
        String owner = "effowner" + System.nanoTime();
        accountService.createOwner(id, owner, PASSWORD);
        MockHttpSession session = login(owner);
        assertThat(stores.effectiveStatus(id)).isEqualTo("paused");

        clock.setTo(BEFORE_MIDNIGHT.plusSeconds(3600));
        changeStatus(session, "closed", true);
        clock.setTo(BEFORE_MIDNIGHT.plusSeconds(7200));
        changeStatus(session, "open", true);

        List<Map<String, Object>> periods = jdbc.queryForList(
                "SELECT type, start_at, end_at FROM store_closure_period WHERE store_id = ? ORDER BY start_at, id", id);
        assertThat(periods).extracting(p -> p.get("type")).containsExactly("paused", "closed");
        assertThat(periods.get(0).get("end_at")).isEqualTo(periods.get(1).get("start_at")); // 공백 없이 이어짐
        LocalDateTime reopened = LocalDateTime.ofInstant(BEFORE_MIDNIGHT.plusSeconds(7200), ZoneOffset.UTC); // AppClock은 정한 시각부터 흐른다
        assertThat((LocalDateTime) periods.get(1).get("end_at")).isBetween(reopened, reopened.plusSeconds(60));
        assertThat(schedule(id)).containsEntry("closure_start_date", null).containsEntry("closure_version", 2);
        assertThat(stores.effectiveStatus(id)).isEqualTo("open");

        // 예약 받기만 바꾸면 구간 · 일정 · 버전이 그대로다
        changeStatus(session, "open", false);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM store_closure_period WHERE store_id = ?", Integer.class, id)).isEqualTo(2);
        assertThat(schedule(id)).containsEntry("closure_version", 2);
    }

    @Test
    void 백필은_참여_가게의_휴업_운영_중단만_한_번_최종_탈퇴는_만들지_않는다() throws Exception {
        LocalDateTime changed = LocalDateTime.of(2026, 12, 1, 16, 30); // 12-02 01:30 KST
        long paused = store("approved", "paused", null, null);
        long closed = store("withdraw_requested", "closed", null, null);
        long withdrawn = store("withdrawn", "paused", null, null);
        long open = store("approved", "open", null, null);
        long noTime = store("approved", "paused", null, null);
        jdbc.update("UPDATE store SET business_status_changed_at = ? WHERE id IN (?, ?, ?, ?)", changed, paused, closed, withdrawn, open);

        for (int i = 0; i < 2; i++) { // 다시 돌려도 중복 없음
            for (String sql : backfillStatements()) {
                jdbc.update(sql);
            }
        }

        assertThat(jdbc.queryForList("SELECT store_id, type, start_at FROM store_closure_period WHERE store_id IN (?, ?) ORDER BY store_id",
                paused, closed)).containsExactly(
                Map.of("store_id", paused, "type", "paused", "start_at", changed),
                Map.of("store_id", closed, "type", "closed", "start_at", changed));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM store_closure_period WHERE store_id IN (?, ?) AND end_at IS NULL",
                Integer.class, paused, closed)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM store_closure_period WHERE store_id IN (?, ?)", Integer.class, withdrawn, open)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM store_closure_period WHERE store_id = ?", Integer.class, noTime)).isEqualTo(1);
        // 휴업 가게는 무기한 일정(시작일 = 구간 시작의 KST 날짜), 운영 중단 가게는 일정 없음
        assertThat(schedule(paused)).containsEntry("closure_start_date", java.sql.Date.valueOf(LocalDate.of(2026, 12, 2)))
                .containsEntry("closure_expected_end_date", null);
        assertThat(schedule(closed)).containsEntry("closure_start_date", null);
        // 백필 뒤 판정은 기존 칼럼 값과 같다
        assertThat(stores.effectiveStatuses(List.of(paused, closed, open)))
                .containsExactlyInAnyOrderEntriesOf(Map.of(paused, "paused", closed, "closed", open, "open"));
    }

    /** 이 테스트의 마이그레이션 파일에서 백필 문장(INSERT · UPDATE)만 꺼낸다 */
    private static List<String> backfillStatements() throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V202612051400__store_closure_schedule_period.sql"));
        return Arrays.stream(sql.split(";"))
                .map(s -> s.lines().filter(l -> !l.strip().startsWith("--")).reduce("", (a, b) -> a + "\n" + b).strip())
                .filter(s -> s.startsWith("INSERT") || s.startsWith("UPDATE"))
                .toList();
    }

    /** 같은 연결(트랜잭션)에서 MySQL 세션 SELECT 수 차이 */
    private int selects(Runnable body) {
        return tx.execute(s -> {
            int before = comSelect();
            body.run();
            return comSelect() - before;
        });
    }

    private int comSelect() {
        return jdbc.query("SHOW SESSION STATUS LIKE 'Com_select'", rs -> {
            rs.next();
            return rs.getInt("Value");
        });
    }

    private Map<String, Object> schedule(long storeId) {
        return jdbc.queryForMap("SELECT closure_start_date, closure_expected_end_date, closure_notice, closure_version FROM store WHERE id = ?",
                storeId);
    }

    private long store(String joinStatus, String businessStatus, LocalDate start, LocalDate end) {
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, business_status, open_time, close_time,
                                   closure_start_date, closure_expected_end_date)
                VALUES (?, '상태 가게', 'cafe', 'center', ?, ?, '10:00', '22:00', ?, ?)
                """, regionId, joinStatus, businessStatus, start, end);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void changeStatus(MockHttpSession session, String businessStatus, boolean reservationEnabled) throws Exception {
        mvc.perform(put("/api/v1/owner/store/status").session(session).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"businessStatus\":\"" + businessStatus + "\",\"reservationEnabled\":" + reservationEnabled + "}"))
                .andExpect(status().isOk());
    }

    private MockHttpSession login(String loginId) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }
}

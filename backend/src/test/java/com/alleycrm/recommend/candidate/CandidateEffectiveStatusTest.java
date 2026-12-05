package com.alleycrm.recommend.candidate;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.common.time.AppClock;
import com.alleycrm.store.StoreClosureService;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 추천 후보의 실제 영업 상태 · 날짜 필터(E30 #496, C26 {@code effectiveStatuses} · {@code closedOn}).
 * 일반 후보는 지금 실제 상태가 open이고 예약 받기가 켜진 가게, 예약 기준 후보는 거기에 기준 예약 날짜(KST)가 막히지 않은 가게.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class CandidateEffectiveStatusTest {

    /** 지금 = 2026-12-04(금) 19:00 KST */
    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    private static final LocalDate D10 = LocalDate.of(2026, 12, 10);
    private static final LocalDate D14 = LocalDate.of(2026, 12, 14);

    @Autowired
    CandidateService service;
    @Autowired
    StoreClosureService closures;
    @Autowired
    AppClock clock;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EntityManager em;

    long region;
    long base;
    long open;

    @BeforeEach
    void seed() {
        clock.setTo(NOW);
        region = insert("INSERT INTO region (name) VALUES ('실제 상태 후보 권역')");
        base = store("기준", "open", null, null);
        open = store("영업 중", "open", null, null);
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void 지금_실제_상태가_open이_아니면_일반_후보에서_빠진다() {
        long startedToday = store("오늘 휴업 시작", "open", LocalDate.of(2026, 12, 4), D14); // 저장값은 open, 일정이 시작됨
        long overdue = store("재개 지연", "paused", LocalDate.of(2026, 11, 20), LocalDate.of(2026, 12, 1));
        long indefinite = store("무기한 휴업", "paused", LocalDate.of(2026, 11, 20), null);
        long legacyPaused = store("일정 없는 휴업", "paused", null, null);
        long closed = store("운영 중단", "closed", null, null);

        assertThat(service.findCandidates(base, NOW, CandidateRequester.UNIDENTIFIED))
                .containsExactly(open)
                .doesNotContain(startedToday, overdue, indefinite, legacyPaused, closed);
    }

    @Test
    void 영업_중이어도_예약_받기가_꺼지면_빠진다() {
        long notTaking = store("예약 받기 꺼짐", "open", null, null);
        jdbc.update("UPDATE store SET reservation_enabled = FALSE WHERE id = ?", notTaking);

        assertThat(service.findCandidates(base, NOW, CandidateRequester.UNIDENTIFIED)).containsExactly(open);
        assertThat(service.findCandidatesForReservationDate(base, NOW, CandidateRequester.UNIDENTIFIED))
                .containsExactly(open);
    }

    @Test
    void 미래_휴업_예정_가게는_일반_후보이고_예약_기준이면_그_날짜가_기간_안일_때만_빠진다() {
        long scheduled = store("12-10~12-14 휴업 예정", "open", D10, D14);

        assertThat(service.findCandidates(base, NOW, CandidateRequester.UNIDENTIFIED)).containsExactly(open, scheduled);
        // 기준 예약 시각의 KST 날짜로 본다. 양 끝 포함
        assertThat(service.findCandidatesForReservationDate(base, kst(D10.minusDays(1), 23), CandidateRequester.UNIDENTIFIED))
                .containsExactly(open, scheduled);
        assertThat(service.findCandidatesForReservationDate(base, kst(D10, 0), CandidateRequester.UNIDENTIFIED))
                .containsExactly(open);
        assertThat(service.findCandidatesForReservationDate(base, kst(D14, 23), CandidateRequester.UNIDENTIFIED))
                .containsExactly(open);
        assertThat(service.findCandidatesForReservationDate(base, kst(D14.plusDays(1), 0), CandidateRequester.UNIDENTIFIED))
                .containsExactly(open, scheduled);
    }

    @Test
    void 기준_날짜는_UTC가_아니라_KST_날짜다() {
        long scheduled = store("12-10~12-14 휴업 예정", "open", D10, D14);
        // 12-09 15:30 UTC = 12-10 00:30 KST → 휴업 기간 안
        assertThat(service.findCandidatesForReservationDate(base, Instant.parse("2026-12-09T15:30:00Z"),
                CandidateRequester.UNIDENTIFIED)).containsExactly(open);
        // 12-09 14:30 UTC = 12-09 23:30 KST → 기간 전
        assertThat(service.findCandidatesForReservationDate(base, Instant.parse("2026-12-09T14:30:00Z"),
                CandidateRequester.UNIDENTIFIED)).containsExactly(open, scheduled);
    }

    @Test
    void 지금_휴업_중이면_예약_기준_날짜가_휴업_뒤여도_빠진다() {
        // 지금 상태가 먼저다: 예약 기준 후보도 일반 후보의 부분집합
        long paused = store("12-04~12-06 휴업 중", "paused", LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 6));

        assertThat(service.findCandidatesForReservationDate(base, kst(D10, 12), CandidateRequester.UNIDENTIFIED))
                .containsExactly(open)
                .doesNotContain(paused);
    }

    @Test
    void 직접_재개하면_바로_다시_후보가_된다() {
        long paused = store("휴업 중", "paused", LocalDate.of(2026, 12, 1), null);
        assertThat(service.findCandidates(base, NOW, CandidateRequester.UNIDENTIFIED)).doesNotContain(paused);

        closures.resume(owner(paused)); // C26 직접 재개(휴업 API): 일정이 비워진다. 상태 API로 실제 휴업 → 영업은 409
        em.flush(); // 테스트 트랜잭션 안이라 커밋 대신 반영

        assertThat(service.findCandidates(base, NOW, CandidateRequester.UNIDENTIFIED)).containsExactly(open, paused);
        assertThat(service.findCandidatesForReservationDate(base, kst(D10, 12), CandidateRequester.UNIDENTIFIED))
                .containsExactly(open, paused);
    }

    @Test
    void 지금_기준과_예약_기준_모두_서버_시계의_오늘로_실제_상태를_본다() {
        long scheduled = store("12-10~12-14 휴업 예정", "open", D10, D14);

        clock.setTo(Instant.parse("2026-12-09T15:00:00Z")); // 12-10 00:00 KST: 스케줄러 없이 휴업이 시작된다

        assertThat(service.findCandidates(base, Instant.parse("2026-12-09T15:00:00Z"), CandidateRequester.UNIDENTIFIED))
                .containsExactly(open);
        // 예약 기준 날짜가 휴업 뒤라도 지금 휴업이면 뺀다
        assertThat(service.findCandidatesForReservationDate(base, kst(D14.plusDays(1), 12), CandidateRequester.UNIDENTIFIED))
                .containsExactly(open)
                .doesNotContain(scheduled);
    }

    private static Instant kst(LocalDate date, int hour) {
        return date.atTime(hour, 0).atZone(java.time.ZoneId.of("Asia/Seoul")).toInstant();
    }

    private AccountPrincipal owner(long storeId) {
        return new AccountPrincipal(0L, "owner", AccountRole.OWNER, storeId, region);
    }

    private long store(String name, String businessStatus, LocalDate start, LocalDate end) {
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, business_status,
                                   closure_start_date, closure_expected_end_date)
                VALUES (?, ?, 'cafe', 'center', 'approved', ?, ?, ?)
                """, region, name, businessStatus, start, end);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long insert(String sql) {
        jdbc.update(sql);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

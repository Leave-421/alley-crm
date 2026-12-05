package com.alleycrm.store;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.reservation.ClosureCancelResult;
import com.alleycrm.reservation.ClosureRange;
import com.alleycrm.reservation.ClosureTarget;
import com.alleycrm.reservation.ReservationStateService;
import java.sql.Date;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사장님 휴업 일정 · 공지(C26 #490, 12-04 최종 계약 1-5 ~ 1-7 · 4장). 가게는 세션 계정에서만 정한다(승인된 자기 가게).
 * 취소 대상 조회는 D30 공통 로직({@link ReservationStateService#closureTargets})을 그대로 쓴다.
 */
@Service
public class StoreClosureService {

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final String CONFIRMED = "confirmed";

    private final StoreService stores;
    private final ReservationStateService reservations;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    StoreClosureService(StoreService stores, ReservationStateService reservations, JdbcTemplate jdbc, Clock clock) {
        this.stores = stores;
        this.reservations = reservations;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * GET: 지금 일정 · 실제 상태 · 대상 버전 · 휴업 기간과 겹치는데 남은 확정 예약({@code conflicts}). 잠그지 않는다.
     * 대상 버전은 "저장된 날짜 그대로 다시 저장"할 때의 버전이라, 날짜를 그대로 두고 공지만 바꾸는 PUT에 그대로 쓸 수 있다(계약 3장).
     */
    @Transactional(readOnly = true)
    public ClosureStatusResponse get(AccountPrincipal me) {
        long storeId = stores.requireApprovedOwnStore(me);
        return status(stores.closureRows(List.of(storeId)).get(storeId), today());
    }

    /** POST /preview: 이 날짜로 저장하면 취소될 확정 예약 · 예상 환불액 · 대상 버전. 저장 · 취소 없음 */
    @Transactional(readOnly = true)
    public ClosurePreviewResponse preview(AccountPrincipal me, ClosurePreviewRequest body) {
        long storeId = stores.requireApprovedOwnStore(me);
        StoreClosureRow row = stores.closureRows(List.of(storeId)).get(storeId);
        LocalDate today = today();
        ClosureDates dates = checkDates(row, today, body.startDate(), body.expectedEndDate());
        List<ClosureTarget> targets = reservations.closureTargets(storeId, newRanges(row, dates));
        return new ClosurePreviewResponse(targets.stream().map(TargetResponse::of).toList(), targets.size(),
                targets.stream().mapToLong(ClosureTarget::refundAmount).sum(),
                ClosureRules.targetsVersion(dates.start(), dates.end(), row, today, targets));
    }

    /**
     * PUT: 휴업 일정 저장(새로 · 연장 · 단축 · 시작 전 변경 · 공지 수정)과 새로 포함되는 예약의 휴업 취소 · 전액 환불을 한 트랜잭션에서 한다.
     * <ol>
     *   <li>가게 행 FOR UPDATE 후 최신 값을 다시 읽는다(같은 가게의 예약 신청 · 변경 · 취소 · 다른 휴업 쓰기와 한 줄로 선다, 9장)</li>
     *   <li>날짜 · 공지 검사(400 · 409). 저장값(일정 · 정규화된 공지)과 같으면 버전을 보지 않고 200 · 처리 0건(같은 요청 재전송)</li>
     *   <li>새로 포함되는 범위의 대상을 잠그는 읽기로 다시 모아 대상 버전을 계산하고, 요청의 {@code expectedTargetsVersion}과 다르면 409 · 무변경</li>
     *   <li>D30 {@link ReservationStateService#cancelForClosure}: 가게 → 예약 → 쿠폰 → 행사 → 지갑 순서로 가게 측 취소(closure) ·
     *       전액 환불 · 기금 보정 · 쿠폰 되돌림(#541). 이미 취소 · 방문 · 시작한 예약은 건너뛴다</li>
     *   <li>일정 · 공지 저장, 변경 횟수 +1, 비영업 구간(휴업 시작부터 열린 구간) 기록</li>
     * </ol>
     * 하나라도 실패하면 취소 · 환불 · 쿠폰 · 일정이 함께 롤백된다. 손님 알림은 커밋 뒤 한 번(D30 리스너).
     */
    @Transactional
    public ClosureWriteResponse put(AccountPrincipal me, ClosurePutRequest body) {
        long storeId = stores.lockApprovedOwnStore(me);
        StoreClosureRow row = stores.lockedClosureRow(storeId);
        Instant now = Instant.now(clock);
        LocalDate today = StoreService.today(now);
        ClosureDates dates = checkDates(row, today, body.startDate(), body.expectedEndDate());
        String notice = ClosureRules.normalizeNotice(body.notice());
        if (notice != null && notice.length() > ClosureRules.NOTICE_MAX) {
            throw new ApiException(ErrorCode.INVALID, "공지는 " + ClosureRules.NOTICE_MAX + "자까지 쓸 수 있습니다.");
        }
        if (dates.start().equals(row.startDate()) && Objects.equals(dates.end(), row.expectedEndDate())
                && Objects.equals(notice, row.notice())) {
            return written(row, today, new ClosureCancelResult(List.of(), 0)); // 같은 요청 재전송: 추가 처리 없음
        }
        List<ClosureRange> ranges = newRanges(row, dates);
        List<ClosureTarget> targets = reservations.lockClosureTargets(storeId, ranges);
        if (!ClosureRules.targetsVersion(dates.start(), dates.end(), row, today, targets).equals(body.expectedTargetsVersion())) {
            throw new ApiException(ErrorCode.CONFLICT, "그사이 예약이나 휴업 일정이 바뀌었습니다. 다시 확인해 주세요.");
        }
        ClosureCancelResult canceled = reservations.cancelForClosure(storeId, ranges);
        saveSchedule(row, dates, notice, now);
        return written(stores.lockedClosureRow(storeId), today, canceled);
    }

    /**
     * DELETE: 시작 전(scheduled) 휴업 일정을 지운다. 시작 뒤(active · overdue)는 409(영업 재개를 쓴다). 일정이 없으면 추가 처리 없이 200.
     * 이미 휴업으로 취소된 예약은 되살리지 않는다.
     */
    @Transactional
    public ClosureSummaryResponse delete(AccountPrincipal me) {
        long storeId = stores.lockApprovedOwnStore(me);
        StoreClosureRow row = stores.lockedClosureRow(storeId);
        Instant now = Instant.now(clock);
        LocalDate today = StoreService.today(now);
        if (row.startDate() == null || StoreClosureState.CLOSED.equals(row.businessStatus())) {
            return summary(row, today);
        }
        if (!today.isBefore(row.startDate())) {
            throw new ApiException(ErrorCode.CONFLICT, "휴업이 이미 시작돼 취소할 수 없습니다. 영업 재개를 써 주세요.");
        }
        jdbc.update("DELETE FROM store_closure_period WHERE store_id = ? AND start_at > ?", storeId, utc(now));
        clearSchedule(storeId);
        return summary(stores.lockedClosureRow(storeId), today);
    }

    /**
     * POST /resume: 직접 영업 재개(휴업 중 · 재개 지연 · 일정 없이 휴업인 기존 행). 일정 · 공지를 비우고, 진행 중 비영업 구간을 지금 닫고,
     * 저장값이 휴업이면 영업으로 되돌린다(예약 받기는 그대로). 이미 영업 중이면 추가 처리 없이 200(예정 휴업은 그대로 — 지우려면 DELETE).
     * 운영 중단이면 409(계약 13장 C 선택: 운영 중단 해제는 기존 상태 API). 휴업으로 취소된 예약은 되살리지 않는다.
     */
    @Transactional
    public ClosureSummaryResponse resume(AccountPrincipal me) {
        long storeId = stores.lockApprovedOwnStore(me);
        StoreClosureRow row = stores.lockedClosureRow(storeId);
        Instant now = Instant.now(clock);
        LocalDate today = StoreService.today(now);
        String actual = row.status(today);
        if (StoreClosureState.CLOSED.equals(actual)) {
            throw new ApiException(ErrorCode.CONFLICT, "운영 중단 중입니다. 영업 상태에서 바꿔 주세요.");
        }
        if (StoreClosureState.OPEN.equals(actual)) {
            return summary(row, today);
        }
        jdbc.update("DELETE FROM store_closure_period WHERE store_id = ? AND start_at > ?", storeId, utc(now));
        jdbc.update("UPDATE store_closure_period SET end_at = ? WHERE store_id = ? AND end_at IS NULL", utc(now), storeId);
        clearSchedule(storeId);
        stores.reopenStored(storeId, now);
        return summary(stores.lockedClosureRow(storeId), today);
    }

    /**
     * 일정 · 공지를 저장하고 변경 횟수를 올린다. 비영업 구간: 새 일정이면 휴업 시작부터 열린 구간을 넣는다(시작은 시작일 KST 00:00과 지금 중 늦은 쪽 —
     * 오늘 시작이면 저장한 시각부터 실제로 닫은 것으로 남긴다). 시작 전 시작일을 바꾸면 그 구간의 시작을 옮긴다. 일정 없이 휴업인 기존 행은
     * 이미 열린 구간이 있어 새로 넣지 않는다.
     */
    private void saveSchedule(StoreClosureRow row, ClosureDates dates, String notice, Instant now) {
        jdbc.update("""
                UPDATE store SET closure_start_date = ?, closure_expected_end_date = ?, closure_notice = ?,
                                 closure_version = closure_version + 1
                WHERE id = ?
                """, Date.valueOf(dates.start()), dates.end() == null ? null : Date.valueOf(dates.end()), notice, row.id());
        Instant periodStart = dates.start().atStartOfDay(ServiceTime.ZONE).toInstant();
        if (periodStart.isBefore(now)) {
            periodStart = now;
        }
        if (row.startDate() == null) {
            if (!StoreClosureState.PAUSED.equals(row.businessStatus())) {
                jdbc.update("INSERT INTO store_closure_period (store_id, type, start_at) VALUES (?, 'paused', ?)", row.id(), utc(periodStart));
            }
        } else if (!dates.start().equals(row.startDate())) {
            int moved = jdbc.update("""
                    UPDATE store_closure_period SET start_at = ?
                    WHERE store_id = ? AND type = 'paused' AND end_at IS NULL AND start_at > ?
                    """, utc(periodStart), row.id(), utc(now));
            if (moved == 0) {
                jdbc.update("INSERT INTO store_closure_period (store_id, type, start_at) VALUES (?, 'paused', ?)", row.id(), utc(periodStart));
            }
        }
    }

    private void clearSchedule(long storeId) {
        jdbc.update("""
                UPDATE store SET closure_start_date = NULL, closure_expected_end_date = NULL, closure_notice = NULL,
                                 closure_version = closure_version + 1
                WHERE id = ?
                """, storeId);
    }

    private static ClosureWriteResponse written(StoreClosureRow row, LocalDate today, ClosureCancelResult canceled) {
        return new ClosureWriteResponse(row.closure(today), row.status(today), savedVersion(row, today),
                canceled.reservationIds().size(), canceled.totalRefund());
    }

    private static ClosureSummaryResponse summary(StoreClosureRow row, LocalDate today) {
        return new ClosureSummaryResponse(row.closure(today), row.status(today), savedVersion(row, today));
    }

    /** 응답 공통: 일정 · 실제 상태 · 저장된 날짜 기준 대상 버전 · 남은 확정 예약 */
    private ClosureStatusResponse status(StoreClosureRow row, LocalDate today) {
        List<ConflictResponse> conflicts = row.closure(today) == null ? List.of()
                : reservations.closureTargets(row.id(), row.startDate(), row.expectedEndDate()).stream()
                        .map(ConflictResponse::of).toList();
        return new ClosureStatusResponse(row.closure(today), row.status(today), savedVersion(row, today), conflicts);
    }

    /** 저장된 날짜를 그대로 다시 보낼 때의 대상 버전(새로 포함되는 범위가 없어 대상은 비어 있다) */
    private static String savedVersion(StoreClosureRow row, LocalDate today) {
        return ClosureRules.targetsVersion(row.startDate(), row.expectedEndDate(), row, today, List.of());
    }

    /** 새로 휴업에 들어오는 범위. 일정이 없으면 요청 범위 전체 */
    private static List<ClosureRange> newRanges(StoreClosureRow row, ClosureDates dates) {
        return ClosureRules.newlyIncluded(row.startDate(), row.expectedEndDate(), dates.start(), dates.end());
    }

    /**
     * 날짜 검사(계약 1-6). 순서: 운영 중단 409 → 형식 400 → 시작한 휴업의 시작일 변경 409 → 과거 시작일 400(새 일정 · 시작 전 변경만, 오늘은 허용)
     * → 종료 예정일 &lt; 시작일 400 → 시작한 휴업의 종료 예정일을 오늘 전으로 바꾸기 400.
     * <p>
     * 마지막 규칙은 계약 13장 「시작한 휴업의 종료 예정일을 오늘 이전으로 줄이는 요청」의 선택이다: 저장하면 곧바로 재개 지연(overdue)이 되어
     * 뜻이 없으므로 입력 오류(400)로 보고 영업 재개(resume)를 쓰게 한다. 저장된 종료 예정일 그대로(재개 지연 중 공지만 수정)는 허용한다.
     */
    ClosureDates checkDates(StoreClosureRow row, LocalDate today, String startText, String endText) {
        if (StoreClosureState.CLOSED.equals(row.status(today))) {
            throw new ApiException(ErrorCode.CONFLICT, "운영 중단 중에는 휴업을 정할 수 없습니다.");
        }
        LocalDate start = parseDate(startText, false);
        LocalDate end = parseDate(endText, true);
        boolean started = row.startDate() != null && !today.isBefore(row.startDate());
        if (started && !start.equals(row.startDate())) {
            throw new ApiException(ErrorCode.CONFLICT, "휴업이 시작돼 시작일은 바꿀 수 없습니다.");
        }
        if (!started && start.isBefore(today)) {
            throw new ApiException(ErrorCode.INVALID, "휴업 시작일은 오늘이나 그 뒤로 정해 주세요.");
        }
        if (end != null && end.isBefore(start)) {
            throw new ApiException(ErrorCode.INVALID, "종료 예정일은 시작일과 같거나 뒤여야 합니다.");
        }
        if (started && end != null && end.isBefore(today) && !end.equals(row.expectedEndDate())) {
            throw new ApiException(ErrorCode.INVALID, "종료 예정일은 오늘이나 그 뒤로 정해 주세요. 지금 다시 열려면 영업 재개를 써 주세요.");
        }
        return new ClosureDates(start, end);
    }

    private static LocalDate parseDate(String text, boolean nullable) {
        if (text == null) {
            if (nullable) {
                return null;
            }
            throw new ApiException(ErrorCode.INVALID, "휴업 시작일이 필요합니다.");
        }
        if (!DATE.matcher(text).matches()) {
            throw new ApiException(ErrorCode.INVALID, "날짜 형식이 올바르지 않습니다.");
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new ApiException(ErrorCode.INVALID, "날짜 형식이 올바르지 않습니다.");
        }
    }

    private LocalDate today() {
        return StoreService.today(Instant.now(clock));
    }

    record ClosureDates(LocalDate start, LocalDate end) {
    }

    /** GET · DELETE · resume 응답(계약 1-5). DELETE · resume은 {@code conflicts}가 없는 같은 모양을 쓴다 */
    public record ClosureStatusResponse(StoreClosureRow.ClosureResponse closure, String businessStatus, String targetsVersion,
            List<ConflictResponse> conflicts) {
    }

    /** 휴업 기간과 겹치는데 남은 확정 예약. 이름은 사장님 예약 목록과 같은 마스킹 */
    public record ConflictResponse(String reservationId, Instant startAt, int partySize, String maskedName, String status) {
        static ConflictResponse of(ClosureTarget t) {
            return new ConflictResponse(String.valueOf(t.reservationId()), t.startAt(), t.partySize(), t.maskedName(), CONFIRMED);
        }
    }

    /** DELETE · resume 응답(계약 1-5) */
    public record ClosureSummaryResponse(StoreClosureRow.ClosureResponse closure, String businessStatus, String targetsVersion) {
    }

    /** PUT 요청. {@code expectedTargetsVersion}은 직전 preview(날짜를 그대로 두고 공지만 바꿀 때는 GET)의 {@code targetsVersion} */
    public record ClosurePutRequest(String startDate, String expectedEndDate, String notice, String expectedTargetsVersion) {
    }

    /** PUT 응답. {@code canceledCount} · {@code totalRefund}는 이번 요청에서 실제로 처리한 건수 · 환불액(같은 요청 재전송이면 0) */
    public record ClosureWriteResponse(StoreClosureRow.ClosureResponse closure, String businessStatus, String targetsVersion,
            int canceledCount, long totalRefund) {
    }

    /** POST /preview 요청. 날짜는 KST {@code YYYY-MM-DD}, 무기한이면 {@code expectedEndDate: null} */
    public record ClosurePreviewRequest(String startDate, String expectedEndDate) {
    }

    public record ClosurePreviewResponse(List<TargetResponse> targets, int targetCount, long totalRefund, String targetsVersion) {
    }

    /** 미리보기 대상 한 건. {@code refundAmount}는 예상 환불액(남은 예약금 전액) */
    public record TargetResponse(String reservationId, Instant startAt, int partySize, String maskedName, int depositAmount,
            long refundAmount) {
        static TargetResponse of(ClosureTarget t) {
            return new TargetResponse(String.valueOf(t.reservationId()), t.startAt(), t.partySize(), t.maskedName(),
                    t.depositAmount(), t.refundAmount());
        }
    }
}

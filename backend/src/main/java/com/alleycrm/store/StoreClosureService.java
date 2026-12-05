package com.alleycrm.store;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.reservation.ClosureRange;
import com.alleycrm.reservation.ClosureTarget;
import com.alleycrm.reservation.ReservationStateService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.regex.Pattern;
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
    private final Clock clock;

    StoreClosureService(StoreService stores, ReservationStateService reservations, Clock clock) {
        this.stores = stores;
        this.reservations = reservations;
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

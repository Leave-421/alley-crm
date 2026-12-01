package com.alleycrm.visitreport;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.reservation.CurrentVisitAmount;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.customer.CustomerService;
import com.alleycrm.reservation.CancelReason;
import com.alleycrm.reservation.ReservationStatus;
import com.alleycrm.settlement.SettlementLock;
import com.alleycrm.store.StoreService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 방문 신고(FR-STL-08 · 09, C23 · C24): 회원 신고 → 상인회 사장님 확인 요청 → 사장님 답변 · 근거 → 상인회 판정(인정 금액).
 * 인정된 신고는 상인회 대리 처리(D25)가 성공해야 끝난다. 예약 · 가게 · 정산은 다른 도메인 테이블이라 읽기만 한다.
 * 판정 · 조치 완료는 커밋 뒤 회원 알림(visit_report_updated).
 */
@Service
public class VisitReportService {

    /** 판단 근거 최대 길이(UTF-16 단위, DB 칸과 같다) */
    static final int MAX_REASON = 1000;

    static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");

    private final VisitReportRepository reports;
    private final CustomerService customers;
    private final StoreService stores;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final SettlementLock settlementLock;

    VisitReportService(VisitReportRepository reports, CustomerService customers, StoreService stores, JdbcTemplate jdbc,
                       Clock clock, ApplicationEventPublisher events, SettlementLock settlementLock) {
        this.reports = reports;
        this.customers = customers;
        this.stores = stores;
        this.jdbc = jdbc;
        this.clock = clock;
        this.events = events;
        this.settlementLock = settlementLock;
    }

    /**
     * 회원 신고(FR-STL-08 #1 ~ #3). 남의 예약은 404.
     * 금액 신고는 방문 처리된 예약만, 미처리 신고는 자동 취소된 예약만. 그 달 정산이 확정됐거나 같은 종류 신고가 있으면 409.
     * 정산 확정과 동시에 와도 한쪽만 반영되게 권역을 먼저 잠근다(⑧, 잠금 순서 권역 → 예약은 D25와 같다).
     */
    @Transactional
    public VisitReport create(AccountPrincipal me, long reservationId, String type) {
        me.requireRole(AccountRole.CUSTOMER);
        long customerId = customers.identifyMember(me.id());
        List<Long> regions = jdbc.queryForList(
                "SELECT s.region_id FROM reservation r JOIN store s ON s.id = r.store_id WHERE r.id = ?", Long.class,
                reservationId);
        if (regions.isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        settlementLock.lockRegion(regions.get(0));
        // 같은 예약에 동시에 신고해도 한 건만 남도록 예약 행을 잠근다
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.customer_id, r.status, r.cancel_reason, r.start_at, s.region_id
                FROM reservation r JOIN store s ON s.id = r.store_id
                WHERE r.id = ? FOR UPDATE
                """, reservationId);
        if (rows.isEmpty() || ((Number) rows.get(0).get("customer_id")).longValue() != customerId) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        Map<String, Object> r = rows.get(0);
        boolean reportable = VisitReport.TYPE_AMOUNT.equals(type)
                ? ReservationStatus.VISITED.equals(r.get("status"))
                : ReservationStatus.CANCELED.equals(r.get("status")) && CancelReason.AUTO_CANCELED.equals(r.get("cancel_reason"));
        if (!reportable) {
            throw new ApiException(ErrorCode.CONFLICT, VisitReport.TYPE_AMOUNT.equals(type)
                    ? "방문 처리된 예약만 금액을 신고할 수 있습니다." : "자동 취소된 예약만 '방문했어요'를 신고할 수 있습니다.");
        }
        if (settlementLock.isConfirmed(((Number) r.get("region_id")).longValue(), month((LocalDateTime) r.get("start_at")))) {
            throw new ApiException(ErrorCode.CONFLICT, "그 달 정산이 확정돼 신고를 받을 수 없습니다.");
        }
        if (reports.existsByReservationIdAndType(reservationId, type)) {
            throw new ApiException(ErrorCode.CONFLICT, "이미 신고한 예약입니다.");
        }
        return reports.save(VisitReport.received(reservationId, customerId, type, now()));
    }

    /** 회원의 내 신고, 최근 것부터 */
    @Transactional(readOnly = true)
    public List<VisitReportResponses.Mine> mine(AccountPrincipal me) {
        me.requireRole(AccountRole.CUSTOMER);
        long customerId = customers.identifyMember(me.id());
        return jdbc.query("""
                SELECT v.id, v.reservation_id, v.type, v.status, v.result, v.accepted_amount,
                       v.created_at, v.handled_at, v.action_completed_at,
                """ + MONTH_CONFIRMED + FROM_JOINS + """
                WHERE v.customer_id = ? ORDER BY v.created_at DESC, v.id DESC
                """, (rs, i) -> new VisitReportResponses.Mine(String.valueOf(rs.getLong("id")),
                String.valueOf(rs.getLong("reservation_id")), rs.getString("type"), rs.getString("status"),
                rs.getString("result"), (Integer) rs.getObject("accepted_amount"), rs.getBoolean("month_confirmed"),
                instant(rs.getObject("created_at", LocalDateTime.class)),
                instant(rs.getObject("handled_at", LocalDateTime.class)),
                instant(rs.getObject("action_completed_at", LocalDateTime.class))), customerId);
    }

    /** 상인회: 자기 권역 가게 예약의 신고, 오래된 것부터. status가 null이면 전부 */
    @Transactional(readOnly = true)
    public Page<VisitReportResponses.AssociationDetail> associationPage(AccountPrincipal me, String status, int page, int size) {
        me.requireRole(AccountRole.ASSOCIATION);
        return page("s.region_id = ?", me.regionId(), status, false, page, size, associationMapper());
    }

    /** 사장님: 내 가게 예약의 신고 중 확인 요청을 받은 것(확인 요청 · 조치 대기 · 끝), 최근 것부터 */
    @Transactional(readOnly = true)
    public Page<VisitReportResponses.Detail> ownerPage(AccountPrincipal me, int page, int size) {
        long storeId = stores.requireApprovedOwnStore(me);
        return page("r.store_id = ? AND v.status <> '" + VisitReport.STATUS_RECEIVED + "'", storeId, null, true, page, size,
                detailMapper());
    }

    /** 상인회: 신고 한 건(목록과 같은 모양). 다른 권역은 404 */
    @Transactional(readOnly = true)
    public VisitReportResponses.AssociationDetail associationDetail(AccountPrincipal me, long reportId) {
        me.requireRole(AccountRole.ASSOCIATION);
        return detail("s.region_id = ?", me.regionId(), reportId, associationMapper());
    }

    /** 사장님: 내 가게 신고 한 건. 다른 가게는 404 */
    @Transactional(readOnly = true)
    public VisitReportResponses.Detail ownerDetail(AccountPrincipal me, long reportId) {
        return detail("r.store_id = ?", stores.requireApprovedOwnStore(me), reportId, detailMapper());
    }

    /** 상인회: 접수된 신고를 그 가게 사장님에게 확인 요청한다. 커밋 뒤 사장님 알림 */
    @Transactional
    public VisitReport requestOwnerCheck(AccountPrincipal me, long reportId) {
        me.requireRole(AccountRole.ASSOCIATION);
        VisitReport report = lockInRegion(reportId, me.regionId());
        if (!VisitReport.STATUS_RECEIVED.equals(report.getStatus())) {
            throw new ApiException(ErrorCode.CONFLICT, "접수 상태인 신고만 확인을 요청할 수 있습니다.");
        }
        report.requestOwnerCheck();
        long storeId = jdbc.queryForObject("SELECT store_id FROM reservation WHERE id = ?", Long.class, report.getReservationId());
        events.publishEvent(new VisitReportOwnerCheckRequestedEvent(report.getId(), report.getReservationId(), storeId));
        return report;
    }

    /** 사장님: 확인 요청받은 신고에 답변과 확인 근거(생략 가능)를 낸다. 다시 내면 둘 다 고쳐 쓴다. 다른 가게 신고는 404 */
    @Transactional
    public VisitReport reply(AccountPrincipal me, long reportId, String reply, String evidence) {
        long storeId = stores.requireApprovedOwnStore(me);
        VisitReport report = lock(reportId, "r.store_id = ?", storeId);
        if (!VisitReport.STATUS_OWNER_CHECK_REQUESTED.equals(report.getStatus())) {
            throw new ApiException(ErrorCode.CONFLICT, "확인 요청 중인 신고에만 답할 수 있습니다.");
        }
        String evidenceText = evidence == null || evidence.isBlank() ? null : evidence.strip();
        report.reply(reply.strip(), evidenceText, now());
        return report;
    }

    /**
     * 상인회: 확인 요청한 신고를 판정한다(FR-STL-08 #4, 11-29 · 11-30). 사장님 답변 · 근거가 없어도 판정할 수 있고 자동 인정은 없다.
     * 인정이면 인정 금액(쿠폰 할인 전 방문 금액)이 필수, 불인정이면 넣지 않는다. 금액 신고의 인정 금액이 지금 방문 금액과 같으면
     * 고칠 것이 없어 바로 끝난다(③). 그 밖의 인정은 상인회 대리 처리(D25)를 기다린다. 커밋 뒤 회원 알림.
     * 판단 근거는 인정 · 불인정 모두 필수: 앞뒤 공백(String.strip)을 뺀 1 ~ 1,000자(String.length, UTF-16), 12-01.
     */
    @Transactional
    public VisitReport recordResult(AccountPrincipal me, long reportId, String result, Integer acceptedAmount, String reason) {
        me.requireRole(AccountRole.ASSOCIATION);
        boolean valid = VisitReport.RESULT_VALID.equals(result);
        if (valid != (acceptedAmount != null)) {
            throw new ApiException(ErrorCode.INVALID, valid ? "인정하면 인정 금액이 필요합니다." : "불인정에는 인정 금액을 넣지 않습니다.");
        }
        String reasonText = reason == null ? "" : reason.strip();
        if (reasonText.isEmpty() || reasonText.length() > MAX_REASON) {
            throw new ApiException(ErrorCode.INVALID, "판단 근거는 1 ~ 1,000자로 적어 주세요.");
        }
        VisitReport report = lockInRegion(reportId, me.regionId());
        if (!VisitReport.STATUS_OWNER_CHECK_REQUESTED.equals(report.getStatus())) {
            throw new ApiException(ErrorCode.CONFLICT, "사장님에게 확인을 요청한 신고만 판정할 수 있습니다.");
        }
        Integer visitAmount = jdbc.queryForObject("SELECT " + CurrentVisitAmount.SQL + " FROM reservation r WHERE r.id = ?", Integer.class,
                report.getReservationId());
        boolean nothingToFix = valid && VisitReport.TYPE_AMOUNT.equals(report.getType()) && acceptedAmount.equals(visitAmount);
        report.decide(result, acceptedAmount, reasonText, nothingToFix, now());
        events.publishEvent(new VisitReportUpdatedEvent(report.getId(), report.getReservationId(), report.getCustomerId(),
                report.getStatus(), report.getResult()));
        return report;
    }

    /**
     * D25 상인회 대리 처리가 같은 트랜잭션에서 먼저 부른다(잠금 순서: 권역 → 이것 → 예약). 조치 대기 신고면 행을 잠가
     * 예약 · 종류 · 인정 금액을 돌려주고, 아니면(없음 · 판정 전 · 이미 끝남) 비어 있다 — D가 409로 거절한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Actionable> findActionable(long reportId) {
        return jdbc.query("""
                SELECT reservation_id, type, accepted_amount FROM visit_report
                WHERE id = ? AND status = ? FOR UPDATE
                """, (rs, i) -> new Actionable(rs.getLong("reservation_id"), rs.getString("type"),
                rs.getInt("accepted_amount")), reportId, VisitReport.STATUS_ACTION_PENDING).stream().findFirst();
    }

    /**
     * D25가 정정 · 늦은 방문 처리에 성공한 같은 트랜잭션에서 부른다: 조치 대기 → 끝. 처리가 실패해 되돌아가면 이것도 되돌아간다.
     * 이미 끝났으면 false(D가 409). 같은 요청이 다시 오거나 동시에 와도 한 번만 반영된다. 커밋 뒤 회원 알림.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean completeAction(long reportId) {
        int changed = jdbc.update("""
                UPDATE visit_report SET status = ?, action_completed_at = ? WHERE id = ? AND status = ?
                """, VisitReport.STATUS_DONE, LocalDateTime.ofInstant(now(), ZoneOffset.UTC), reportId,
                VisitReport.STATUS_ACTION_PENDING);
        if (changed == 0) {
            return false;
        }
        Map<String, Object> row = jdbc.queryForMap("SELECT reservation_id, customer_id, result FROM visit_report WHERE id = ?",
                reportId);
        events.publishEvent(new VisitReportUpdatedEvent(reportId, ((Number) row.get("reservation_id")).longValue(),
                ((Number) row.get("customer_id")).longValue(), VisitReport.STATUS_DONE, (String) row.get("result")));
        return true;
    }

    /** 조치를 기다리는 인정된 신고. acceptedAmount는 정정 금액 · 늦은 방문 금액(쿠폰 할인 전) */
    public record Actionable(long reservationId, String type, int acceptedAmount) {
    }

    private VisitReport lockInRegion(long reportId, Long regionId) {
        return lock(reportId, "s.region_id = ?", regionId);
    }

    /** 조건(권역 · 가게)에 맞는 신고만 잠가 읽는다. 아니면 존재를 숨기고 404 */
    private VisitReport lock(long reportId, String scope, Object scopeValue) {
        List<Long> ids = jdbc.queryForList("SELECT v.id " + FROM_JOINS + "WHERE v.id = ? AND " + scope + " FOR UPDATE",
                Long.class, reportId, scopeValue);
        if (ids.isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return reports.findById(reportId).orElseThrow();
    }

    /** scope는 이 클래스 안의 고정 문자열뿐이고 값은 모두 바인딩한다 */
    private <T> Page<T> page(String scope, Object scopeValue, String status, boolean newestFirst, int page, int size,
                             RowMapper<T> mapper) {
        List<Object> args = new ArrayList<>(List.of(scopeValue));
        String where = scope;
        if (status != null) {
            where += " AND v.status = ?";
            args.add(status);
        }
        String from = FROM_JOINS + "WHERE " + where;
        long total = jdbc.queryForObject("SELECT COUNT(*) " + from, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        String order = newestFirst ? "v.created_at DESC, v.id DESC" : "v.created_at, v.id";
        List<T> items = jdbc.query(DETAIL_SELECT + from + " ORDER BY " + order + " LIMIT ? OFFSET ?", mapper, args.toArray());
        return new Page<>(items, total);
    }

    private <T> T detail(String scope, Object scopeValue, long reportId, RowMapper<T> mapper) {
        List<T> rows = jdbc.query(DETAIL_SELECT + FROM_JOINS + "WHERE v.id = ? AND " + scope, mapper, reportId, scopeValue);
        if (rows.isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return rows.get(0);
    }

    private static final String FROM_JOINS = """
            FROM visit_report v
            JOIN reservation r ON r.id = v.reservation_id JOIN store s ON s.id = r.store_id
            """;
    /** 그 달(예약 시작 달, 운영 시간대 Asia/Seoul = UTC+9, 서머타임 없음) 권역 정산이 확정됐는지 */
    private static final String MONTH_CONFIRMED = """
                   EXISTS (SELECT 1 FROM settlement st
                           WHERE st.region_id = s.region_id AND st.status = 'confirmed'
                             AND st.month = DATE_FORMAT(DATE_ADD(r.start_at, INTERVAL 9 HOUR), '%Y-%m')) AS month_confirmed
            """;
    private static final String DETAIL_SELECT = """
            SELECT v.id, v.type, v.status, v.result, v.accepted_amount, v.association_reason,
                   v.owner_reply, v.owner_evidence, v.owner_replied_at,
                   v.created_at, v.handled_at, v.action_completed_at, s.id AS store_id, s.name AS store_name,
                   r.id AS reservation_id, r.reservation_no, r.start_at,
            """ + CurrentVisitAmount.SQL + " AS visit_amount,\n" + MONTH_CONFIRMED;

    private static RowMapper<VisitReportResponses.Detail> detailMapper() {
        return (rs, i) -> {
            LocalDateTime startAt = rs.getObject("start_at", LocalDateTime.class);
            return new VisitReportResponses.Detail(
                    String.valueOf(rs.getLong("id")), rs.getString("type"), rs.getString("status"), rs.getString("result"),
                    String.valueOf(rs.getLong("store_id")), rs.getString("store_name"),
                    String.valueOf(rs.getLong("reservation_id")), rs.getString("reservation_no"),
                    instant(startAt), month(startAt), rs.getBoolean("month_confirmed"),
                    rs.getObject("visit_amount", Integer.class), (Integer) rs.getObject("accepted_amount"),
                    rs.getString("owner_reply"), rs.getString("owner_evidence"),
                    instant(rs.getObject("owner_replied_at", LocalDateTime.class)),
                    instant(rs.getObject("created_at", LocalDateTime.class)),
                    instant(rs.getObject("handled_at", LocalDateTime.class)),
                    instant(rs.getObject("action_completed_at", LocalDateTime.class)));
        };
    }

    /** 상인회 응답: 신고 건 + 판단 근거 */
    private static RowMapper<VisitReportResponses.AssociationDetail> associationMapper() {
        RowMapper<VisitReportResponses.Detail> detail = detailMapper();
        return (rs, i) -> new VisitReportResponses.AssociationDetail(detail.mapRow(rs, i), rs.getString("association_reason"));
    }

    /** 정산 달 = 예약 시작 달(운영 시간대), 월 정산(D17)과 같은 기준. DB 시각은 UTC 벽시계 */
    static String month(LocalDateTime startAtUtc) {
        return YearMonth.from(startAtUtc.toInstant(ZoneOffset.UTC).atZone(SERVICE_ZONE)).toString();
    }

    private static Instant instant(LocalDateTime utc) {
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }

    private Instant now() {
        return Instant.now(clock);
    }

    record Page<T>(List<T> items, long totalElements) {
    }
}

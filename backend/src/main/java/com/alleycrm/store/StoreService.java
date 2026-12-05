package com.alleycrm.store;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountRole;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 승인된 사장님 확인(FR-AUTH-04). 사장님 기능의 Controller는 여기서 가게 ID를 얻는다.
 * 가입 상태는 승인 · 거절로 바뀌므로 세션 값이 아니라 매 요청 DB에서 확인한다.
 */
@Service
public class StoreService {

    /** 참여 가게: 승인됐고, 탈퇴 신청 중이어도 처리 전까지는 참여 중 */
    private static final List<String> PARTICIPATING =
            List.of(StoreJoinStatus.APPROVED, StoreJoinStatus.WITHDRAW_REQUESTED);

    private final StoreRepository stores;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    StoreService(StoreRepository stores, JdbcTemplate jdbc, Clock clock, ApplicationEventPublisher events) {
        this.stores = stores;
        this.jdbc = jdbc;
        this.clock = clock;
        this.events = events;
    }

    /** 사장님이 아니거나 가게가 참여 가게(승인 · 탈퇴 신청 중)가 아니면 403 forbidden_role. 가게 ID는 세션 계정에서만 정한다. */
    @Transactional(readOnly = true)
    public long requireApprovedOwnStore(AccountPrincipal me) {
        me.requireRole(AccountRole.OWNER);
        if (me.storeId() == null) {
            throw new ApiException(ErrorCode.FORBIDDEN_ROLE);
        }
        Store store = stores.findById(me.storeId()).orElseThrow(() -> new ApiException(ErrorCode.FORBIDDEN_ROLE));
        if (!StoreJoinStatus.isParticipating(store.getJoinStatus())) {
            throw new ApiException(ErrorCode.FORBIDDEN_ROLE);
        }
        return store.getId();
    }

    /** 권역 목록, ID순(로그인 불필요). v1은 권역 1개라 화면이 권역 ID를 여기서 얻는다(#214). */
    @Transactional(readOnly = true)
    public List<RegionResponse> regions() {
        return jdbc.query("SELECT id, name FROM region ORDER BY id",
                (rs, n) -> new RegionResponse(String.valueOf(rs.getLong("id")), rs.getString("name")));
    }

    /** 권역의 참여 가게(승인 · 탈퇴 신청), ID순. 없는 권역은 404. */
    @Transactional(readOnly = true)
    public List<Store> participatingStores(long regionId) {
        Integer regions = jdbc.queryForObject("SELECT COUNT(*) FROM region WHERE id = ?", Integer.class, regionId);
        if (regions == null || regions == 0) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return stores.findByRegionIdAndJoinStatusInOrderByIdAsc(regionId, PARTICIPATING);
    }

    /** 상인회: 자기 권역 가게의 주소 · 골목 · 지도 좌표를 고친다(FR-STO-02). 다른 권역 가게는 404. */
    @Transactional
    public Store updateLocation(AccountPrincipal me, long storeId, String address, String alley,
            BigDecimal mapX, BigDecimal mapY) {
        me.requireRole(AccountRole.ASSOCIATION);
        Store store = stores.findById(storeId)
                .filter(s -> s.getRegionId().equals(me.regionId()))
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        store.moveTo(address, alley, mapX, mapY);
        return store;
    }

    /** 사장님: 내 가게(승인된 가게만). */
    @Transactional(readOnly = true)
    public Store myStore(AccountPrincipal me) {
        return approvedOwnStore(me);
    }

    /**
     * 사장님: 영업 상태 · 예약 받기를 바꾼다(FR-STO-02 #1 · #2, C22 · C26 #490 12-04 계약 4장 「상태 API 연동」).
     * 비교는 저장값이 아니라 가게 행을 잠근 뒤 다시 읽은 <b>실제</b> 상태로 한다.
     * <ul>
     *   <li>새 휴업(실제 상태가 휴업이 아닌데 {@code paused}) → 409. 휴업은 휴업 일정 API(PUT /owner/store/closure)로 정한다</li>
     *   <li>실제 휴업 중 {@code open}(예정 휴업이 시작돼 저장값은 open인 가게 포함) → 409. 영업 재개는 POST /owner/store/closure/resume</li>
     *   <li>요청 상태가 실제 상태와 같으면 예약 받기만 바꾼다(휴업 일정 · 공지 · 바뀐 시각 · 이벤트 그대로)</li>
     *   <li>운영 중단 전환 · 해제는 그대로: 바뀐 시각 · 비영업 구간 · 일정 정리 · 이벤트(운영 중단이면 미사용 가게 쿠폰 적용 취소, E28)</li>
     * </ul>
     */
    @Transactional
    public Store changeStatus(AccountPrincipal me, String businessStatus, boolean reservationEnabled) {
        Store store = lockedApprovedOwnStore(me);
        Instant now = Instant.now(clock);
        String actual = lockedClosureRow(store.getId()).status(today(now));
        if (StoreClosureState.PAUSED.equals(businessStatus) && !StoreClosureState.PAUSED.equals(actual)) {
            throw new ApiException(ErrorCode.CONFLICT, "휴업은 휴업 일정에서 기간과 함께 정해 주세요.");
        }
        if (StoreClosureState.OPEN.equals(businessStatus) && StoreClosureState.PAUSED.equals(actual)) {
            throw new ApiException(ErrorCode.CONFLICT, "휴업 중인 가게는 휴업 일정의 영업 재개로 다시 열어 주세요.");
        }
        if (businessStatus.equals(actual)) {
            store.changeReservationEnabled(reservationEnabled);
            return store;
        }
        if (store.changeStatus(businessStatus, reservationEnabled, now)) {
            recordStatusChange(store.getId(), businessStatus, now);
            events.publishEvent(new StoreBusinessStatusChangedEvent(store.getId(), businessStatus));
        }
        return store;
    }

    /** 휴업 쓰기용: 사장님 가게 행을 먼저 잠그고(FOR UPDATE) 참여 가게인지 본다. 가게 ID */
    long lockApprovedOwnStore(AccountPrincipal me) {
        return lockedApprovedOwnStore(me).getId();
    }

    /** 휴업 재개용: 저장값이 휴업이면 영업으로 바꾸고 바뀐 시각을 남긴다(예약 받기는 그대로). 저장값이 바뀌었으면 true */
    boolean reopenStored(long storeId, Instant now) {
        Store store = stores.findById(storeId).orElseThrow();
        if (!StoreClosureState.PAUSED.equals(store.getBusinessStatus())) {
            return false;
        }
        store.changeStatus(StoreClosureState.OPEN, store.isReservationEnabled(), now);
        stores.flush();
        events.publishEvent(new StoreBusinessStatusChangedEvent(storeId, StoreClosureState.OPEN));
        return true;
    }

    /**
     * 영업 상태가 실제로 바뀐 뒤 비영업 구간 이력과 휴업 일정을 맞춘다(C26, 가게 행 잠금 안에서).
     * 시작 전 구간은 지우고, 진행 중 구간은 지금 닫고, 휴업 · 운영 중단이면 지금부터 새 구간을 연다(구간 사이 공백 없음).
     * 휴업이면 오늘 시작 · 무기한 일정, 그 밖에는 일정을 비운다. 버전을 올려 이전 휴업 확인(미리보기)을 무효로 만든다.
     */
    private void recordStatusChange(long storeId, String businessStatus, Instant now) {
        jdbc.update("DELETE FROM store_closure_period WHERE store_id = ? AND start_at > ?", storeId, ServiceTime.utc(now));
        jdbc.update("UPDATE store_closure_period SET end_at = ? WHERE store_id = ? AND end_at IS NULL",
                ServiceTime.utc(now), storeId);
        if (!StoreClosureState.OPEN.equals(businessStatus)) {
            jdbc.update("INSERT INTO store_closure_period (store_id, type, start_at) VALUES (?, ?, ?)",
                    storeId, businessStatus, ServiceTime.utc(now));
        }
        LocalDate start = StoreClosureState.PAUSED.equals(businessStatus) ? today(now) : null;
        jdbc.update("""
                UPDATE store SET closure_start_date = ?, closure_expected_end_date = NULL, closure_notice = NULL,
                                 closure_version = closure_version + 1
                WHERE id = ?
                """, start == null ? null : Date.valueOf(start), storeId);
    }

    /**
     * 지금(서버 Clock, KST 날짜) 실제 영업 상태 {@code open} · {@code paused} · {@code closed}(C26). 없는 가게는 404 not_found.
     * 가입 상태는 보지 않는다(참여 가게 거르기는 호출 쪽). 잠그지 않는 일반 조회다.
     */
    @Transactional(readOnly = true)
    public String effectiveStatus(long storeId) {
        String status = effectiveStatuses(List.of(storeId)).get(storeId);
        if (status == null) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return status;
    }

    /** {@link #effectiveStatus}를 여러 가게에 SQL 한 번으로. 빈 목록이면 SQL 없이 빈 Map, 같은 ID는 한 번, 없는 ID는 Map에 넣지 않는다 */
    @Transactional(readOnly = true)
    public Map<Long, String> effectiveStatuses(Collection<Long> storeIds) {
        LocalDate today = today(Instant.now(clock));
        return closureStates(storeIds).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().status(today)));
    }

    /**
     * 그 날짜(KST)가 휴업 · 운영 중단으로 막힌 날인지(C26, 예약 목적 추천 · 날짜 접수 판단용). SQL 한 번.
     * 빈 목록 · 같은 ID · 없는 ID 규칙은 {@link #effectiveStatuses}와 같다. 영업시간 · 휴무 요일 · 예약 받기 · 예약 가능 기간은 보지 않는다.
     */
    @Transactional(readOnly = true)
    public Map<Long, Boolean> closedOn(Collection<Long> storeIds, LocalDate date) {
        LocalDate today = today(Instant.now(clock));
        return closureStates(storeIds).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().closedOn(date, today)));
    }

    private Map<Long, StoreClosureState> closureStates(Collection<Long> storeIds) {
        return closureRows(storeIds).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().state()));
    }

    /**
     * 가게 응답 `Store`(C6 · C22). 실제 영업 상태 · {@code closure} · {@code reservable}은 가게 행을 다시 읽어 계산한다.
     * 목록은 {@link #responses}로 SQL 한 번에 읽는다(가게마다 따로 읽지 않는다).
     */
    @Transactional(readOnly = true)
    public StoreResponse response(Store store) {
        return responses(List.of(store)).get(0);
    }

    /** 가게 응답 여러 개: 휴업 일정 · 접수 재료를 SQL 한 번으로 읽는다. 순서는 넘긴 순서 그대로 */
    @Transactional(readOnly = true)
    public List<StoreResponse> responses(List<Store> list) {
        stores.flush(); // 같은 트랜잭션에서 바꾼 가게 값(영업 상태 · 예약 받기)을 먼저 DB에 써서 아래 SQL이 보게 한다
        Map<Long, StoreClosureRow> rows = closureRows(list.stream().map(Store::getId).toList());
        LocalDate today = today(Instant.now(clock));
        return list.stream().map(s -> StoreResponse.of(s, rows.get(s.getId()), today)).toList();
    }

    /** 가게 행의 영업 상태 · 휴업 일정 · 접수 재료, SQL 한 번. 빈 목록이면 SQL 없이 빈 Map, 없는 ID는 넣지 않는다 */
    Map<Long, StoreClosureRow> closureRows(Collection<Long> storeIds) {
        Set<Long> ids = new LinkedHashSet<>(storeIds);
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        Map<Long, StoreClosureRow> out = new HashMap<>();
        jdbc.query(CLOSURE_ROW_COLUMNS + " WHERE id IN (" + marks + ")", rs -> {
            StoreClosureRow row = closureRow(rs);
            out.put(row.id(), row);
        }, ids.toArray());
        return out;
    }

    /**
     * 가게 행 하나를 잠그는 읽기로(FOR UPDATE). 휴업 쓰기 · 영업 상태 쓰기가 가게 행 잠금 뒤 최신 값을 다시 읽을 때 쓴다(9장).
     * 잠그는 읽기라 TiDB에서도 트랜잭션 시작 시점 스냅숏이 아니라 최신 커밋을 본다.
     */
    StoreClosureRow lockedClosureRow(long storeId) {
        return jdbc.query(CLOSURE_ROW_COLUMNS + " WHERE id = ? FOR UPDATE", (rs, n) -> closureRow(rs), storeId)
                .stream().findFirst().orElseThrow(() -> new ApiException(ErrorCode.FORBIDDEN_ROLE));
    }

    private static final String CLOSURE_ROW_COLUMNS = """
            SELECT id, join_status, business_status, reservation_enabled, booking_window_days,
                   closure_start_date, closure_expected_end_date, closure_notice, closure_version
            FROM store""";

    private static StoreClosureRow closureRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Date start = rs.getDate("closure_start_date");
        Date end = rs.getDate("closure_expected_end_date");
        return new StoreClosureRow(rs.getLong("id"), rs.getString("join_status"), rs.getString("business_status"),
                rs.getBoolean("reservation_enabled"), rs.getInt("booking_window_days"),
                start == null ? null : start.toLocalDate(), end == null ? null : end.toLocalDate(),
                rs.getString("closure_notice"), rs.getInt("closure_version"));
    }

    static LocalDate today(Instant now) {
        return LocalDate.ofInstant(now, ServiceTime.ZONE);
    }

    /** 사장님: 영업시간 · 휴무일을 바꾼다(FR-STO-02 #4). 이미 받은 예약은 그대로 둔다. */
    @Transactional
    public Store changeHours(AccountPrincipal me, OwnerStoreHoursRequest hours) {
        StoreJoinInfo.checkHours(hours.openTime(), hours.closeTime(), hours.closedDays());
        Store store = approvedOwnStore(me);
        store.changeHours(hours.openTime(), hours.closeTime(), StoreJoinInfo.closedDaysValue(hours.closedDays()));
        return store;
    }

    private Store approvedOwnStore(AccountPrincipal me) {
        return stores.findById(requireApprovedOwnStore(me)).orElseThrow();
    }

    /**
     * 가게 행을 먼저 잠그고(FOR UPDATE) 그 값으로 승인 여부를 본다. 영업 상태 · 휴업 쓰기는 이 잠금으로 한 줄로 선다(12-04 계약 9장).
     * 잠그는 읽기가 첫 조회라 TiDB에서도 잠금 뒤 최신 값을 본다.
     */
    private Store lockedApprovedOwnStore(AccountPrincipal me) {
        me.requireRole(AccountRole.OWNER);
        if (me.storeId() == null) {
            throw new ApiException(ErrorCode.FORBIDDEN_ROLE);
        }
        Store store = stores.findForUpdate(me.storeId()).orElseThrow(() -> new ApiException(ErrorCode.FORBIDDEN_ROLE));
        if (!StoreJoinStatus.isParticipating(store.getJoinStatus())) {
            throw new ApiException(ErrorCode.FORBIDDEN_ROLE);
        }
        return store;
    }

    /** 경로의 가게 ID가 내 가게가 아니면 존재를 숨기고 404 not_found(IDOR), 그다음 승인 확인. */
    @Transactional(readOnly = true)
    public long requireApprovedOwnStore(AccountPrincipal me, long storeIdInPath) {
        me.requireOwnStore(storeIdInPath);
        return requireApprovedOwnStore(me);
    }
}

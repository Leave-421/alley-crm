package com.alleycrm.reservation.owner;

import static com.alleycrm.common.time.ServiceTime.instant;
import static com.alleycrm.common.time.ServiceTime.utc;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.coupon.dto.VisitCouponDiscount;
import com.alleycrm.coupon.service.CouponApplyService;
import com.alleycrm.coupon.service.CouponVisitService;
import com.alleycrm.reservation.Reservation;
import com.alleycrm.reservation.ReservationResponse.AppliedCoupon;
import com.alleycrm.reservation.ReservationResponse;
import com.alleycrm.reservation.ReservationStateService;
import com.alleycrm.setting.SettingKey;
import com.alleycrm.setting.SettingService;
import com.alleycrm.reservation.StoreRegion;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

/**
 * 사장님 예약: 확정 취소(D28), 날짜별 목록 · 상세(D4), 방문 처리(D11). 계약: CONTRACTS_API 「사장님 예약」.
 * 적용 쿠폰은 E14의 {@link CouponApplyService#appliedCouponFor}로 채운다(3.6 S-1).
 */
@RestController
class OwnerReservationController {

    private static final String ITEM_COLUMNS = """
            SELECT r.id, r.reservation_no, r.start_at, r.party_size, r.status, r.cancel_reason, r.cancel_detail, r.requested_at,
                   r.request_note, r.cancel_note, r.deposit_amount, r.refund_amount, r.course_proposal_id, r.visit_amount, r.visited_at,
                   r.pending_start_at, r.pending_party_size, r.delay_eta,
                   r.customer_id, c.type AS customer_type, c.name, f.fee_amount AS referral_fee
            FROM reservation r JOIN customer c ON c.id = r.customer_id
            LEFT JOIN referral_fee f ON f.reservation_id = r.id
            """;

    private final ReservationStateService states;
    private final OwnerStoreResolver owners;
    private final JdbcTemplate jdbc;
    private final CouponApplyService couponApply;
    private final CouponVisitService couponVisit;
    private final SettingService settings;
    private final ObjectMapper json;

    OwnerReservationController(ReservationStateService states, OwnerStoreResolver owners, JdbcTemplate jdbc,
            CouponApplyService couponApply, CouponVisitService couponVisit, SettingService settings, ObjectMapper json) {
        this.states = states;
        this.owners = owners;
        this.jdbc = jdbc;
        this.couponApply = couponApply;
        this.couponVisit = couponVisit;
        this.settings = settings;
        this.json = json;
    }

    /**
     * 사장님 확정 취소(D28): 사유(1~200자)를 받아 가게 측 취소(store_rejected)로 바꾼다. 예약금 100% 환불 · 쿠폰 적용 취소.
     * 쿠폰은 '적용 취소'가 되어 null이다.
     */
    @PostMapping("/api/v1/owner/reservations/{id}/cancel")
    ReservationResponse cancel(@PathVariable long id, @RequestBody(required = false) CancelRequest body,
            Authentication auth) {
        Reservation r = states.cancelByOwner(owners.storeIdOf(auth), id, body == null ? null : body.reason());
        return ReservationResponse.of(r, couponApply.appliedCouponFor(r.getId()));
    }

    record CancelRequest(String reason) {
    }

    /**
     * 방문 처리(D11): 결제 금액(쿠폰 할인 전)을 받는다. 응답은 Reservation 모양에 실제 쿠폰 할인액
     * {@code couponDiscountAmount}(E14 discountFor, 쿠폰 없으면 null)를 더한다.
     */
    @PostMapping("/api/v1/owner/reservations/{id}/visit")
    Map<String, Object> visit(@PathVariable long id, @RequestBody VisitRequest body, Authentication auth) {
        return visitResult(states.visit(owners.storeIdOf(auth), id, body == null ? null : body.visitAmount()));
    }

    private Map<String, Object> visitResult(Reservation r) {
        @SuppressWarnings("unchecked")
        Map<String, Object> out = new LinkedHashMap<>(json.convertValue(
                ReservationResponse.of(r, couponApply.appliedCouponFor(r.getId())), Map.class));
        out.put("couponDiscountAmount", couponVisit.discountFor(r.getId(), r.getVisitAmount())
                .map(VisitCouponDiscount::discountAmount).orElse(null));
        // 소개 확정 · 수수료: 방문 처리와 같은 트랜잭션에서 D15가 만든 수수료 행
        Integer fee = referralFee(r.getId());
        out.put("referralConfirmed", fee != null);
        out.put("referralFee", fee);
        return out;
    }

    record VisitRequest(Integer visitAmount) {
    }

    /**
     * 운영 시간대 기준 그 날짜에 시작하는 내 가게 예약, 시각 순. 하루치라 페이지를 나누지 않는다.
     * 한 읽기 트랜잭션으로 묶어 예약마다의 쿠폰 조회가 트랜잭션을 따로 열지 않게 한다(배포 DB는 문장마다 왕복이 길다).
     */
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    @GetMapping("/api/v1/owner/reservations")
    Map<String, Object> byDate(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            Authentication auth) {
        long storeId = owners.storeIdOf(auth);
        LocalDateTime from = utc(date.atStartOfDay(ServiceTime.ZONE).toInstant());
        LocalDateTime to = utc(date.plusDays(1).atStartOfDay(ServiceTime.ZONE).toInstant());
        List<OwnerReservationItem> items = jdbc.query(ITEM_COLUMNS + """
                WHERE r.store_id = ? AND r.start_at >= ? AND r.start_at < ?
                ORDER BY r.start_at, r.id
                """, (rs, i) -> item(rs), storeId, from, to);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("referralFeeRate", referralFeeRate(storeId));
        out.put("items", items);
        return out;
    }

    /** 예약 상세(O-13 · O-01 방문 처리 화면). 다른 가게 예약은 404 */
    @GetMapping("/api/v1/owner/reservations/{id}")
    Map<String, Object> detail(@PathVariable long id, Authentication auth) {
        long storeId = owners.storeIdOf(auth);
        List<OwnerReservationItem> rows = jdbc.query(ITEM_COLUMNS + " WHERE r.id = ? AND r.store_id = ?",
                (rs, i) -> item(rs), id, storeId);
        if (rows.isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> out = new LinkedHashMap<>(json.convertValue(rows.get(0), Map.class));
        out.put("referralFeeRate", referralFeeRate(storeId));
        return out;
    }

    /** 확정된 소개 수수료(원). 소개가 아니면 null */
    private Integer referralFee(long reservationId) {
        List<Integer> fees = jdbc.queryForList("SELECT fee_amount FROM referral_fee WHERE reservation_id = ?",
                Integer.class, reservationId);
        return fees.isEmpty() ? null : fees.get(0);
    }

    /** 소개 수수료율(설정값, NFR-04). 화면의 수수료 미리보기용 */
    private BigDecimal referralFeeRate(long storeId) {
        long regionId = StoreRegion.of(jdbc, storeId);
        return settings.getDecimal(regionId, SettingKey.REFERRAL_FEE_RATE);
    }

    private OwnerReservationItem item(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        return new OwnerReservationItem(
                String.valueOf(id),
                rs.getString("reservation_no"),
                instant(rs.getObject("start_at", LocalDateTime.class)),
                rs.getInt("party_size"),
                rs.getString("status"),
                rs.getString("cancel_reason"),
                rs.getString("cancel_detail"),
                instant(rs.getObject("requested_at", LocalDateTime.class)),
                rs.getString("request_note"),
                rs.getString("cancel_note"),
                rs.getInt("deposit_amount"),
                (Integer) rs.getObject("refund_amount"),
                rs.getString("customer_type"),
                String.valueOf(rs.getLong("customer_id")),
                NameMask.mask(rs.getString("name")),
                rs.getObject("course_proposal_id") != null,
                (Integer) rs.getObject("visit_amount"),
                instant(rs.getObject("visited_at", LocalDateTime.class)),
                couponApply.appliedCouponFor(id),
                rs.getObject("referral_fee") != null,
                (Integer) rs.getObject("referral_fee"),
                instant(rs.getObject("pending_start_at", LocalDateTime.class)),
                (Integer) rs.getObject("pending_party_size"),
                instant(rs.getObject("delay_eta", LocalDateTime.class)));
    }

    /**
     * 사장님 목록 · 상세 한 줄. 손님 이름은 가린 값만, 전화번호 · 보낸 가게는 넣지 않는다(FR-CUS-05, FR-RSV-04).
     */
    record OwnerReservationItem(
            String id,
            String reservationNo,
            Instant startAt,
            int partySize,
            String status,
            String cancelReason,
            String cancelDetail,
            Instant requestedAt,
            String requestNote,
            String cancelNote,
            int depositAmount,
            Integer refundAmount,
            String customerType,
            String customerId,
            String maskedName,
            boolean fromRecommendation,
            Integer visitAmount,
            Instant visitedAt,
            AppliedCoupon coupon,
            boolean referralConfirmed,
            Integer referralFee,
            Instant pendingStartAt,
            Integer pendingPartySize,
            Instant expectedArrivalAt) {
    }
}

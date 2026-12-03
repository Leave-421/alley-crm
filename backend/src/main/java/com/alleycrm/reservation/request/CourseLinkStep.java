package com.alleycrm.reservation.request;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.reservation.ReservationStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 40 코스 연결 (D12, FR-RSV-11 · 기획 11-26 (2)). '다음 코스로 예약하기'일 때만 돈다(일반 예약은 건너뜀, #5).
 * <ul>
 *   <li>기준 예약: 같은 손님의 예약이어야 한다(아니면 not_found). 취소 · 거절된 기준 예약은 쓸 수 없다(#1, conflict)</li>
 *   <li>시간: 기준 예약일(운영 시간대)과 같은 날이면 기준 예약 시각보다 늦어야 한다(#6, conflict). 다른 날은 제한 없음(#7).
 *       겹침 판정은 두지 않는다(11-26 (2))</li>
 *   <li>정식 코스 제안(courseProposalId): 그 기준 예약 · 이 가게의 제안이어야 한다(conflict). 기준 예약일 당일이 끝나기 전
 *       (신청 시각 기준)이면 소개 후보로 제안 id · 보낸 가게를 남기고, 지났으면 코스로만 연결한다(05-policy 「소개 판정」)</li>
 * </ul>
 */
@Component
class CourseLinkStep implements ReservationRequestStep {

    private final JdbcTemplate jdbc;

    CourseLinkStep(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public int order() {
        return COURSE;
    }

    /**
     * 기준 예약이 이 손님의 것인가. 같은 손님 ID이거나, 둘 다 파기되지 않은 비회원이고 전화번호가 같으면 같은 손님으로 본다.
     * 첫 신청이 동시에 들어오면 한 전화번호에 비회원 손님이 둘 생길 수 있어서, 비회원 예약 조회(C13)와 같은 기준을 쓴다.
     */
    private boolean sameOwner(long baseCustomerId, long customerId) {
        if (baseCustomerId == customerId) {
            return true;
        }
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM customer a JOIN customer b ON b.phone = a.phone
                WHERE a.id = ? AND b.id = ? AND a.type = 'guest' AND b.type = 'guest'
                  AND a.purged_at IS NULL AND b.purged_at IS NULL
                """, Integer.class, baseCustomerId, customerId);
        return n != null && n > 0;
    }

    @Override
    public void apply(ReservationRequestContext ctx) {
        Long rootId = ctx.getCourseRootId();
        if (rootId == null) {
            if (ctx.getCourseProposalId() != null) {
                throw new ApiException(ErrorCode.INVALID); // 제안만 있고 기준 예약이 없음
            }
            return;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT store_id, customer_id, start_at, status FROM reservation WHERE id = ?", rootId);
        if (rows.isEmpty() || !sameOwner(((Number) rows.get(0).get("customer_id")).longValue(), ctx.getCustomerId())) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        Map<String, Object> base = rows.get(0);
        long baseStoreId = ((Number) base.get("store_id")).longValue();
        Instant baseStart = ServiceTime.instant((LocalDateTime) base.get("start_at"));
        if (ReservationStatus.CANCELED.equals(base.get("status"))) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (baseStoreId == ctx.getStoreId()) {
            throw new ApiException(ErrorCode.CONFLICT); // 다음 코스는 다른 가게
        }
        LocalDate baseDay = LocalDate.ofInstant(baseStart, SlotRules.SERVICE_ZONE);
        LocalDate day = LocalDate.ofInstant(ctx.getStartAt(), SlotRules.SERVICE_ZONE);
        if (day.equals(baseDay) && !ctx.getStartAt().isAfter(baseStart)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }

        Long proposalId = ctx.getCourseProposalId();
        if (proposalId == null) {
            return;
        }
        List<Map<String, Object>> p = jdbc.queryForList(
                "SELECT base_reservation_id, recommended_store_id FROM course_proposal WHERE id = ?", proposalId);
        if (p.isEmpty()
                || ((Number) p.get(0).get("base_reservation_id")).longValue() != rootId
                || ((Number) p.get(0).get("recommended_store_id")).longValue() != ctx.getStoreId()) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        Instant deadline = baseDay.plusDays(1).atStartOfDay(SlotRules.SERVICE_ZONE).toInstant();
        if (ctx.getRequestedAt().isBefore(deadline)) {
            ctx.setSenderStoreId(baseStoreId); // 소개 후보
        } else {
            ctx.setCourseProposalId(null); // 마감 뒤: 코스로만 연결, 소개 아님
        }
    }
}

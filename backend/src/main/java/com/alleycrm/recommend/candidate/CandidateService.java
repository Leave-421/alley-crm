package com.alleycrm.recommend.candidate;

import com.alleycrm.reservation.request.SlotRules;
import com.alleycrm.store.StoreService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 추천 후보 걸러내기(E4, FR-CRS-01, 05-policy 「다음 방문 추천」 1단계).
 *
 * <p>기준 가게 권역의 참여 가게에서 다음을 뺀다.
 * <ul>
 *   <li>기준 가게 자신</li>
 *   <li>예약을 받지 못하는 가게: 지금 실제 영업 상태(C26 {@code effectiveStatuses})가 {@code open}이 아니거나 예약 받기가 꺼진 가게.
 *       휴업 일정이 시작된 가게 · 재개 지연 · 무기한 휴업 · 운영 중단은 빠지고, 직접 재개하면 다시 들어온다(E30 #496)</li>
 *   <li>예약 기준 추천이면 그 예약 날짜(서비스 시간대)가 휴업 · 운영 중단으로 막힌 가게(C26 {@code closedOn})</li>
 *   <li>손님이 같은 날 이미 예약한 가게(식별될 때만). 같은 날은 서비스 시간대로 기준 시각의 날짜다</li>
 * </ul>
 * 같은 업종 가게, 그날 빈 슬롯이 없는 가게, 쿠폰 행사 여부, 예약 가능 기간은 후보를 바꾸지 않는다(후보 ≠ 예약 가능 {@code reservable}).
 * 다른 날짜로 실제 예약할 때는 예약 가용성이 그 날짜를 다시 판단한다. 순위는 E5 · E6 · E7이 정한다.
 */
@Service
public class CandidateService {

    private static final String OPEN = "open";

    private final CandidateRepository candidates;
    private final StoreService stores;

    public CandidateService(CandidateRepository candidates, StoreService stores) {
        this.candidates = candidates;
        this.stores = stores;
    }

    /**
     * 일반 추천 후보(지금 기준 지도 추천). 가게 ID 오름차순, 중복 없음. {@code baseTime}은 같은 날 예약 제외의 날짜에만 쓴다.
     * 기준 가게가 없으면 빈 목록이다(기준 가게 검사는 부르는 쪽, 3.1).
     */
    @Transactional(readOnly = true)
    public List<Long> findCandidates(long baseStoreId, Instant baseTime, CandidateRequester requester) {
        return find(baseStoreId, baseTime, requester, false);
    }

    /**
     * 예약 기준 추천 후보(다음 코스 · 정식 제안 · 알림, 다가오는 예약이 있는 지도 추천). 일반 후보에서 기준 예약 날짜(서비스 시간대)에
     * 휴업 · 운영 중단으로 막힌 가게를 더 뺀다. 미래 휴업 예정 가게는 지금 영업 중이면 일반 후보지만, 기준 날짜가 그 기간이면 여기서 빠진다.
     */
    @Transactional(readOnly = true)
    public List<Long> findCandidatesForReservationDate(long baseStoreId, Instant baseTime, CandidateRequester requester) {
        return find(baseStoreId, baseTime, requester, true);
    }

    private List<Long> find(long baseStoreId, Instant baseTime, CandidateRequester requester, boolean byReservationDate) {
        LocalDate day = LocalDate.ofInstant(baseTime, SlotRules.SERVICE_ZONE);
        List<Long> bookable = operating(candidates.findBookableStoresInRegionOf(baseStoreId), byReservationDate ? day : null);
        if (bookable.isEmpty() || !requester.isIdentified()) {
            return bookable;
        }
        Set<Long> reservedThatDay = new HashSet<>(candidates.findStoresReservedBetween(
                requester.memberCustomerId(), requester.guestPhone(), startOfDayUtc(day), startOfDayUtc(day.plusDays(1))));
        return bookable.stream().filter(storeId -> !reservedThatDay.contains(storeId)).toList();
    }

    /** 지금 실제 영업 중인 가게만(일괄 조회 한 번), 날짜가 있으면 그날 막히지 않은 가게만(한 번 더). 순서는 그대로 */
    private List<Long> operating(List<Long> storeIds, LocalDate reservationDate) {
        if (storeIds.isEmpty()) {
            return storeIds;
        }
        Map<Long, String> statuses = stores.effectiveStatuses(storeIds);
        List<Long> open = storeIds.stream().filter(id -> OPEN.equals(statuses.get(id))).toList();
        if (reservationDate == null || open.isEmpty()) {
            return open;
        }
        Map<Long, Boolean> closed = stores.closedOn(open, reservationDate);
        return open.stream().filter(id -> Boolean.FALSE.equals(closed.get(id))).toList();
    }

    private static LocalDateTime startOfDayUtc(LocalDate day) {
        return LocalDateTime.ofInstant(day.atStartOfDay(SlotRules.SERVICE_ZONE).toInstant(), ZoneOffset.UTC);
    }
}

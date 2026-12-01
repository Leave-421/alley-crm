package com.alleycrm.recommend.record;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.recommend.domain.DayType;
import com.alleycrm.recommend.domain.TimeBand;
import com.alleycrm.recommend.visitor.VisitorService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탐색 기록과 정식 코스 제안의 저장(E3, CONTRACTS_API 3.3). 모두 탐색 기록이고 소개 판정 · 수락률에 쓰지 않는다.
 * 단, 정식 코스 제안은 수락률 분모다(3.1 「기록과 집계 기준」).
 *
 * <p>노출 · 제안은 E7이 추천 후보 검사와 재계산을 마친 값으로 부른다. 여기서는 저장과 중복 처리만 한다.
 * 한 요청의 가게들은 한 트랜잭션에 저장한다.
 */
@Service
public class ExplorationRecordService {

    private final ExplorationRecordRepository records;
    private final VisitorService visitorService;
    private final Clock clock;

    public ExplorationRecordService(ExplorationRecordRepository records, VisitorService visitorService, Clock clock) {
        this.records = records;
        this.visitorService = visitorService;
        this.clock = clock;
    }

    /** 가게 클릭 한 번(FR-CRS-07). 누를 때마다 1건. 손님에게 보이지 않는 가게면 404. */
    @Transactional
    public void recordStoreClick(long storeId) {
        if (!records.isVisibleStore(storeId)) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        records.insertStoreClick(visitorService.currentVisitorId(), storeId, now());
    }

    /**
     * 오늘의 코스 노출 · 클릭 한 번(FR-CRS-07 #4, 3.3 {@code POST /course-previews}). 탐색 기록이라 정식 코스 제안 ·
     * 소개 연결을 만들지 않는다. 손님에게 보이지 않는 가게가 하나라도 있으면 404이고 기록하지 않는다.
     */
    @Transactional
    public void recordCoursePreview(CoursePreviewType type, List<Long> storeIds, DayType dayType, TimeBand timeBand) {
        for (long storeId : storeIds) {
            if (!records.isVisibleStore(storeId)) {
                throw new ApiException(ErrorCode.NOT_FOUND);
            }
        }
        records.insertCoursePreview(visitorService.currentVisitorId(), type, storeIds, dayType, timeBand, now());
    }

    /**
     * 지도 추천 노출(3.1 {@code POST /recommendation-exposures}의 저장). (방문자, 표시 ID, 가게)가 이미 있으면
     * 새로 만들지 않고 처음 행의 ID를 돌려준다. 방문자는 이 요청의 브라우저(없으면 새로 발급).
     *
     * <p>저장은 가게 ID 오름차순(유일 키 순서)으로 한다. 화면 순서대로 넣으면, 같은 요청이 동시에 올 때 먼저 넣은 요청이 더 작은 키를
     * 넣으려는 삽입 의도 잠금과 뒤 요청들이 기다리는 다음 키 잠금이 서로를 기다려 교착이 난다(묶음 2 ~ 3곳, 순서가 오름차순이 아닐 때).
     * 모든 요청이 같은 순서로 잠그면 뒤 요청은 기다렸다가 처음 행을 받는다. 돌려주는 목록과 기록 값(순위 · 배지)은 요청 순서 그대로다.
     */
    @Transactional
    public List<RecordedExposure> recordExposures(UUID displayId, long baseStoreId, int page, List<ExposureItem> items) {
        long visitorId = visitorService.currentVisitorId();
        LocalDateTime shownAt = now();
        Map<Long, Long> ids = new HashMap<>();
        items.stream().sorted(Comparator.comparingLong(ExposureItem::storeId)).forEach(item ->
                ids.put(item.storeId(), records.insertExposureIfAbsent(visitorId, displayId, baseStoreId, item, page, shownAt)));
        return items.stream().map(item -> new RecordedExposure(item.storeId(), ids.get(item.storeId()))).toList();
    }

    /**
     * 정식 코스 제안(3.1 {@code POST /course-proposals}의 저장). (기준 예약, 가게)가 이미 있으면 새로 만들지 않고
     * 처음 행의 ID와 처음 표시 시각을 돌려준다. 저장 순서는 {@link #recordExposures}와 같은 이유로 가게 ID 오름차순이다.
     */
    @Transactional
    public List<RecordedProposal> recordProposals(long baseReservationId, List<Long> storeIds) {
        LocalDateTime shownAt = now();
        Map<Long, RecordedProposal> recorded = new HashMap<>();
        storeIds.stream().sorted().forEach(storeId ->
                recorded.put(storeId, records.insertProposalIfAbsent(baseReservationId, storeId, shownAt)));
        return storeIds.stream().map(recorded::get).toList();
    }

    /**
     * 추천 거절 · 리롤 기록(E8, CONTRACTS_API 3.11, FR-CRS-06). 노출이 하나라도 이 요청자의 것(이 브라우저의 방문자 또는
     * 이 회원에 이어진 방문자)이 아니면 404이고 아무것도 남기지 않는다. 같은 (노출, 종류)는 한 번만. 순위에는 쓰지 않는다.
     *
     * <p>같은 노출의 요청이 동시에 와도 한 번만 남도록 노출 행을 쓰기 잠금하고(여러 노출이면 ID 오름차순이라 보낸 순서가 달라도 교착이
     * 없다) 잠근 뒤에 기록이 있는지 본다. 잠금 전에 읽은 스냅샷이 아니라 앞 요청이 커밋한 기록을 봐야 해서 READ COMMITTED다.
     * (노출, 종류) 유일 제약은 없다(스키마 변경 없이 잠금으로 막음).
     *
     * @param customerId 로그인한 회원의 손님 ID, 익명 · 회원이 아니면 null
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recordFeedback(String type, List<Long> exposureIds, Long customerId) {
        Long browserVisitorId = visitorService.knownCurrentVisitorId().orElse(null);
        for (long exposureId : exposureIds) {
            if (records.findExposureOwnedBy(exposureId, browserVisitorId, customerId).isEmpty()) {
                throw new ApiException(ErrorCode.NOT_FOUND);
            }
        }
        exposureIds.stream().sorted().forEach(records::lockExposure);
        LocalDateTime at = now();
        for (long exposureId : exposureIds) {
            if (!records.feedbackExists(exposureId, type)) {
                records.insertFeedback(exposureId, type, at);
            }
        }
    }

    /** DB 칸이 DATETIME(6)이라 마이크로초까지만 쓴다. 값은 UTC. */
    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}

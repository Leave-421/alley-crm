package com.alleycrm.recommend.recommendation;

import com.alleycrm.config.AfterCommitTasks;
import com.alleycrm.reservation.request.ReservationRequestedEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 예약 신청이 커밋된 뒤 다음 가게 추천 알림을 계산한다(E8, CONTRACTS_API 3.11). 예약은 이미 저장됐으므로 계산이 실패해도
 * 예약 요청에는 영향이 없다. 실패는 여기서 잡지 않고 {@link AfterCommitTasks}로 넘겨, 일부만 저장된 추천을 롤백하고 ERROR 로그를 남긴다.
 */
@Component
class NextStoreRecommendationListener {

    private final RecommendationService recommendations;
    private final AfterCommitTasks tasks;

    NextStoreRecommendationListener(RecommendationService recommendations, AfterCommitTasks tasks) {
        this.recommendations = recommendations;
        this.tasks = tasks;
    }

    @TransactionalEventListener
    void onRequested(ReservationRequestedEvent event) {
        tasks.run("next-store-recommendation", event, () -> recommendations.announceNextStores(event.reservationId()));
    }
}

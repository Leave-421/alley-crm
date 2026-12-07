package com.alleycrm.notification;

import com.alleycrm.config.AfterCommitTasks;
import com.alleycrm.account.AccountService;
import com.alleycrm.recommend.NextStoreRecommendedEvent;
import com.alleycrm.reservation.CancelReason;
import com.alleycrm.reservation.ReservationNoticeReader;
import com.alleycrm.reservation.ReservationStatus;
import com.alleycrm.reservation.ReservationStatusChangedEvent;
import com.alleycrm.reservation.request.ReservationRequestedEvent;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 예약 이벤트 → 알림. 커밋 뒤에만 돈다(롤백된 신청에는 알림이 없다). 지연 입력 알림은 D14 DelayNoticeListener가 만든다.
 */
@Component
class ReservationNotificationListener {

    private final NotificationService notifications;
    private final AfterCommitTasks tasks;
    private final AccountService accountService;
    private final ReservationNoticeReader reservations;

    ReservationNotificationListener(NotificationService notifications, AccountService accountService,
                                    ReservationNoticeReader reservations, AfterCommitTasks tasks) {
        this.tasks = tasks;
        this.notifications = notifications;
        this.accountService = accountService;
        this.reservations = reservations;
    }

    /**
     * 새 예약(바로 확정, D28) → 그 가게 사장님 reservation_booked(FR-NTF-01 알림함 O-10 · SSE),
     * 예약한 손님 reservation_confirmed(FR-NTF-03 #1). 사장님 계정이 아직 없는 가게면 사장님 알림은 남기지 않는다.
     */
    @TransactionalEventListener
    void onRequested(ReservationRequestedEvent e) {
        tasks.runWithRetry("reservation-booked-notice", e, () -> {
            String id = String.valueOf(e.reservationId());
            notifyOwner(e.storeId(), NotificationType.RESERVATION_BOOKED, Map.of("reservationId", id));
            notifications.notifyReservationCustomer(e.reservationId(), e.customerId(), NotificationType.RESERVATION_CONFIRMED,
                    Map.of("reservationId", id));
        });
    }

    /**
     * 상태 변경 → 알림.
     * <ul>
     *   <li>손님 예약 변경(D8 · D28, 바로 반영) → 사장님 reservation_changed</li>
     *   <li>옛 신청 전환으로 확정 → 손님 reservation_confirmed</li>
     *   <li>가게 측 취소(store_rejected) → 손님 reservation_canceled. 사장님이 적은 사유({@code cancelNote}, 없으면 null)와
     *       그대로 남는 다음 코스 예약 ID를 함께 준다(FR-NTF-03 #2). 휴업 취소 구분({@code cancelDetail})과 가게 ID · 이름도 준다(#586). 자동 취소 → 손님 reservation_canceled</li>
     *   <li>손님이 스스로 취소 → 사장님 reservation_canceled(FR-NTF-01 #2). 손님 본인에게는 남기지 않는다</li>
     * </ul>
     * 방문 처리는 남기지 않는다(방문 금액 알림은 D21).
     */
    @TransactionalEventListener
    void onStatusChanged(ReservationStatusChangedEvent e) {
        tasks.runWithRetry("reservation-status-notice", e, () -> {
            String id = String.valueOf(e.reservationId());
            if (ReservationStatusChangedEvent.CHANGED.equals(e.change())) {
                notifyOwner(e.storeId(), NotificationType.RESERVATION_CHANGED, Map.of("reservationId", id));
                return;
            }
            if (ReservationStatus.CONFIRMED.equals(e.toStatus())) {
                notifyCustomer(e, NotificationType.RESERVATION_CONFIRMED, Map.of("reservationId", id));
            } else if (ReservationStatus.CANCELED.equals(e.toStatus())) {
                if (CancelReason.STORE_REJECTED.equals(e.cancelReason())) {
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("reservationId", id);
                    payload.put("cancelNote", reservations.cancelNote(e.reservationId()));
                    payload.put("nextCourseReservationIds", reservations.liveNextCourseIds(e.reservationId()));
                    // 휴업 취소 구분 · 가게 이름(#586). 휴업 취소면 cancelDetail = "closure", 그 밖은 null
                    ReservationNoticeReader.CancelNotice notice = reservations.cancelNotice(e.reservationId());
                    payload.put("cancelDetail", notice.cancelDetail());
                    payload.put("storeId", notice.storeId());
                    payload.put("storeName", notice.storeName());
                    notifyCustomer(e, NotificationType.RESERVATION_CANCELED, payload);
                } else if (CancelReason.AUTO_CANCELED.equals(e.cancelReason())) {
                    notifyCustomer(e, NotificationType.RESERVATION_CANCELED, Map.of("reservationId", id));
                } else if (CancelReason.CUSTOMER_CANCELED.equals(e.cancelReason())) {
                    notifyOwner(e.storeId(), NotificationType.RESERVATION_CANCELED, Map.of("reservationId", id));
                }
            }
        });
    }

    /** 예약 뒤 다음 가게 추천 후보가 있음(E8) → 그 예약의 손님(회원 계정 · 비회원 예약)에게(FR-CRS-02, 3.11 N-1) */
    @TransactionalEventListener
    void onNextStoreRecommended(NextStoreRecommendedEvent e) {
        tasks.runWithRetry("next-store-notice", e, () -> {
            notifications.notifyReservationCustomer(e.reservationId(), e.customerId(), NotificationType.NEXT_STORE_RECOMMENDED,
                    Map.of("reservationId", String.valueOf(e.reservationId()), "baseStoreId", String.valueOf(e.storeId())));
        });
    }

    /** 사장님 계정이 아직 없는 가게면 남기지 않는다 */
    private void notifyOwner(long storeId, String type, Map<String, Object> payload) {
        accountService.findOwnerAccountId(storeId).ifPresent(ownerId -> notifications.notifyAccount(ownerId, type, payload));
    }

    private void notifyCustomer(ReservationStatusChangedEvent e, String type, Map<String, Object> payload) {
        notifications.notifyReservationCustomer(e.reservationId(), e.customerId(), type, payload);
    }
}

package com.alleycrm.notification;

import com.alleycrm.config.AfterCommitTasks;
import com.alleycrm.account.AccountService;
import com.alleycrm.visitreport.VisitReportOwnerCheckRequestedEvent;
import com.alleycrm.visitreport.VisitReportUpdatedEvent;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 방문 신고 알림(FR-STL-08, 커밋 뒤에만 돈다): 상인회 확인 요청 → 그 가게 사장님(visit_report_check_requested),
 * 판정 · 조치 완료 → 신고한 회원(visit_report_updated, C24). 수수료는 넣지 않는다.
 */
@Component
class VisitReportNotificationListener {

    private final NotificationService notifications;
    private final AfterCommitTasks tasks;
    private final AccountService accountService;

    VisitReportNotificationListener(NotificationService notifications, AccountService accountService, AfterCommitTasks tasks) {
        this.tasks = tasks;
        this.notifications = notifications;
        this.accountService = accountService;
    }


    @TransactionalEventListener
    void onOwnerCheckRequested(VisitReportOwnerCheckRequestedEvent e) {
        tasks.runWithRetry("visit-report-check-notice", e, () -> {
            accountService.findOwnerAccountId(e.storeId()).ifPresent(ownerId ->
                    notifications.notifyAccount(ownerId, NotificationType.VISIT_REPORT_CHECK_REQUESTED, Map.of(
                            "visitReportId", String.valueOf(e.visitReportId()),
                            "reservationId", String.valueOf(e.reservationId()))));
        });
    }


    @TransactionalEventListener
    void onUpdated(VisitReportUpdatedEvent e) {
        tasks.runWithRetry("visit-report-updated-notice", e, () -> {
            notifications.notifyReservationCustomer(e.reservationId(), e.customerId(), NotificationType.VISIT_REPORT_UPDATED,
                    Map.of("visitReportId", String.valueOf(e.visitReportId()), "reservationId", String.valueOf(e.reservationId()),
                            "status", e.status(), "result", e.result()));
        });
    }
}

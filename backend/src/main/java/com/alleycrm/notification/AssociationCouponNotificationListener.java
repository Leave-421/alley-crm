package com.alleycrm.notification;

import com.alleycrm.config.AfterCommitTasks;
import com.alleycrm.coupon.AssociationCouponOpenedEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListener;

/** 상인회 쿠폰 행사 → 회원 계정 전부(FR-CPN-13, CONTRACTS_API 3.9 U-1). 비회원 예약에는 만들지 않는다. 커밋 뒤에만 돈다. */
@Component
class AssociationCouponNotificationListener {

    private final NotificationService notifications;
    private final AfterCommitTasks tasks;

    AssociationCouponNotificationListener(NotificationService notifications, AfterCommitTasks tasks) {
        this.tasks = tasks;
        this.notifications = notifications;
    }

    @TransactionalEventListener
    void onOpened(AssociationCouponOpenedEvent e) {
        // MySQL에서 INSERT SELECT의 account 조회에 공유 잠금이 걸리지 않도록 이 작업만 READ COMMITTED로 실행한다.
        tasks.run("association-coupon-opened", e, TransactionDefinition.ISOLATION_READ_COMMITTED,
                () -> notifications.notifyAssociationCouponOpened(e.eventId()));
    }
}

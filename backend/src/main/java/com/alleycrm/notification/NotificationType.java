package com.alleycrm.notification;

/** 알림 종류 · 받는 쪽 값. CONTRACTS.md 「3」 `notification.type` · `notification.recipientType`과 같아야 한다. */
public final class NotificationType {

    /** 사장님: 새 예약이 바로 확정됨(D28) */
    public static final String RESERVATION_BOOKED = "reservation_booked";
    /** 손님: 예약 확정(새 예약 · 옛 신청 전환) */
    public static final String RESERVATION_CONFIRMED = "reservation_confirmed";
    /** 사장님: 손님 취소 · 손님: 가게 측 취소 · 자동 취소 */
    public static final String RESERVATION_CANCELED = "reservation_canceled";
    /** 사장님: 손님이 예약을 바꿈(D28, 바로 반영) */
    public static final String RESERVATION_CHANGED = "reservation_changed";
    public static final String REMINDER = "reminder";
    public static final String DELAY_REPORTED = "delay_reported";
    public static final String NEXT_STORE_RECOMMENDED = "next_store_recommended";
    public static final String COUPON_STATUS = "coupon_status";
    public static final String STORE_JOIN_RESULT = "store_join_result";
    public static final String VISIT_AMOUNT_RECORDED = "visit_amount_recorded";
    public static final String ASSOCIATION_COUPON_OPENED = "association_coupon_opened";
    public static final String VISIT_REPORT_CHECK_REQUESTED = "visit_report_check_requested";
    /** 회원: 내 신고가 판정됨 · 조치가 끝남(C24, 11-30 ④) */
    public static final String VISIT_REPORT_UPDATED = "visit_report_updated";

    static final String RECIPIENT_ACCOUNT = "account";
    static final String RECIPIENT_GUEST_RESERVATION = "guest_reservation";

    private NotificationType() {
    }
}

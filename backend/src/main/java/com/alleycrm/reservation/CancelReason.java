package com.alleycrm.reservation;

/** 취소 사유. CONTRACTS.md 「3」 `reservation.cancelReason`과 같아야 한다. */
public final class CancelReason {

    public static final String CUSTOMER_CANCELED = "customer_canceled";
    /** 가게 측 취소: 사장님 확정 취소(D28) · 휴업 중 자동 취소 · 옛 신청 전환 때 자리 없음(옛 사장님 거절 · 자동 거절 행도 이 값) */
    public static final String STORE_REJECTED = "store_rejected";
    /** 확정 예약이 예약일 다음 날까지 방문 처리 · 취소 없음(FR-RSV-02) */
    public static final String AUTO_CANCELED = "auto_canceled";

    private CancelReason() {
    }
}

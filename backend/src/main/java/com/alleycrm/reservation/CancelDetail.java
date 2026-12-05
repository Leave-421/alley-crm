package com.alleycrm.reservation;

/**
 * 취소 상세(D30 #491, 12-04 최종 계약 1-4). CONTRACTS_API 「예약 응답 Reservation」 {@code cancelDetail}과 같아야 한다.
 * 취소 사유({@link CancelReason})를 더 나눌 때만 값이 있고, 그 밖의 취소는 null이다.
 */
public final class CancelDetail {

    /** 휴업으로 인한 가게 측 취소(store_rejected): 휴업 확정 · 연장 · 시작 전 변경 · 휴업 중 자동 취소 */
    public static final String CLOSURE = "closure";

    private CancelDetail() {
    }
}

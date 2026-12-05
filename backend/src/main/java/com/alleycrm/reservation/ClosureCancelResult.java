package com.alleycrm.reservation;

import java.util.List;

/**
 * 휴업 취소를 이번 호출에서 실제로 처리한 결과(D30 #491, 12-04 최종 계약 1-5 PUT {@code canceledCount} · {@code totalRefund}).
 * 이미 취소 · 방문 · 시작한 예약은 건너뛰어 세지 않는다.
 *
 * @param reservationIds 취소한 예약 ID(오름차순)
 * @param totalRefund 실제로 돌려준 예약금 합(원)
 */
public record ClosureCancelResult(List<Long> reservationIds, long totalRefund) {

    public int canceledCount() {
        return reservationIds.size();
    }
}

package com.alleycrm.reservation;

import java.time.Instant;

/**
 * 휴업으로 취소될 확정 예약 한 건(D30 #491, 12-04 최종 계약 1-5 preview {@code targets}). C26 휴업 API가 미리보기 · 대상 버전
 * 계산에 쓴다. {@code refundAmount}는 지금 취소하면 돌려줄 예상 금액(남은 예약금 전액)이다. 이름은 사장님 예약 목록과 같은 마스킹.
 */
public record ClosureTarget(
        long reservationId,
        String reservationNo,
        Instant startAt,
        int partySize,
        String maskedName,
        int depositAmount,
        long refundAmount) {
}

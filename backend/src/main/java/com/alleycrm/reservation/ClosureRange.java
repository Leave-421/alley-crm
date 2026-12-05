package com.alleycrm.reservation;

import java.time.LocalDate;

/**
 * 휴업 취소 대상을 찾는 날짜 범위 하나(KST, 양 끝 포함). C26 휴업 PUT은 최초 · 연장 · 시작 전 변경에서 <b>새로</b> 포함되는 범위만
 * 넘기며, 앞뒤로 함께 넓히면 두 범위가 된다(12-04 최종 계약 4장 「취소 대상 조회」).
 *
 * @param startDate 시작일(그날 00:00부터 포함)
 * @param endDate 끝 날짜(그날 포함, 다음 날 00:00 배타). null이면 끝 없음(무기한)
 */
public record ClosureRange(LocalDate startDate, LocalDate endDate) {

    public ClosureRange {
        if (startDate == null || (endDate != null && endDate.isBefore(startDate))) {
            throw new IllegalArgumentException("휴업 범위가 올바르지 않다: " + startDate + " ~ " + endDate);
        }
    }
}

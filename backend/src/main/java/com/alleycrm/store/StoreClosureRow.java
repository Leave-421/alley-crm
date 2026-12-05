package com.alleycrm.store;

import java.time.LocalDate;

/**
 * 가게 행 하나의 영업 상태 · 휴업 일정 · 날짜 접수 재료(C26 #490). 가게 응답 · 휴업 API가 한 번 읽어 여러 값을 같은 기준으로 계산한다.
 *
 * @param closureVersion 휴업 일정 · 공지 · 영업 상태 변경 횟수(대상 버전 계산 재료)
 */
record StoreClosureRow(long id, String joinStatus, String businessStatus, boolean reservationEnabled, int bookingWindowDays,
        LocalDate startDate, LocalDate expectedEndDate, String notice, int closureVersion) {

    StoreClosureState state() {
        return new StoreClosureState(businessStatus, startDate, expectedEndDate);
    }

    StoreDayRule.Facts facts() {
        return new StoreDayRule.Facts(joinStatus, businessStatus, reservationEnabled, bookingWindowDays, startDate, expectedEndDate);
    }

    /** 오늘 실제 영업 상태 */
    String status(LocalDate today) {
        return state().status(today);
    }

    /** 계약 1-1 {@code closure}. 일정이 없거나 운영 중단이면 null */
    ClosureResponse closure(LocalDate today) {
        String phase = state().phase(today);
        return phase == null ? null
                : new ClosureResponse(phase, startDate.toString(), expectedEndDate == null ? null : expectedEndDate.toString(), notice);
    }

    /** 계약 1-2 {@code reservable}: 예약 가능 기간 안에 새 예약을 받는 날이 하루라도 있는지 */
    boolean reservable(LocalDate today) {
        return StoreDayRule.reservable(facts(), today);
    }

    /** 계약 1-1 {@code closure} 객체. 날짜는 KST {@code YYYY-MM-DD} */
    record ClosureResponse(String phase, String startDate, String expectedEndDate, String notice) {
    }
}

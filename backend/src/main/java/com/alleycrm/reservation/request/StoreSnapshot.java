package com.alleycrm.reservation.request;

import com.alleycrm.store.StoreDayRule;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * 신청을 처리하는 동안 읽은 가게 설정(예약 가능 확인 단계가 채움). 다른 단계는 읽기만 한다.
 *
 * @param closureStartDate 휴업 시작일(KST, 포함, C26). 일정이 없으면 null
 * @param closureExpectedEndDate 휴업 종료 예정일(KST, 포함). 무기한이면 null
 */
public record StoreSnapshot(
        long id,
        long regionId,
        String joinStatus,
        String businessStatus,
        boolean reservationEnabled,
        LocalTime openTime,
        LocalTime closeTime,
        String closedDays,
        int slotMinutes,
        int capacityPerSlot,
        int bookingWindowDays,
        int depositPerPerson,
        Integer maxPartySize,
        LocalDate closureStartDate,
        LocalDate closureExpectedEndDate) {

    /** 예약 가능 기간 최대 일수(D30 #491, 12-04 최종 계약 1-8). 설정 검증 · DB CHECK와 같은 값 */
    public static final int MAX_BOOKING_WINDOW_DAYS = 7;

    /**
     * 그 날짜(운영 시간대)가 예약 가능 기간 안인지: 오늘 포함 {@code bookingWindowDays}일, 즉 오늘 ~ 오늘 + (N − 1)일(양 끝 포함).
     * 판단은 {@link StoreDayRule#withinBookingWindow} 하나다. 가입 · 예약 받기 · 휴업은 {@link StoreSlotReader#acceptsOn}이 따로 본다.
     */
    public boolean withinBookingWindow(LocalDate today, LocalDate day) {
        return StoreDayRule.withinBookingWindow(bookingWindowDays, today, day);
    }

    /** 날짜 접수 공통 판단({@link StoreDayRule})의 재료 */
    StoreDayRule.Facts dayFacts() {
        return new StoreDayRule.Facts(joinStatus, businessStatus, reservationEnabled, bookingWindowDays,
                closureStartDate, closureExpectedEndDate);
    }
}

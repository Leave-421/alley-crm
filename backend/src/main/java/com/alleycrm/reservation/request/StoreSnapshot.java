package com.alleycrm.reservation.request;

import java.time.LocalDate;
import java.time.LocalTime;

/** 신청을 처리하는 동안 읽은 가게 설정(예약 가능 확인 단계가 채움). 다른 단계는 읽기만 한다. */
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
        Integer maxPartySize) {

    /** 예약 가능 기간 최대 일수(D30 #491, 12-04 최종 계약 1-8). 설정 검증 · DB CHECK와 같은 값 */
    public static final int MAX_BOOKING_WINDOW_DAYS = 7;

    /**
     * 그 날짜(운영 시간대)가 예약 가능 기간 안인지: 오늘 포함 {@code bookingWindowDays}일, 즉 오늘 ~ 오늘 + (N − 1)일(양 끝 포함).
     * 신규 예약 · 예약 변경 · 슬롯 조회가 같은 판단을 쓴다. 영업 상태 · 휴업 · 예약 받기는 {@link StoreSlotReader#acceptsOn}이 따로 본다.
     */
    public boolean withinBookingWindow(LocalDate today, LocalDate day) {
        return !day.isBefore(today) && !day.isAfter(today.plusDays(bookingWindowDays - 1L));
    }
}

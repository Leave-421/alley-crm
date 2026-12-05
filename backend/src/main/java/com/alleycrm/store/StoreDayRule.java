package com.alleycrm.store;

import java.time.LocalDate;

/**
 * 그 날짜(KST)에 새 예약 · 예약 변경을 받는지 정하는 하나뿐인 판단(C26 #490 · D30 #491, 12-04 최종 계약 1-2 · 1-3 · 4장 「날짜 판단 공통화」).
 * 예약 신청(단계 30) · 예약 변경 · {@code available-slots}의 {@code acceptingReservations} · 가게 응답 {@code reservable}이 모두 이것을 쓴다.
 * <ul>
 *   <li>가입: 승인된 가게만(탈퇴 신청 중은 새 예약을 받지 않는다, D25)</li>
 *   <li>예약 받기: 켜져 있어야 한다</li>
 *   <li>휴업 · 운영 중단: {@link StoreClosureState#closedOn} — 운영 중단은 모든 날, 휴업은 시작일 ~ 종료 예정일(양 끝 포함),
 *       무기한 · 재개 지연(overdue)은 시작일 뒤 모든 날</li>
 *   <li>예약 가능 기간: 오늘 포함 N일(오늘 ~ 오늘 + N − 1일). 예약 변경의 같은 날 시각 · 인원 변경은 기간을 보지 않으므로
 *       {@link #acceptsOn}(기간 제외)과 {@link #withinBookingWindow}를 따로 둔다</li>
 * </ul>
 * 영업시간 · 휴무 요일 · 슬롯 정원은 보지 않는다. 휴무 요일에는 슬롯이 비고(화면은 휴무일 안내), 접수 판단은 그대로다(계약 13장 「날짜 단위 판단에
 * 휴무일을 넣는지」 — 1-3의 "slots: [] 면 휴무일 안내"와 맞춰 넣지 않는다). 그래서 {@code reservable}은 빈 슬롯을 보장하지 않는다.
 */
public final class StoreDayRule {

    private StoreDayRule() {
    }

    /**
     * 판단 재료: 가게 행 하나에서 읽은 값.
     *
     * @param businessStatus 저장된 영업 상태(실제 상태는 일정과 함께 판정)
     * @param closureStartDate 휴업 시작일(KST, 포함). 없으면 null
     * @param closureExpectedEndDate 휴업 종료 예정일(KST, 포함). 무기한이면 null
     */
    public record Facts(String joinStatus, String businessStatus, boolean reservationEnabled, int bookingWindowDays,
            LocalDate closureStartDate, LocalDate closureExpectedEndDate) {

        StoreClosureState closure() {
            return new StoreClosureState(businessStatus, closureStartDate, closureExpectedEndDate);
        }
    }

    /** 그 날짜에 접수하는지(예약 가능 기간 제외). 가입 · 예약 받기 · 휴업 · 운영 중단을 본다 */
    public static boolean acceptsOn(Facts store, LocalDate today, LocalDate day) {
        return StoreJoinStatus.APPROVED.equals(store.joinStatus()) && store.reservationEnabled()
                && !store.closure().closedOn(day, today);
    }

    /** 오늘 포함 N일 안인지: 오늘 ~ 오늘 + (N − 1)일, 양 끝 포함 */
    public static boolean withinBookingWindow(int bookingWindowDays, LocalDate today, LocalDate day) {
        return !day.isBefore(today) && !day.isAfter(today.plusDays(bookingWindowDays - 1L));
    }

    /** 새 예약을 그 날짜에 받는지: {@link #acceptsOn} + 예약 가능 기간. {@code available-slots}의 {@code acceptingReservations} */
    public static boolean acceptsNewOn(Facts store, LocalDate today, LocalDate day) {
        return withinBookingWindow(store.bookingWindowDays(), today, day) && acceptsOn(store, today, day);
    }

    /** 예약 가능 기간 안에 새 예약을 받는 날이 하루라도 있는지(가게 응답 {@code reservable}, 계약 1-2) */
    public static boolean reservable(Facts store, LocalDate today) {
        for (int i = 0; i < store.bookingWindowDays(); i++) {
            if (acceptsNewOn(store, today, today.plusDays(i))) {
                return true;
            }
        }
        return false;
    }
}

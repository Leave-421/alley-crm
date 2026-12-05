package com.alleycrm.store;

import java.time.LocalDate;

/**
 * 가게 한 곳의 영업 상태 판정 재료(C26 #490, 12-04 최종 계약 4장). DB 한 행에서 읽고 판정은 여기서만 한다.
 * <ul>
 *   <li>{@code businessStatus}: 사장님이 직접 바꾼 값. {@code closed}(운영 중단)와 진행 중 {@code paused}는 여기에 바로 남는다</li>
 *   <li>{@code startDate} · {@code expectedEndDate}: 걸려 있는 휴업 일정(KST 날짜, 양 끝 포함). 미래 휴업은 시작일이 되면
 *       스케줄러 없이 이 날짜로 휴업이 된다. 직접 재개하면 일정이 비워진다</li>
 * </ul>
 */
record StoreClosureState(String businessStatus, LocalDate startDate, LocalDate expectedEndDate) {

    static final String OPEN = "open";
    static final String PAUSED = "paused";
    static final String CLOSED = "closed";
    static final String SCHEDULED = "scheduled";
    static final String ACTIVE = "active";
    static final String OVERDUE = "overdue";

    /** 오늘(KST) 실제 상태. closed &gt; paused &gt; open 순으로 본다 */
    String status(LocalDate today) {
        if (CLOSED.equals(businessStatus)) return CLOSED;
        if (PAUSED.equals(businessStatus)) return PAUSED;
        if (startDate != null && !today.isBefore(startDate)) return PAUSED;
        return OPEN;
    }

    /**
     * 휴업 단계(12-04 계약 1-1): {@code scheduled} 시작 전 · {@code active} 휴업 중 · {@code overdue} 종료 예정일이 지났지만 직접
     * 재개하지 않음(종료 예정일 다음 날 KST 00:00부터). 일정이 없거나 운영 중단이면 null(응답의 {@code closure: null}).
     */
    String phase(LocalDate today) {
        if (CLOSED.equals(businessStatus) || startDate == null) return null;
        if (today.isBefore(startDate)) return SCHEDULED;
        if (expectedEndDate != null && today.isAfter(expectedEndDate)) return OVERDUE;
        return ACTIVE;
    }

    /**
     * 그 날짜(KST)가 휴업 · 운영 중단으로 막힌 날인지. 오늘 이후 날짜의 신규 접수 판단용이다(지난 예약 당시 판정에 쓰지 않는다).
     * 운영 중단이면 모든 날, 휴업이면 시작일부터 종료 예정일까지(포함). 종료 예정일이 지났는데 재개하지 않았거나(overdue)
     * 무기한이면 시작일 뒤 모든 날. 영업시간 · 휴무 요일 · 예약 받기 · 예약 가능 기간은 보지 않는다.
     */
    boolean closedOn(LocalDate date, LocalDate today) {
        if (CLOSED.equals(businessStatus)) return true;
        if (startDate == null) return PAUSED.equals(businessStatus); // 일정 없이 휴업인 기존 행: 무기한으로 본다
        if (date.isBefore(startDate)) return false;
        if (expectedEndDate == null || today.isAfter(expectedEndDate)) return true;
        return !date.isAfter(expectedEndDate);
    }
}

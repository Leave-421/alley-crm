package com.alleycrm.store;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;

/**
 * 계약 `Store`. ID는 문자열, 시각은 HH:mm, 실제 좌표는 검증된 경우만.
 * {@code businessStatus}는 서버 Clock 기준 실제 상태, {@code closure}는 휴업 일정(없거나 운영 중단이면 null),
 * {@code reservable}은 예약 가능 기간 안에 접수하는 날이 하루라도 있는지다(C26 #490, 12-04 최종 계약 1-1 · 1-2).
 */
record StoreResponse(String id, String regionId, String name, String category, String alley,
        BigDecimal mapX, BigDecimal mapY, BigDecimal realLat, BigDecimal realLng, String address,
        String openTime, String closeTime, List<String> closedDays,
        String businessStatus, boolean reservationEnabled, boolean reservable, StoreClosureRow.ClosureResponse closure,
        String joinStatus) {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    /** 영업 상태 · 예약 받기 · 휴업은 같은 시점에 읽은 가게 행({@code row})으로 계산한다 */
    static StoreResponse of(Store s, StoreClosureRow row, LocalDate today) {
        return new StoreResponse(String.valueOf(s.getId()), String.valueOf(s.getRegionId()), s.getName(),
                s.getCategory(), s.getAlley(), s.getMapX(), s.getMapY(),
                s.isRealVerified() ? s.getRealLat() : null, s.isRealVerified() ? s.getRealLng() : null,
                s.getAddress(), hhmm(s.getOpenTime()), hhmm(s.getCloseTime()), closedDays(s.getClosedDays()),
                row.status(today), row.reservationEnabled(), row.reservable(today), row.closure(today), s.getJoinStatus());
    }

    static String hhmm(LocalTime t) {
        return t == null ? null : t.format(HH_MM);
    }

    static List<String> closedDays(String value) {
        return value.isEmpty() ? List.of() : Arrays.asList(value.split(","));
    }
}

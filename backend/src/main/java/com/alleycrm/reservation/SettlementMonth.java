package com.alleycrm.reservation;

import com.alleycrm.common.time.ServiceTime;

import java.time.Instant;

/**
 * 예약의 귀속 월(12-01 결정). 수수료가 있으면 수수료 정산 월, 늦은 방문 · 미방문이면 예약 시작 월,
 * 그 밖의 방문은 방문 처리 월. 수수료 정산 월은 방문 처리 때 같은 규칙으로 정해지므로 reservation.settlement_month와 같다.
 * 신고 접수 · 신고 목록 · 정산 확정 차단 · 금액 정정 · 늦은 방문 · 최종 탈퇴가 모두 이 값을 쓴다.
 */
public final class SettlementMonth {

    /** 예약 테이블 별칭이 {@code r}인 SELECT 안에 넣는 식(YYYY-MM) */
    public static final String SQL =
            "COALESCE(r.settlement_month, DATE_FORMAT(DATE_ADD(r.start_at, INTERVAL 9 HOUR), '%Y-%m'))";

    private SettlementMonth() {
    }

    /** 저장된 귀속 월이 없으면(방문 전 · 미방문) 예약 시작 월 */
    public static String of(String stored, Instant startAt) {
        return stored != null ? stored : ServiceTime.month(startAt);
    }

    public static String of(Reservation r) {
        return of(r.getSettlementMonth(), r.getStartAt());
    }
}

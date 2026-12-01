package com.alleycrm.reservation;

/**
 * 예약의 '지금 방문 금액'. 금액 정정(D22 · D25)이 있으면 가장 최근 정정 금액, 없으면 방문 처리 때 넣은 금액.
 * 원래 금액(reservation.visit_amount)과 정정 기록은 고치지 않고 읽을 때만 이 값을 쓴다.
 */
public final class CurrentVisitAmount {

    /** 예약 테이블 별칭이 {@code r}인 SELECT 안에 넣는 식 */
    public static final String SQL = """
            COALESCE((SELECT c.corrected_amount FROM visit_amount_correction c
                      WHERE c.reservation_id = r.id ORDER BY c.id DESC LIMIT 1), r.visit_amount)""";

    private CurrentVisitAmount() {
    }
}

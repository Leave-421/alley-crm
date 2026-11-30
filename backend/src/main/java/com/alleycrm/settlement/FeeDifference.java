package com.alleycrm.settlement;

/**
 * 금액 정정 수수료 차액(visit_amount_correction.fee_difference) 집계 SQL.
 * 월 수수료 = referral_fee.fee_amount + 차액 합계. 상인회 월 정산 · 사장님 소개 수수료 · 달별 수수료 조회가 같은 값을 쓴다.
 */
public final class FeeDifference {

    /** 예약별 차액 합계 파생 테이블. {@code LEFT JOIN ... d ON d.reservation_id = f.reservation_id}, 값은 {@code d.diff} */
    public static final String BY_RESERVATION =
            "(SELECT reservation_id, SUM(fee_difference) AS diff FROM visit_amount_correction GROUP BY reservation_id)";

    private FeeDifference() {
    }
}

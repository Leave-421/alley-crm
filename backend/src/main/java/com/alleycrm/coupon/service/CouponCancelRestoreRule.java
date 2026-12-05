package com.alleycrm.coupon.service;

import com.alleycrm.reservation.CancelReason;
import com.alleycrm.reservation.ReservationStatus;

/**
 * 예약이 취소될 때 그 예약에 적용된 쿠폰을 같은 쿠폰으로 되돌릴 후보인지(E28 #492, 12-04 최종 계약 6장 「취소 사유별 상태」).
 *
 * <ul>
 *   <li>손님 취소({@code customer_canceled}) → 후보</li>
 *   <li>가게 측 취소({@code store_rejected}): 사장님 확정 취소 · 휴업 취소(D30 {@code cancelDetail = closure}) · 휴업 중 자동 취소 ·
 *       운영 중단 중 자동 취소 · 옛 신청 전환 때 자리 없음 → 후보. 손님 잘못이 아니므로 쓸 수 있으면 돌려준다.</li>
 *   <li>일반 미방문 자동 취소({@code auto_canceled}) → 후보 아님. 쿠폰은 '적용 취소' · 예약 연결을 유지해 늦은 방문 처리가 되살린다.</li>
 *   <li>취소가 아닌 예약(방문 처리 등) · 알 수 없는 사유 → 후보 아님</li>
 * </ul>
 *
 * 후보여도 실제로 되돌릴지는 되돌리는 쪽이 쿠폰을 잠근 뒤 다시 판단한다: 기한이 지났거나(지금 ≥ expiresAt) 대상 가게가 운영 중단 ·
 * 탈퇴했으면 '적용 취소'로 둔다(E32 #534 {@code releaseForReuse}의 결과 EXPIRED · STORE_NOT_OPERATING).
 *
 * <p>취소 공통 순서({@code ReservationStateService.cancelAndReturnBudget}, D30 #491)가 기금 보정
 * ({@code FundBudgetService.returnCountedOnCancel}) 다음, 같은 트랜잭션에서 이 판단이 참일 때만 {@code releaseForReuse}를 부른다.
 * 취소 경로는 가게 행을 먼저 잠그므로 대상 가게의 운영 중단 · 탈퇴 판단이 운영 중단 일괄 적용 취소와 엇갈리지 않는다.
 */
public final class CouponCancelRestoreRule {

    private CouponCancelRestoreRule() {
    }

    /**
     * @param reservationStatus 취소를 반영한 뒤의 예약 상태({@code reservation.status})
     * @param cancelReason 취소 사유({@code reservation.cancel_reason}, 취소가 아니면 null)
     */
    public static boolean isRestoreCandidate(String reservationStatus, String cancelReason) {
        if (!ReservationStatus.CANCELED.equals(reservationStatus)) {
            return false;
        }
        return CancelReason.CUSTOMER_CANCELED.equals(cancelReason) || CancelReason.STORE_REJECTED.equals(cancelReason);
    }
}

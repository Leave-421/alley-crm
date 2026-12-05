package com.alleycrm.reservation;

import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.util.List;
import java.util.Map;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 예약금 환불(D10). 상태를 바꾼 트랜잭션 안에서 처리해, 환불이 실패하면 상태 변경도 되돌아간다.
 * <ul>
 *   <li>가게 측 취소(store_rejected: 사장님 확정 취소 · 휴업 취소 · 휴업 · 운영 중단 중 자동 취소 · 옛 신청 전환 때 자리 없음):
 *       남은 예약금 100% 환불(FR-RSV-03 #2 · #3, 11-30 결정 #329 ②). 실제로 돌려준 금액을 예약의 refund_amount에 남긴다
 *       (돌려줄 돈이 없으면 0, D30 #491 · 12-04 최종 계약 1-4)</li>
 *   <li>일반 자동 취소(auto_canceled): 환불 없음(FR-RSV-02 #1), refund_amount는 null 그대로</li>
 *   <li>손님 취소(customer_canceled): 취소 때 정한 refund_amount만큼(D6, FR-RSV-06)</li>
 * </ul>
 * 낸 예약금이 없거나 이미 환불했으면 돈은 움직이지 않는다.
 */
@Component
class DepositRefundListener {

    private final WalletService wallets;
    private final JdbcTemplate jdbc;
    private final DepositBalance deposits;
    private final ReservationRepository reservations;

    DepositRefundListener(WalletService wallets, JdbcTemplate jdbc, DepositBalance deposits, ReservationRepository reservations) {
        this.wallets = wallets;
        this.jdbc = jdbc;
        this.deposits = deposits;
        this.reservations = reservations;
    }

    @EventListener
    void on(ReservationStatusChangedEvent e) {
        if (!ReservationStatus.CANCELED.equals(e.toStatus())) {
            return;
        }
        if (CancelReason.STORE_REJECTED.equals(e.cancelReason())) {
            long refunded = refund(e.reservationId(), e.customerId(), Long.MAX_VALUE);
            // 상태를 바꾼 쪽이 쥔 같은 영속 객체에 남긴다(JDBC로 쓰면 그 객체가 나중에 flush될 때 null로 덮인다)
            reservations.findById(e.reservationId()).ifPresent(r -> r.recordStoreRefund(refunded));
        } else if (CancelReason.CUSTOMER_CANCELED.equals(e.cancelReason())) {
            // 손님 취소(D6): 취소할 때 정한 금액만큼(FR-RSV-06)
            Integer amount = jdbc.queryForObject("SELECT refund_amount FROM reservation WHERE id = ?", Integer.class, e.reservationId());
            refund(e.reservationId(), e.customerId(), amount == null ? 0 : amount);
        }
    }

    /** 남은 예약금에서 max까지 돌려주고 돌려준 금액을 돌려준다. 두 번 불려도 한 번만 돌려준다(두 번째는 0) */
    private long refund(long reservationId, long customerId, long max) {
        long refund = Math.min(deposits.remainingForRefund(reservationId), max);
        if (refund <= 0) {
            return 0;
        }
        List<Map<String, Object>> c = jdbc.queryForList("SELECT type, phone FROM customer WHERE id = ?", customerId);
        if (!c.isEmpty() && "member".equals(c.get(0).get("type"))) {
            wallets.post(WalletOwner.customer(customerId), WalletTxType.DEPOSIT_REFUNDED, refund, reservationId);
        } else {
            String phone = c.isEmpty() ? null : (String) c.get(0).get("phone");
            wallets.recordGuest(phone, WalletTxType.DEPOSIT_REFUNDED, refund, reservationId);
        }
        return refund;
    }
}

package com.alleycrm.reservation;

import com.alleycrm.wallet.WalletTxType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 예약에 남은 예약금 = 낸 금액 − 돌려준 금액(지갑 거래 deposit_paid · deposit_refunded 합, D10). 환불 리스너
 * ({@link DepositRefundListener})와 휴업 취소({@link ClosureCancelTargets})가 같은 계산을 쓴다.
 * <p>
 * 환불할 때는 잠그는 읽기로 센다. 배포 DB(TiDB 비관 모드)의 일반 SELECT는 트랜잭션 시작 시점 스냅숏을 읽어서, 가게 잠금을
 * 기다리는 동안 커밋된 예약의 납부 거래를 못 보고 0원을 돌려줄 수 있다(MySQL도 첫 일반 읽기 뒤 같다). 잠그는 읽기는 최신
 * 커밋을 읽는다. 예약 행을 먼저 잠근 뒤 부르므로 같은 예약의 거래를 다른 트랜잭션이 동시에 쓰지 않는다.
 */
@Component
class DepositBalance {

    private static final String ROWS = "SELECT reservation_id, amount FROM wallet_tx WHERE reservation_id IN (%s) AND type IN (?, ?)";

    private final JdbcTemplate jdbc;

    DepositBalance(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 환불용: 잠그는 읽기로 센 남은 예약금(원). 낸 적이 없거나 다 돌려줬으면 0. 예약 행을 잠근 트랜잭션에서 부른다 */
    long remainingForRefund(long reservationId) {
        return remaining(List.of(reservationId), true).getOrDefault(reservationId, 0L);
    }

    /**
     * 여러 예약의 남은 예약금을 쿼리 한 번으로. 거래가 없는 예약은 결과에 없다(0으로 본다).
     *
     * @param lock true면 잠그는 읽기(FOR UPDATE, 최신 커밋). 미리보기처럼 안내만 하면 false
     */
    Map<Long, Long> remaining(Collection<Long> reservationIds, boolean lock) {
        Map<Long, Long> net = new HashMap<>();
        if (reservationIds.isEmpty()) {
            return net;
        }
        List<Object> args = new ArrayList<>(reservationIds);
        args.add(WalletTxType.DEPOSIT_PAID);
        args.add(WalletTxType.DEPOSIT_REFUNDED);
        // 합계(SUM)와 FOR UPDATE를 함께 쓰지 않고 행을 읽어 더한다(TiDB · MySQL 공통으로 행 잠금이 분명하다)
        String sql = ROWS.formatted(String.join(",", Collections.nCopies(reservationIds.size(), "?"))) + (lock ? " FOR UPDATE" : "");
        jdbc.query(sql, rs -> {
            net.merge(rs.getLong("reservation_id"), -rs.getLong("amount"), Long::sum);
        }, args.toArray());
        net.replaceAll((id, v) -> Math.max(0, v));
        return net;
    }
}

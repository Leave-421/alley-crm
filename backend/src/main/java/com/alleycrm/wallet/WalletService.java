package com.alleycrm.wallet;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 가상 잔액 장부(D9, FR-STL-06 · NFR-02). 실제 결제를 부르지 않고, 잔액이 바뀔 때마다 거래 내역을 한 줄 남긴다.
 * 예약금(D10) · 환불(D6) · 수수료(D15)는 이 클래스만 써서 잔액을 바꾼다. wallet 테이블을 직접 고치지 않는다.
 *
 * <p>잔액 변경은 조건부 UPDATE 한 번이라 동시에 들어와도 회원 잔액이 마이너스가 되지 않는다.
 * 부르는 쪽 트랜잭션 안에서 돈다(없으면 새로 연다).
 */
@Service
@Transactional(propagation = Propagation.REQUIRED)
public class WalletService {

    /** 공동 기금이 모자랄 때 기본 문구(D31). 손님 예약금 부족 문구와 나눈다 */
    public static final String FUND_SHORT = "상인회 기금이 부족합니다.";
    /** 금액 정정(수수료 차액 반환 · 상인회 쿠폰 할인 증가분 다시 잡기)에서 기금이 모자랄 때 */
    public static final String FUND_SHORT_CORRECTION = "상인회 기금이 부족하여 금액 정정을 진행할 수 없습니다.";
    /** 늦은 방문 처리로 복원된 상인회 쿠폰 예산을 다시 잡을 때 기금이 모자랄 때 */
    public static final String FUND_SHORT_LATE_VISIT = "상인회 기금이 부족하여 늦은 방문 처리를 진행할 수 없습니다.";
    /** 상인회 쿠폰 행사 예산을 잡을 때 기금이 모자랄 때 */
    public static final String FUND_SHORT_EVENT = "상인회 기금이 부족하여 쿠폰 행사를 만들 수 없습니다.";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public WalletService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * 잔액을 amount만큼 바꾸고(들어오면 +, 나가면 -) 거래 내역을 남긴다. 지갑이 없으면 만든다.
     *
     * @return 바뀐 뒤 잔액
     * @throws ApiException 회원 잔액이 모자라면 {@code insufficient_balance}
     */
    public long post(WalletOwner owner, String txType, long amount, Long reservationId) {
        return post(owner, txType, amount, reservationId, null);
    }

    /** 상인회 쿠폰 행사 예산 거래(D20)처럼 행사 id를 같이 남길 때 */
    public long post(WalletOwner owner, String txType, long amount, Long reservationId, Long associationEventId) {
        postTx(owner, txType, amount, reservationId, associationEventId);
        return balance(owner);
    }

    /** {@link #post}와 같고, 남긴 거래(wallet_tx)의 id를 돌려준다 */
    public long postTx(WalletOwner owner, String txType, long amount, Long reservationId) {
        return postTx(owner, txType, amount, reservationId, null);
    }

    public long postTx(WalletOwner owner, String txType, long amount, Long reservationId, Long associationEventId) {
        return postTx(owner, txType, amount, reservationId, associationEventId, null);
    }

    /**
     * {@link #postTx}와 같고, 잔액이 모자랄 때의 오류 문구를 호출한 작업에 맞게 준다(D31). 코드는 그대로 {@code insufficient_balance}(409).
     * 문구를 안 주면 공동 기금은 {@link #FUND_SHORT}, 손님은 예약금 충전 안내(ErrorCode 기본 문구)다.
     */
    public long postTx(WalletOwner owner, String txType, long amount, Long reservationId, Long associationEventId, String shortMessage) {
        if (amount == 0) {
            throw new IllegalArgumentException("0원 거래는 남기지 않는다");
        }
        long walletId = ensureWallet(owner);
        int changed = jdbc.update("""
                UPDATE wallet SET balance = balance + ?
                WHERE id = ? AND (? OR balance + ? >= 0)
                """, amount, walletId, owner.mayGoNegative(), amount);
        if (changed == 0) {
            if (shortMessage != null) {
                throw new ApiException(ErrorCode.INSUFFICIENT_BALANCE, shortMessage);
            }
            if (WalletOwner.FUND.equals(owner.type())) {
                throw new ApiException(ErrorCode.INSUFFICIENT_BALANCE, FUND_SHORT);
            }
            throw new ApiException(ErrorCode.INSUFFICIENT_BALANCE);
        }
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO wallet_tx (wallet_id, type, amount, reservation_id, association_event_id, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, walletId);
            ps.setString(2, txType);
            ps.setLong(3, amount);
            ps.setObject(4, reservationId);
            ps.setObject(5, associationEventId);
            ps.setObject(6, now());
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    /**
     * 한 지갑에서 다른 지갑으로 옮긴다(예: 가게 → 상인회 기금). 거래 내역은 양쪽에 한 줄씩.
     */
    public void transfer(WalletOwner from, String fromType, WalletOwner to, String toType, long amount, Long reservationId) {
        if (amount <= 0) {
            throw new IllegalArgumentException("옮기는 금액은 0보다 커야 한다");
        }
        post(from, fromType, -amount, reservationId);
        post(to, toType, amount, reservationId);
    }

    /** 비회원은 지갑이 없다. 전화번호에 묶은 가상 납부 · 환불 기록만 남긴다(FR-RSV-08). */
    public void recordGuest(String phone, String txType, long amount, long reservationId) {
        jdbc.update("""
                INSERT INTO wallet_tx (guest_phone, type, amount, reservation_id, created_at)
                VALUES (?, ?, ?, ?, ?)
                """, phone, txType, amount, reservationId, now());
    }

    /** 지갑이 없으면 0 */
    @Transactional(readOnly = true)
    public long balance(WalletOwner owner) {
        List<Long> rows = jdbc.queryForList("SELECT balance FROM wallet WHERE owner_type = ? AND owner_id = ?",
                Long.class, owner.type(), owner.id());
        return rows.isEmpty() ? 0 : rows.get(0);
    }

    /** 최근 것부터 */
    @Transactional(readOnly = true)
    public List<WalletTx> transactions(WalletOwner owner, int page, int size) {
        return jdbc.query("""
                SELECT t.id, t.type, t.amount, t.reservation_id, t.created_at, s.id AS store_id, s.name AS store_name
                FROM wallet_tx t JOIN wallet w ON w.id = t.wallet_id
                LEFT JOIN reservation r ON r.id = t.reservation_id AND w.owner_type = 'fund'
                    AND t.type IN ('fund_deposited', 'fee_difference_deposited', 'fee_difference_withdrawn')
                LEFT JOIN store s ON s.id = r.store_id
                WHERE w.owner_type = ? AND w.owner_id = ?
                ORDER BY t.created_at DESC, t.id DESC
                LIMIT ? OFFSET ?
                """, (rs, i) -> new WalletTx(
                rs.getLong("id"),
                rs.getString("type"),
                rs.getLong("amount"),
                (Long) rs.getObject("reservation_id", Long.class),
                ServiceTime.instant(rs.getObject("created_at", LocalDateTime.class)),
                (Long) rs.getObject("store_id", Long.class),
                rs.getString("store_name")),
                owner.type(), owner.id(), size, (long) page * size);
    }

    @Transactional(readOnly = true)
    public long countTransactions(WalletOwner owner) {
        Long n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM wallet_tx t JOIN wallet w ON w.id = t.wallet_id
                WHERE w.owner_type = ? AND w.owner_id = ?
                """, Long.class, owner.type(), owner.id());
        return n == null ? 0 : n;
    }

    private long ensureWallet(WalletOwner owner) {
        // 동시에 처음 만들어도 uk_wallet_owner가 하나만 남긴다. 중복 말고 다른 오류는 그대로 던진다
        jdbc.update("INSERT INTO wallet (owner_type, owner_id) VALUES (?, ?) ON DUPLICATE KEY UPDATE id = id",
                owner.type(), owner.id());
        return jdbc.queryForObject("SELECT id FROM wallet WHERE owner_type = ? AND owner_id = ?",
                Long.class, owner.type(), owner.id());
    }

    /** DB 시각은 UTC 벽시계. 시연 시계(D18)를 따르도록 서버 시계로 넣는다 */
    private LocalDateTime now() {
        return ServiceTime.utc(Instant.now(clock));
    }

    /** storeId · storeName: 공동 기금 거래에서 예약에 묶인 것만(수수료 · 수수료 차액을 낸 가게, A-07). 그 밖에는 null */
    public record WalletTx(long id, String type, long amount, Long reservationId, Instant createdAt, Long storeId, String storeName) {
    }
}

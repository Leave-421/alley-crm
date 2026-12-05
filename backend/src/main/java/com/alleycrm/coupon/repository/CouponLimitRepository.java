package com.alleycrm.coupon.repository;

import com.alleycrm.coupon.domain.CouponStatus;
import com.alleycrm.store.StoreJoinStatus;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * 쿠폰 발급 제한 판단에 쓰는 읽기(CONTRACTS_API 3.4). 시각은 UTC 값이다.
 *
 * <p>가게 표(C 영역)는 읽기만 한다: 손님에게 보이는지 · 탈퇴 신청 중인지 · 영업 중인지.
 */
@Repository
public class CouponLimitRepository {

    /** 발급 제한 판단에 필요한 가게 값. */
    public record TargetStore(long id, String joinStatus, String businessStatus) {

        public boolean isOpen() {
            return "open".equals(businessStatus);
        }

        /**
         * 새 쿠폰을 내줄 수 있는 가게: 영업 중이고 탈퇴 신청 중이 아님. 탈퇴 신청 중인 가게는 새 예약을 받지 않아(D25 #359)
         * 새로 받은 쿠폰을 쓸 곳이 없다. 이미 받은 쿠폰은 그대로다(최종 탈퇴 때만 적용 취소). 매번 지금 가입 상태로 판단하므로
         * 가입 상태가 승인으로 돌아오면 발급도 다시 된다.
         */
        public boolean acceptsNewDownloads() {
            return isOpen() && !StoreJoinStatus.WITHDRAW_REQUESTED.equals(joinStatus);
        }
    }

    /** 같은 회원 · 같은 행사에서 전에 받은 쿠폰 한 장. */
    public record PastDownload(Instant downloadedAt, CouponStatus status) {
    }

    /**
     * 30일 발급 제한에 세는 쿠폰 조건(FR-CPN-04, 05-policy 「발급 제한」). 가게 운영 중단 · 최종 탈퇴로 실제 적용 취소된 쿠폰만 뺀다.
     * 그 쿠폰은 '적용 취소'이면서 예약 연결이 없는 유일한 경우다: 예약 취소의 적용 취소는 연결을 남기고(늦은 방문 처리),
     * 운영 중단 · 탈퇴는 예약에 이어지지 않은 '다운로드됨'만 바꾼다({@code CouponStatusService#cancelUnusedForStore}).
     * 휴업 · 영업 재개 · 기간 · 공지 수정은 제한을 풀지 않는다.
     */
    static final String COUNTED_FOR_LIMIT = "NOT (status = 'apply_canceled' AND reservation_id IS NULL)";

    private static final String PAST_DOWNLOADS = """
            SELECT downloaded_at, status FROM coupon
            WHERE customer_id = ? AND coupon_policy_id = ? AND %s
            """.formatted(COUNTED_FOR_LIMIT);

    private static final RowMapper<PastDownload> PAST_DOWNLOAD = (rs, n) -> new PastDownload(
            utc(rs.getObject("downloaded_at", LocalDateTime.class)),
            CouponStatus.fromCode(rs.getString("status"))
                    .orElseThrow(() -> new IllegalStateException("알 수 없는 coupon.status")));

    private static final String VISIBLE_STORE = """
            SELECT id, join_status, business_status FROM store
            WHERE id = ? AND join_status IN ('approved', 'withdraw_requested')
            """;

    private static final RowMapper<TargetStore> TARGET_STORE = (rs, n) -> new TargetStore(rs.getLong("id"),
            rs.getString("join_status"), rs.getString("business_status"));

    private final JdbcTemplate jdbc;

    CouponLimitRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 손님에게 보이는 가게(승인 · 탈퇴 신청 중)만. 예약 신청(D2) · 탐색 기록(E3)과 같은 기준. 탈퇴 신청 중인 가게도
     * 쿠폰 상세 · 내 쿠폰은 보이고, 새 발급만 {@link TargetStore#acceptsNewDownloads()}로 막는다.
     */
    public Optional<TargetStore> findVisibleStore(long storeId) {
        return jdbc.query(VISIBLE_STORE, TARGET_STORE, storeId).stream().findFirst();
    }

    /**
     * {@link #findVisibleStore}의 잠그는 읽기(가게 행 잠금. 배포 DB TiDB는 FOR SHARE를 지원하지 않아 FOR UPDATE를 쓴다). 다운로드 트랜잭션 맨 앞에서 불러, 커밋까지 가게의 가입 · 영업
     * 상태가 바뀌지 않게 한다. 탈퇴 신청 · 최종 탈퇴(미사용 쿠폰 적용 취소) · 휴업은 가게 행을 바꾸므로 이 다운로드가 끝날 때까지
     * 기다리고, 그 뒤의 적용 취소가 방금 발급한 쿠폰까지 본다. 반대로 그쪽이 먼저 바꾸고 있으면 이 읽기가 커밋을 기다려 바뀐
     * 상태를 본다. 배타 잠금이라 같은 가게 다운로드끼리도 한 줄로 서지만, 예약 신청도 가게 행을 먼저 잠그므로 잠금 순서는 같다.
     */
    public Optional<TargetStore> findVisibleStoreForShare(long storeId) {
        return jdbc.query(VISIBLE_STORE + " FOR UPDATE", TARGET_STORE, storeId).stream().findFirst();
    }

    /**
     * 같은 회원 · 같은 행사에서 받은 쿠폰(FR-CPN-04). 가게 운영 중단 · 최종 탈퇴로 실제 적용 취소된 쿠폰(적용 취소이고 예약 연결
     * 없음, {@code CouponStatusService#cancelUnusedForStore}만 만든다)만 뺀다. 휴업 · 영업 재개 · 예약 받기 변경은 제한을 풀지 않는다
     * (05-policy 「발급 제한」, E28 #492). 예약 취소로 적용 취소된 쿠폰은 예약 연결이 남아 계속 센다. 쿠폰 상세 표시용(잠그지 않음).
     */
    public List<PastDownload> findPastDownloads(long customerId, long couponPolicyId) {
        return jdbc.query(PAST_DOWNLOADS, PAST_DOWNLOAD, customerId, couponPolicyId);
    }

    /**
     * {@link #findPastDownloads}의 잠그는 읽기. 다운로드 트랜잭션에서 발급 수 조건부 UPDATE 뒤에 불러,
     * 먼저 커밋된 같은 회원의 다운로드를 놓치지 않는다.
     */
    public List<PastDownload> findPastDownloadsLocked(long customerId, long couponPolicyId) {
        return jdbc.query(PAST_DOWNLOADS + " FOR UPDATE", PAST_DOWNLOAD, customerId, couponPolicyId);
    }

    /** DB의 DATETIME 칸은 UTC 시각 그대로다(JdbcTemplate은 시간대를 바꾸지 않는다). */
    private static Instant utc(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}

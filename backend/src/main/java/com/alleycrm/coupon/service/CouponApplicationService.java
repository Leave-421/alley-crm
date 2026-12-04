package com.alleycrm.coupon.service;

import com.alleycrm.coupon.domain.Coupon;
import com.alleycrm.coupon.domain.CouponApplication;
import com.alleycrm.coupon.domain.CouponReleaseReason;
import com.alleycrm.coupon.domain.CouponStatus;
import com.alleycrm.coupon.repository.CouponApplicationRepository;
import com.alleycrm.coupon.repository.CouponRepository;
import com.alleycrm.coupon.repository.ReservationStatusReader;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 쿠폰 적용 이력(E32 #534, 기획 계약 8장). {@code coupon.reservation_id}는 지금 활성 연결 하나이고, 적용 사실은
 * {@code coupon_application}에 남는다. 같은 쿠폰을 복원해 다른 예약에 다시 적용해도 이전 이력이 남는다.
 *
 * <p>잠금 순서는 예약 → 쿠폰 → (상인회 행사) → 이력이다(계약 9장 「E32 이력」: 쿠폰 잠금 단계 안에서 이력 행을 다루고 쿠폰보다 앞에서
 * 잡지 않는다). 모든 메서드는 부르는 쪽 트랜잭션 안에서만 돈다({@link Propagation#MANDATORY}). 하나라도 실패하면 예약 신청 · 취소 전체가
 * 되돌아가 쿠폰 연결과 이력이 따로 남지 않는다.
 */
@Service
public class CouponApplicationService {

    private static final String CANCELED = "canceled";

    private final CouponApplicationRepository applications;
    private final CouponRepository coupons;
    private final ReservationStatusReader reservations;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final EntityManager entityManager;

    public CouponApplicationService(CouponApplicationRepository applications, CouponRepository coupons,
            ReservationStatusReader reservations, JdbcTemplate jdbc, Clock clock, EntityManager entityManager) {
        this.entityManager = entityManager;
        this.applications = applications;
        this.coupons = coupons;
        this.reservations = reservations;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * 예약 신청 단계 90에서 방금 적용한 쿠폰의 이력을 남긴다({@link CouponApplyService#applyToReservation}이 쿠폰 행을 잠그고
     * {@link Coupon#applyTo}한 뒤 부른다). 적용 시각은 그 예약의 신청 시각이다. 같은 쿠폰에 풀지 않은 이력이 남아 있으면
     * 활성 연결이 둘이 되므로 거절한다(신청 전체가 되돌아간다). 같은 쌍을 두 번 불러도 행은 하나다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void recordApplied(Coupon applied) {
        long couponId = applied.getId();
        long reservationId = applied.getReservationId();
        if (applied.getStatus() != CouponStatus.APPLIED) {
            throw new IllegalStateException("예약에 적용된 쿠폰만 이력을 남긴다: " + applied.getStatus());
        }
        List<CouponApplication> active = applications.findWithLockByCouponIdAndReleasedAtIsNull(couponId);
        if (active.stream().anyMatch(a -> a.getReservationId() == reservationId)) {
            return;
        }
        if (!active.isEmpty()) {
            throw new IllegalStateException("연결을 풀지 않은 적용 이력이 남은 쿠폰이다: " + couponId);
        }
        applications.saveAndFlush(CouponApplication.of(couponId, reservationId, reservations.requestedAt(reservationId)));
    }

    /**
     * 취소된 예약의 쿠폰을 같은 쿠폰 그대로 다시 쓸 수 있게 되돌린다(계약 8-2 ①~⑤). E28(취소 사유별 복원 판단) · D30(취소 · 환불 ·
     * 기금)이 복원 대상인 취소에서, 예약 취소 · 상태 변경 이벤트 · 기금 반환 보정({@code FundBudgetService.returnCountedOnCancel})이 끝난
     * 같은 트랜잭션에서 부른다. 이 메서드는 어떤 취소를 복원할지 정하지 않는다.
     * <ol>
     *   <li>예약 행을 잠그고 취소된 예약인지 확인한다(아니면 {@link IllegalStateException}).</li>
     *   <li>이 예약에 '예약에 적용됨' · '적용 취소'로 이어진 쿠폰을 잠근다. 없으면(쿠폰 없음 · 이미 풀림 · 다른 예약에 다시 적용됨 ·
     *       사용 완료) 아무것도 바꾸지 않는다 → {@link Outcome#NOT_LINKED}. 같은 취소를 다시 불러도, 새 예약의 연결을 풀지 않는다.</li>
     *   <li>지금 시각이 기한 전(지금 &lt; 만료 시각)이 아니면 연결 · 상태를 그대로 둔다 → {@link Outcome#EXPIRED}. 기한이 지난 쿠폰의
     *       상태는 기존 정책(적용 취소, 연결 유지)을 따른다.</li>
     *   <li>상인회 쿠폰인데 행사 예산을 이미 돌려줬고 그 쿠폰 몫 센 금액이 남아 있으면(기금 반환 보정 전), 연결을 풀면 보정이 그 쿠폰을
     *       못 찾으므로 거절한다({@link IllegalStateException}, 전체 롤백).</li>
     *   <li>이력을 보존한다(백필에 없던 연결이면 이 시점에 신청 시각으로 만든다), 해제 시각 · 사유를 남기고, 활성 연결을 풀고 '다운로드됨'
     *       → {@link Outcome#RELEASED}.</li>
     * </ol>
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CouponRelease releaseForReuse(long reservationId) {
        String status = reservations.lockStatus(reservationId)
                .orElseThrow(() -> new IllegalStateException("예약이 없다: " + reservationId));
        if (!CANCELED.equals(status)) {
            throw new IllegalStateException("취소된 예약의 쿠폰만 되돌린다: reservation " + reservationId + " " + status);
        }
        Optional<Coupon> linked = coupons.findWithLockByReservationIdAndStatusIn(reservationId,
                List.of(CouponStatus.APPLIED, CouponStatus.APPLY_CANCELED));
        if (linked.isEmpty()) {
            return new CouponRelease(reservationId, null, Outcome.NOT_LINKED);
        }
        Coupon coupon = linked.get();
        // 같은 트랜잭션의 일괄 UPDATE(취소 리스너의 적용 취소 등)는 이미 읽어 둔 엔티티를 고치지 않으므로 잠근 행의 값으로 다시 읽는다
        entityManager.refresh(coupon);
        Instant now = now();
        if (!now.isBefore(coupon.getExpiresAt())) {
            return new CouponRelease(reservationId, coupon.getId(), Outcome.EXPIRED);
        }
        requireFundCorrected(coupon.getId(), reservationId);

        CouponApplication history = applications.findWithLockByCouponIdAndReservationId(coupon.getId(), reservationId)
                .orElseGet(() -> CouponApplication.of(coupon.getId(), reservationId, reservations.requestedAt(reservationId)));
        history.release(now, CouponReleaseReason.RESTORED);
        applications.saveAndFlush(history);
        coupon.releaseForReuse(reservationId);
        coupons.saveAndFlush(coupon);
        return new CouponRelease(reservationId, coupon.getId(), Outcome.RELEASED);
    }

    /** 쿠폰의 적용 이력 전부(적용 순서). 확인 · 테스트용 읽기다. */
    @Transactional(readOnly = true)
    public List<CouponApplication> historyOf(long couponId) {
        return applications.findByCouponIdOrderByIdAsc(couponId);
    }

    /**
     * 기금 반환 보정이 먼저 끝났는지(계약 8-2 ③ → ④). 반환 보정은 {@code coupon.reservation_id}로 쿠폰을 찾으므로 연결을 먼저 풀면
     * 기금에 돌려줄 몫을 놓친다. 행사 행도 잠금 읽기로 읽는다(쿠폰 → 행사 순서, 이미 잠갔으면 기다리지 않음).
     */
    private void requireFundCorrected(long couponId, long reservationId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.budget_counted_amount, e.budget_released_at
                FROM coupon c JOIN association_coupon_event e ON e.id = c.association_event_id
                WHERE c.id = ?
                FOR UPDATE
                """, couponId);
        if (!rows.isEmpty() && rows.get(0).get("budget_released_at") != null
                && rows.get(0).get("budget_counted_amount") != null) {
            throw new IllegalStateException("기금 반환 보정 전에는 쿠폰 연결을 풀지 않는다: coupon " + couponId
                    + ", reservation " + reservationId);
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    /** 연결 해제 결과. 쿠폰이 없으면 couponId는 null이다. */
    public record CouponRelease(long reservationId, Long couponId, Outcome outcome) {
    }

    public enum Outcome {
        /** 이력에 해제를 남기고 연결을 풀어 '다운로드됨'으로 되돌렸다. */
        RELEASED,
        /** 이 예약에 이어진 적용 · 적용 취소 쿠폰이 없다(쿠폰 없음 · 이미 풀림 · 다른 예약에 다시 적용됨 · 사용 완료). 아무것도 바꾸지 않았다. */
        NOT_LINKED,
        /** 기한이 지나(지금 ≥ 만료 시각) 연결 · 상태를 그대로 뒀다. */
        EXPIRED
    }
}

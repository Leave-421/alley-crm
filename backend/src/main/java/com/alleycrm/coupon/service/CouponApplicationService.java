package com.alleycrm.coupon.service;

import com.alleycrm.coupon.domain.Coupon;
import com.alleycrm.coupon.domain.CouponApplication;
import com.alleycrm.coupon.domain.CouponIssuer;
import com.alleycrm.coupon.domain.CouponReleaseReason;
import com.alleycrm.coupon.domain.CouponStatus;
import com.alleycrm.coupon.repository.CouponApplicationRepository;
import com.alleycrm.coupon.repository.CouponRepository;
import com.alleycrm.coupon.repository.ReservationStatusReader;
import com.alleycrm.coupon.repository.ReservationStatusReader.LockedReservation;
import com.alleycrm.reservation.CancelReason;
import com.alleycrm.reservation.ReservationStatus;
import com.alleycrm.store.StoreJoinStatus;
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

    /** 운영 중단(`store.business_status`). 휴업(paused)은 복원을 막지 않는다. */
    private static final String STORE_CLOSED = "closed";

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
     * 취소된 예약의 쿠폰을 같은 쿠폰 그대로 다시 쓸 수 있게 되돌린다(계약 8-2 ①~⑥). E28(취소 사유별 복원 판단) · D30(취소 · 환불 ·
     * 기금)이 복원 대상인 취소에서, 예약 취소 · 상태 변경 이벤트 · 기금 반환 보정({@code FundBudgetService.returnCountedOnCancel})이 끝난
     * 같은 트랜잭션에서 부른다. 어떤 취소를 복원할지는 부르는 쪽이 정한다. 이 메서드는 잘못 불려도 기존 정책상 다시 쓰면 안 되는 쿠폰을
     * 되돌리지 않도록, 데이터로 확인할 수 있는 기존 불변 조건만 본다.
     * <ol>
     *   <li>예약 행을 잠그고 취소된 예약인지 확인한다(아니면 {@link IllegalStateException}).</li>
     *   <li>이 예약에 '예약에 적용됨' · '적용 취소'로 이어진 쿠폰을 잠근다. 없으면(쿠폰 없음 · 이미 풀림 · 다른 예약에 다시 적용됨 ·
     *       사용 완료) 아무것도 바꾸지 않는다 → {@link Outcome#NOT_LINKED}. 같은 취소를 다시 불러도, 새 예약의 연결을 풀지 않는다.</li>
     *   <li>되돌리지 않는 경우: 쿠폰을 '적용 취소'로 두고(적용됨이었으면 바꾼다) 연결 · 이력을 그대로 둔다.
     *     <ul>
     *       <li>일반 미방문 자동 취소({@code auto_canceled}) → {@link Outcome#KEPT_FOR_LATE_VISIT}. 늦은 방문 복원이 이 연결을 쓴다.
     *           휴업 · 운영 중단 중 자동 취소는 {@code store_rejected}로 남으므로 여기에 걸리지 않는다.</li>
     *       <li>가게 쿠폰의 대상 가게가 운영 중단({@code closed}) · 최종 탈퇴({@code withdrawn}) → {@link Outcome#STORE_NOT_OPERATING}.
     *           그 가게의 미사용 쿠폰은 기존 정책상 적용 취소다. 휴업({@code paused})은 막지 않는다.</li>
     *       <li>지금 시각이 기한 전(지금 &lt; 만료 시각)이 아니면 → {@link Outcome#EXPIRED}.</li>
     *     </ul></li>
     *   <li>상인회 쿠폰인데 행사 예산을 이미 돌려줬고 그 쿠폰 몫 센 금액이 남아 있으면(기금 반환 보정 전), 연결을 풀면 보정이 그 쿠폰을
     *       못 찾으므로 거절한다({@link IllegalStateException}, 전체 롤백).</li>
     *   <li>이력을 보존한다(백필에 없던 연결이면 이 시점에 신청 시각으로 만든다), 해제 시각 · 사유를 남기고, 활성 연결을 풀고 '다운로드됨'
     *       → {@link Outcome#RELEASED}.</li>
     * </ol>
     * 이력의 해제 시각은 연결을 실제로 푼 경우({@link Outcome#RELEASED})에만 남는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CouponRelease releaseForReuse(long reservationId) {
        LockedReservation reservation = reservations.lockStatus(reservationId)
                .orElseThrow(() -> new IllegalStateException("예약이 없다: " + reservationId));
        if (!ReservationStatus.CANCELED.equals(reservation.status())) {
            throw new IllegalStateException("취소된 예약의 쿠폰만 되돌린다: reservation " + reservationId + " " + reservation.status());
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
        Outcome kept = keptOutcome(reservation, coupon, now);
        if (kept != null) {
            coupon.keepCanceledApplication(reservationId);
            coupons.saveAndFlush(coupon);
            return new CouponRelease(reservationId, coupon.getId(), kept);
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

    /** 되돌리지 않고 적용 취소로 둘 이유. 없으면 null(되돌릴 수 있다). */
    private Outcome keptOutcome(LockedReservation reservation, Coupon coupon, Instant now) {
        if (CancelReason.AUTO_CANCELED.equals(reservation.cancelReason())) {
            return Outcome.KEPT_FOR_LATE_VISIT;
        }
        if (coupon.getIssuerKind() == CouponIssuer.STORE && !targetStoreOperating(coupon.getTargetStoreId())) {
            return Outcome.STORE_NOT_OPERATING;
        }
        if (!now.isBefore(coupon.getExpiresAt())) {
            return Outcome.EXPIRED;
        }
        return null;
    }

    /**
     * 가게 쿠폰의 대상 가게가 운영 중단 · 최종 탈퇴가 아닌지(그때 그 가게의 미사용 쿠폰은 적용 취소, {@code cancelUnusedForStore}).
     * 가게 행을 잠그는 읽기로 읽는다(D30 #491, E28 경쟁 재현 대응): 취소 경로가 가게를 먼저 잠그므로 같은 트랜잭션이면 기다리지 않고,
     * 운영 중단 일괄 적용 취소(가게 잠금 → 쿠폰)와 한 줄로 서서 그 커밋 뒤의 상태를 본다. 잠그지 않는 읽기는 TiDB에서 트랜잭션 시작
     * 시점 값을 읽어 운영 중단을 놓칠 수 있다.
     */
    private boolean targetStoreOperating(Long storeId) {
        if (storeId == null) {
            return false;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT business_status, join_status FROM store WHERE id = ? FOR UPDATE", storeId);
        return !rows.isEmpty() && !STORE_CLOSED.equals(rows.get(0).get("business_status"))
                && !StoreJoinStatus.WITHDRAWN.equals(rows.get(0).get("join_status"));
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
        /** 기한이 지나(지금 ≥ 만료 시각) 적용 취소 · 연결 유지로 뒀다. */
        EXPIRED,
        /** 일반 미방문 자동 취소라 늦은 방문 복원을 위해 적용 취소 · 연결 유지로 뒀다. */
        KEPT_FOR_LATE_VISIT,
        /** 가게 쿠폰의 대상 가게가 운영 중단 · 최종 탈퇴라 적용 취소 · 연결 유지로 뒀다. */
        STORE_NOT_OPERATING
    }
}

package com.alleycrm.coupon.service;

import com.alleycrm.common.tx.TxToken;
import com.alleycrm.coupon.domain.Coupon;
import com.alleycrm.coupon.domain.CouponIssuer;
import com.alleycrm.coupon.domain.CouponStatus;
import com.alleycrm.coupon.domain.VisitDiscount;
import com.alleycrm.coupon.dto.AssociationDiscountCorrection;
import com.alleycrm.coupon.dto.VisitCouponDiscount;
import com.alleycrm.coupon.repository.AssociationCouponEventRepository;
import com.alleycrm.coupon.repository.CouponPolicyRepository;
import com.alleycrm.coupon.repository.CouponRepository;
import com.alleycrm.wallet.FundBudgetService;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 방문 할인(E14 · E20, CONTRACTS_API 3.6 「방문 할인」 · 3.10). 적용된 쿠폰의 행사 값과 방문 금액으로 실제 할인액 · 쿠폰 비용을 정한다.
 * 가게 쿠폰은 가게 행사(3.2), 상인회 쿠폰은 상인회 행사(3.8) 값을 쓴다. D15(수수료)는 이벤트 처리 순서에 기대지 않고
 * {@link #discountFor}를 부른다.
 */
@Service
public class CouponVisitService {

    private static final List<CouponStatus> APPLIED_OR_USED = List.of(CouponStatus.APPLIED, CouponStatus.USED);

    private final CouponRepository coupons;
    private final CouponPolicyRepository events;
    private final AssociationCouponEventRepository associationEvents;

    public CouponVisitService(CouponRepository coupons, CouponPolicyRepository events,
            AssociationCouponEventRepository associationEvents) {
        this.coupons = coupons;
        this.events = events;
        this.associationEvents = associationEvents;
    }

    /** 예약에 적용된 쿠폰의 할인(D15용). 적용된 쿠폰이 없으면 빈 값. 기록하지 않는다. */
    @Transactional(readOnly = true)
    public Optional<VisitCouponDiscount> discountFor(long reservationId, int visitAmount) {
        return coupons.findByReservationIdAndStatusIn(reservationId, APPLIED_OR_USED)
                .map(coupon -> {
                    VisitDiscount discount = discountOf(coupon, visitAmount);
                    return new VisitCouponDiscount(coupon.getId(), coupon.getIssuerKind(), discount.discountAmount(),
                            discount.couponCost());
                });
    }

    /**
     * 방문 처리 때 실제 할인액을 쿠폰에 남긴다. 상태는 '예약에 적용됨' 그대로(FR-CPN-08 · 14 #4). 적용된 쿠폰이 없으면
     * 아무것도 하지 않는다. 상인회 쿠폰은 이 값이 공동 기금 예산에서 쓴 금액이다(3.10).
     */
    @Transactional
    public void recordDiscount(long reservationId, int visitAmount) {
        coupons.findWithLockByReservationIdAndStatusIn(reservationId, List.of(CouponStatus.APPLIED))
                .ifPresent(coupon -> {
                    coupon.recordDiscount(discountOf(coupon, visitAmount).discountAmount());
                    coupons.saveAndFlush(coupon);
                });
    }

    /**
     * 금액 정정 ①(E25, D27이 부름): 그 예약의 '예약에 적용됨' · '사용 완료' 쿠폰을 잠그고 상인회 쿠폰인지 확인한다.
     * 쿠폰이 없거나 가게 쿠폰이면 빈 값이다(가게 쿠폰 기록은 바꾸지 않음). 잠금과 확인만 하고 아무것도 쓰지 않는다.
     * 잠금 순서는 쿠폰 → 행사 → 지갑이므로, D는 이 결과의 행사 ID로 행사를 잠근 뒤 ②를 부른다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<LockedAssociationCoupon> lockAssociationCouponForCorrection(long reservationId) {
        return coupons.findWithLockByReservationIdAndStatusIn(reservationId, APPLIED_OR_USED)
                .filter(coupon -> coupon.getIssuerKind() == CouponIssuer.ASSOCIATION)
                .map(coupon -> new LockedAssociationCoupon(coupon, TxToken.current()));
    }

    /**
     * 금액 정정 ②(E25): ①의 쿠폰 잠금과 D의 행사 잠금({@link FundBudgetService#lockCouponEvent})을 받아, 정정된 방문 금액으로
     * 할인액을 다시 계산해 쿠폰 할인 기록을 고친다. 기존 할인 한도를 그대로 쓰고, 쿠폰 상태 · 사용 시각은 바꾸지 않는다.
     * 정정 전 기록이 없으면 {@code discountBefore}는 null 그대로다.
     *
     * <p>두 잠금 결과는 각자의 잠금 메서드로만 만들어진다: 쿠폰 잠금 결과는 ①, {@code LockedCouponEvent}는
     * {@link FundBudgetService#lockCouponEvent}(행사 {@code FOR UPDATE}, 생성자 private)만 만든다. 여기서는 두 결과의
     * {@code TxToken}이 지금 트랜잭션의 것인지, 쿠폰의 행사와 잠근 행사가 같은지 확인한다. 잠금 순서(쿠폰 → 행사)는 부르는 쪽(D27)이
     * ① → lockCouponEvent → ②로 지킨다. 기금 거래 · 예산 센 금액 · 수수료 차액 · 정정 이력은 D27이 한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public AssociationDiscountCorrection correctAssociationDiscount(LockedAssociationCoupon lockedCoupon,
            FundBudgetService.LockedCouponEvent lockedEvent, int correctedAmount) {
        Objects.requireNonNull(lockedCoupon, "쿠폰 잠금 결과가 필요하다");
        Objects.requireNonNull(lockedEvent, "행사 잠금 결과가 필요하다");
        if (!lockedCoupon.tx().isCurrent() || lockedEvent.tx() == null || !lockedEvent.tx().isCurrent()) {
            throw new IllegalStateException("지금 트랜잭션에서 얻은 쿠폰 · 행사 잠금이 아니다");
        }
        if (lockedEvent.eventId() != lockedCoupon.associationEventId()) {
            throw new IllegalArgumentException("쿠폰의 행사(" + lockedCoupon.associationEventId() + ")와 잠근 행사("
                    + lockedEvent.eventId() + ")가 다르다");
        }
        if (correctedAmount < 0) {
            throw new IllegalArgumentException("방문 금액은 0 이상이다: " + correctedAmount);
        }
        Coupon coupon = lockedCoupon.coupon();
        Integer before = coupon.getDiscountApplied();
        int after = discountOf(coupon, correctedAmount).discountAmount();
        coupon.correctDiscount(after);
        coupons.saveAndFlush(coupon);
        return new AssociationDiscountCorrection(coupon.getId(), coupon.getAssociationEventId(), before, after);
    }

    private VisitDiscount discountOf(Coupon coupon, int visitAmount) {
        if (coupon.getIssuerKind() == CouponIssuer.ASSOCIATION) {
            return VisitDiscount.of(associationEvents.findById(coupon.getAssociationEventId())
                    .orElseThrow(() -> new IllegalStateException("쿠폰의 상인회 행사가 없다: " + coupon.getAssociationEventId())),
                    visitAmount);
        }
        return VisitDiscount.of(events.findById(coupon.getCouponPolicyId())
                .orElseThrow(() -> new IllegalStateException("쿠폰의 행사가 없다: " + coupon.getCouponPolicyId())),
                visitAmount);
    }
}

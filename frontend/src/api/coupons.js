import { api } from '@/api/client.js';

// 손님 쿠폰 — CONTRACTS_API.md 「3.5 예약에 쿠폰 적용」(E13).

/**
 * 예약 화면의 그 가게 사용 가능한 쿠폰(회원만, 만료 가까운 순). 비로그인 401, 회원이 아니면 403.
 * @returns {Promise<{ items: { couponId: string, benefitType: string, discountAmount: number | null, discountPercent: number | null, maxDiscountAmount: number | null, serviceName: string | null, conditions: string | null, expiresAt: string }[] }>}
 */
export function getUsableCoupons(storeId) {
  return api.get('/api/v1/coupons/usable', { query: { storeId } });
}

/**
 * 가게의 쿠폰 상세(3.4, 누구나 — 추천 카드 · 가게 시트 공용). 진행 중인 행사 · 지금 받을 수 있는지(downloadStatus) · 다음 다운로드 가능일 · 내 쿠폰.
 * @returns {Promise<{ storeId: string, event: object | null, downloadStatus: 'unavailable' | 'login_required' | 'applied_unused' | 'waiting' | 'available', nextDownloadableAt: string | null, myCoupons: { couponId: string, eventId: string, status: string, expiresAt: string }[] }>}
 */
export function getCouponOffer(storeId) {
  return api.get(`/api/v1/coupon-offers/${encodeURIComponent(storeId)}`);
}

/**
 * 쿠폰 다운로드(3.4, 회원만). 대상 가게 ID로 받는다.
 * 실패: unauthorized(→ 로그인) · not_found(가게 없음 · 손님에게 안 보이는 가게) · conflict(행사 없음 · 마감 · 30일 대기 · 미사용 적용 쿠폰).
 */
export function downloadCoupon(storeId) {
  // 11-29 정책 1 · E21(#345): 로그인 회원 누구나, 가게 기준으로 받는다. 추천 카드 · 일반 가게 화면 모두 { storeId }만 보낸다
  // (쿠폰의 추천 출처를 없애는 제안이 팀 확인 중 — 출처를 유지하기로 하면 추천 카드 경로에만 exposureId를 더한다)
  return api.post('/api/v1/coupons', { storeId });
}

/** 쿠폰 혜택 한 줄(3.2 CouponEvent 혜택 칸): 정액 · 정률(최대 할인액) · 서비스 */
export function couponBenefitText(coupon) {
  if (coupon.benefitType === 'fixed_discount') return `${(coupon.discountAmount ?? 0).toLocaleString('ko-KR')}원 할인`;
  if (coupon.benefitType === 'percent_discount') {
    const cap = coupon.maxDiscountAmount ? ` (최대 ${coupon.maxDiscountAmount.toLocaleString('ko-KR')}원)` : '';
    return `${coupon.discountPercent}% 할인${cap}`;
  }
  return coupon.serviceName ? `${coupon.serviceName} 제공` : '서비스 제공';
}

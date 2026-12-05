import { api } from '@/api/client.js';

// 사장님 예약 API — CONTRACTS_API.md 「사장님 예약 (D3 · D4)」.
// 가게는 요청으로 보내지 않는다. 서버가 로그인한 사장님 계정의 가게로 정한다(IDOR 방지).

/** 예약 상태 enum(CONTRACTS.md 「3」 reservation.status)과 화면 글자. Badge tone과 값이 같다. */
export const RESERVATION_STATUS_LABELS = Object.freeze({
  requested: '신청',
  confirmed: '확정',
  visited: '방문',
  canceled: '취소',
});

/**
 * 취소 사유 enum(CONTRACTS.md 「3」 reservation.cancelReason)과 화면 글자.
 * store_rejected는 D28(#460)부터 사장님이 확정 예약을 취소한 '가게 측 취소'다(예전 거절 · 자동 거절 이력도 같은 값).
 */
export const CANCEL_REASON_LABELS = Object.freeze({
  customer_canceled: '손님 취소',
  store_rejected: '가게 측 취소',
  auto_canceled: '자동 취소',
});

const won = (amount) => `${amount.toLocaleString('ko-KR')}원`;

/**
 * 취소된 예약의 표시(12-04 최종 계약 1-4, D30 #540). O-01 카드와 O-13 상세가 같이 쓴다.
 * 판단 순서: cancelDetail "closure"(가게 휴업으로 취소) → store_rejected(가게 측 취소 + cancelNote) → auto_canceled(일반 미방문) → customer_canceled.
 * 휴업 여부를 cancelNote나 공지 문자열로 추정하지 않는다. 환불은 서버 refundAmount만 쓴다(depositAmount를 환불액으로 보지 않음):
 * 양수면 그 금액, 0이면 '돌려줄 예약금 없음', null이면 금액 없이(예전 가게 측 취소 행 · 일반 미방문).
 * @returns {{ label: string, note: string | null, refund: string | null }}
 */
export function describeCancel(reservation) {
  const { cancelDetail, cancelReason, cancelNote, refundAmount } = reservation;
  let label = CANCEL_REASON_LABELS[cancelReason] ?? cancelReason ?? '취소';
  let note = null;
  if (cancelDetail === 'closure') label = '가게 휴업으로 취소';
  else if (cancelReason === 'store_rejected') note = cancelNote || null;
  else if (cancelReason === 'auto_canceled') label = '자동 취소(방문 처리 · 취소 없이 다음 날)';
  let refund = null;
  if (typeof refundAmount === 'number') refund = refundAmount > 0 ? `예약금 ${won(refundAmount)} 환불` : '돌려줄 예약금 없음';
  return { label, note, refund };
}

/**
 * 날짜별 예약 목록(D4). date는 운영 시간대(Asia/Seoul) 'YYYY-MM-DD'. 시각 순, 하루치 전부.
 * @returns {Promise<{ date: string, items: object[] }>}
 */
export function getOwnerReservations(date) {
  return api.get('/api/v1/owner/reservations', { query: { date } });
}

/** 예약 상세(D4, O-13). 목록 항목과 같은 모양 + referralFeeRate. 없거나 다른 가게 예약이면 404 */
export function getOwnerReservation(id) {
  return api.get(`/api/v1/owner/reservations/${encodeURIComponent(id)}`);
}

/** 방문 금액 범위(D11 「정책에 따라 정한 것」). 0원 방문도 기록할 수 있다. */
export const VISIT_AMOUNT_LIMITS = Object.freeze({ min: 0, max: 10_000_000 });

/**
 * 방문 처리(D11): 확정 → 방문. visitAmount는 손님이 낸 결제 금액(쿠폰 할인 전, 원).
 * 쿠폰 할인 · 소개 수수료는 서버가 계산하고, 쿠폰은 사용 완료로 바꾸지 않는다(사용 확인은 따로). 응답은 Reservation.
 */
export function visitReservation(id, visitAmount) {
  return api.post(`/api/v1/owner/reservations/${encodeURIComponent(id)}/visit`, { visitAmount });
}

/**
 * 쿠폰 사용 확인(E14 3.6): 방문 처리된 예약의 적용 쿠폰을 사용 완료로. 본문 없음.
 * 방문 전 · 적용 쿠폰 없음 · 이미 확인함이면 409 conflict.
 * @returns {Promise<{ couponId: string, reservationId: string, status: string, discountAmount: number, usedAt: string }>}
 */
export function confirmCouponUse(id) {
  return api.post(`/api/v1/owner/reservations/${encodeURIComponent(id)}/coupon-use`);
}

/** 사장님 취소 사유 길이(D28, 앞뒤 공백 뺀 1 ~ 200자) */
export const STORE_CANCEL_REASON_MAX = 200;

/**
 * 사장님 확정 예약 취소(D28 #460): 확정 → 취소(cancelReason store_rejected, '가게 측 취소'). 예약 시각 전까지만.
 * 사유 필수(자유 글, 앞뒤 공백 뺀 1 ~ 200자). 예약금 100% 환불 · 적용 쿠폰 적용 취소는 서버가 한다. 손님에게 사유와 함께 취소 알림이 간다.
 * 실패: 400 invalid(사유 없음 · 너무 김) · 404 not_found(다른 가게 · 없음) · 409 conflict(확정이 아님 · 예약 시각 지남). 응답은 Reservation.
 * (신규 · 변경은 바로 확정돼 승인 · 거절 /confirm · /reject는 없어졌다.)
 */
export function cancelOwnerReservation(id, reason) {
  return api.post(`/api/v1/owner/reservations/${encodeURIComponent(id)}/cancel`, { reason });
}

import { changeVisitor } from '@/api/browsing.js';
import { api } from '@/api/client.js';

// 비회원 예약 조회 — CONTRACTS_API.md 「1」 비회원 예약 조회(C13).

/**
 * 예약번호 + 전화번호로 확인하고 제한 세션을 시작한다(계정 세션이었다면 바뀐다). 응답은 그 예약(Reservation).
 * 실패: invalid(형식) · unauthorized(번호가 없거나 전화번호가 다름 — 서버가 둘을 구분하지 않는다).
 */
export function guestLookup({ reservationNo, phone }) {
  // 계정 세션이 끝날 수 있어 손님이 바뀌는 요청으로 줄 세운다(browsing.js)
  return changeVisitor(() => api.post('/api/v1/guest/lookup', { reservationNo, phone }));
}

/**
 * 제한 세션의 그 전화번호 비회원 예약 전체(방문 일시가 늦은 것부터). 항목은 Reservation + cancelable · refundIfCanceled(회원 D13과 같은 뜻).
 * 로그인 안 함 401, 계정 세션 403.
 * @returns {Promise<{ items: object[] }>}
 */
export function getGuestReservations() {
  return api.get('/api/v1/guest/reservations');
}

/** 비회원 취소(D6, 제한 세션). 규칙 · 응답은 회원 취소와 같다. 다른 전화번호의 예약이면 404 */
export function cancelGuestReservation(reservationId) {
  return api.post(`/api/v1/guest/reservations/${encodeURIComponent(reservationId)}/cancel`);
}

/** 비회원 늦을 것 같아요(G-07, D14, 제한 세션). 규칙 · 응답은 회원 지연 입력과 같다 */
export function reportGuestDelay(reservationId, delayMinutes) {
  return api.post(`/api/v1/guest/reservations/${encodeURIComponent(reservationId)}/delay`, { delayMinutes });
}

/** 비회원 예약 변경(D8, 제한 세션). 바뀐 값만 보낸다(둘 중 하나 이상). 규칙 · 응답은 회원 변경과 같다(잔액 확인 없음) */
export function changeGuestReservation(reservationId, { startAt, partySize }) {
  return api.post(`/api/v1/guest/reservations/${encodeURIComponent(reservationId)}/change`, {
    ...(startAt ? { startAt } : {}),
    ...(partySize ? { partySize } : {}),
  });
}

import { api } from '@/api/client.js';

// 분석 — CONTRACTS_API.md 「1」 상인회 방문 흐름(C20) · 상인회 성공 지표(C18).

/**
 * 상인회 방문 흐름(A-03, 자기 권역, 기간 전체). links: 이동 · 노출 기록이 있는 방향 있는 연결(가게 ID 순),
 * top: 숨기지 않은 연결 중 이동이 많은 순 최대 3개. 숫자 묶음은 `{ count, belowMinimum }` — 1 ~ 4명이면 count null · belowMinimum true.
 * @returns {Promise<{ links: object[], top: object[] }>}
 */
export function getVisitFlows() {
  return api.get('/api/v1/association/visit-flows');
}

/**
 * 상인회 성공 지표(A-01, 자기 권역). 수락률 · 재방문율은 전체 기간, 소개 수수료 총액은 month(YYYY-MM, 없으면 서버 기준 이번 달).
 * revisit은 방문 손님이 1 ~ 4명이면 숫자를 모두 null로 숨기고 belowMinimum true. acceptance.rate는 분모 0이면 null.
 * cancellation(#394): 권역 예약 · 방문 · 취소 · 취소율 · 사유별 비율과 건수(전체 기간, C19 reservations와 같은 모양), 예약한 손님 1 ~ 4명이면 숨김.
 * @returns {Promise<{ acceptance: object, revisit: object, referralFee: { month: string, amount: number }, cancellation: object }>}
 */
export function getSuccessMetrics(month) {
  return api.get('/api/v1/association/success-metrics', { query: { month } });
}

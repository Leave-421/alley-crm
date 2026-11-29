import { api } from '@/api/client.js';

// 분석 — CONTRACTS_API.md 「1」 상인회 방문 흐름(C20).

/**
 * 상인회 방문 흐름(A-03, 자기 권역, 기간 전체). links: 이동 · 노출 기록이 있는 방향 있는 연결(가게 ID 순),
 * top: 숨기지 않은 연결 중 이동이 많은 순 최대 3개. 숫자 묶음은 `{ count, belowMinimum }` — 1 ~ 4명이면 count null · belowMinimum true.
 * @returns {Promise<{ links: object[], top: object[] }>}
 */
export function getVisitFlows() {
  return api.get('/api/v1/association/visit-flows');
}

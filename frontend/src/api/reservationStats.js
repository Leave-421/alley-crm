import { api } from '@/api/client.js';

// 사장님 예약 · 취소 분석 — CONTRACTS_API.md 「1」 사장님 예약 · 취소 분석(#394, O-14).

export const STATS_PERIODS = Object.freeze([
  { value: 'week', label: '이번 주' },
  { value: 'month', label: '이번 달' },
]);

/**
 * 우리 가게 예약 · 취소 분석. period: 'week'(월 ~ 일) | 'month'(기본). 운영 시간대(Asia/Seoul) 날짜 기준.
 * from · to: 기간 첫날 · 마지막 날(YYYY-MM-DD, 둘 다 포함). reservations: C19와 같은 모양 + canceledByReason(건수), 숨기지 않는다.
 * revisit: 기간과 관계없는 전체 기간 재방문율(revisitDays일), 방문 손님 1 ~ 4명이면 숨김(belowMinimum).
 * @returns {Promise<{ period: string, from: string, to: string, reservations: object, revisitDays: number, revisit: object }>}
 */
export function getReservationStats(period) {
  return api.get('/api/v1/owner/reservation-stats', { query: { period } });
}

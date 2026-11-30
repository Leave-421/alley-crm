import { api } from '@/api/client.js';

// 추가 지표 · 쿠폰 지표 — CONTRACTS_API.md 「1」 추가 지표 · 쿠폰 지표(C21). 두 경로의 응답 모양이 같다. 기간은 전체 기간.

/**
 * 사장님 추가 지표(내 가게). 다른 가게가 섞이는 이동(confirmedMoves · categoryMoves)만 5명 미만을 숨기고,
 * 내 가게만의 숫자(단계별 건수 · 전환 · 시간대별 예약 · 쿠폰)는 숨기지 않는다. associationCoupons는 null.
 * @returns {Promise<object>} ExtraMetrics
 */
export function getOwnerExtraMetrics() {
  return api.get('/api/v1/owner/extra-metrics');
}

/**
 * 상인회 추가 지표(권역 전체). 이동 · 업종별 이동 · 시간대별 칸 · 쿠폰 묶음마다 고유 손님 1 ~ 4명이면 숫자를 null로 숨기고
 * belowMinimum true. 단계별 건수와 추천 후 예약 전환율은 숨기지 않는다.
 * @returns {Promise<object>} ExtraMetrics
 */
export function getAssociationExtraMetrics() {
  return api.get('/api/v1/association/extra-metrics');
}

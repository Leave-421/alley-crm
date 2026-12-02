import { api } from '@/api/client.js';

// 상인회 가게 성과 비교 — CONTRACTS_API.md 「1」 상인회 가게 성과 비교(C19). 권역은 서버가 세션 계정으로 정한다.

/** cancelRateByReason 키 → 취소 사유 글자(reservation.cancelReason과 같은 뜻) */
export const CANCEL_RATE_REASON_LABELS = Object.freeze({
  customerCanceled: '손님 취소',
  storeRejected: '가게 측 취소',
  autoCanceled: '자동 취소',
});

/**
 * 가게 성과 비교(A-02, 전체 기간). stores: 참여 가게(승인 · 탈퇴 신청 중), 이름 순.
 * 칸(reservations · referral.sent · referral.received · revisit)마다 고유 손님이 1 ~ 4명이면 숫자를 모두 null로 숨기고 belowMinimum true.
 * acceptance는 숨기지 않고, 분모 0이면 rate null.
 * @returns {Promise<{ revisitDays: number, stores: object[] }>}
 */
export function getStorePerformance() {
  return api.get('/api/v1/association/store-performance');
}

import { api } from '@/api/client.js';

// 사장님 휴업 API(C26 #490) — 기획 저장소 reviews/contract-2026-12-04-closure-final.md 1-5 ~ 1-7 · 3장.
// 가게는 서버가 로그인한 사장님 계정으로 정한다. 쓰기는 X-XSRF-TOKEN(client.js가 붙인다).
// closure: { phase: 'scheduled' | 'active' | 'overdue', startDate, expectedEndDate | null, notice | null } 또는 null(일정 없음 · 운영 중단).
// 날짜는 KST 'YYYY-MM-DD', 둘 다 휴업에 포함. 종료 예정일이 지나도 자동 재개하지 않는다(overdue).

/** 공지 길이(1-7): 앞뒤 공백 뺀 500 이하(JS String.length). 빈 값 · 공백만은 null로 저장. 최종 검증은 서버 */
export const CLOSURE_NOTICE_MAX = 500;

/** 휴업 단계 글자(1-1) */
export const CLOSURE_PHASE_LABELS = Object.freeze({ scheduled: '휴업 예정', active: '휴업 중', overdue: '종료 예정일 지남' });

/**
 * 지금 휴업 일정 · 실제 영업 상태 · 대상 버전 · 휴업 기간과 겹치는데 남은 확정 예약.
 * @returns {Promise<{ closure: object | null, businessStatus: string, targetsVersion: string, conflicts: object[] }>}
 */
export function getMyClosure() {
  return api.get('/api/v1/owner/store/closure');
}

/**
 * 저장하면 취소될 확정 예약 미리보기(저장 · 취소 없음). 무기한이면 expectedEndDate null.
 * @returns {Promise<{ targets: object[], targetCount: number, totalRefund: number, targetsVersion: string }>}
 */
export function previewClosure({ startDate, expectedEndDate }) {
  return api.post('/api/v1/owner/store/closure/preview', { startDate, expectedEndDate: expectedEndDate || null });
}

/**
 * 휴업 일정 저장(새로 · 연장 · 단축 · 공지 수정). expectedTargetsVersion은 직전 preview(공지만 바꿀 때는 GET)의 targetsVersion.
 * canceledCount · totalRefund는 이번 요청에서 실제로 처리한 값(같은 요청을 다시 보내면 0). 버전이 다르면 409 conflict.
 * @returns {Promise<{ closure: object, businessStatus: string, targetsVersion: string, canceledCount: number, totalRefund: number }>}
 */
export function saveClosure({ startDate, expectedEndDate, notice, expectedTargetsVersion }) {
  return api.put('/api/v1/owner/store/closure', { startDate, expectedEndDate: expectedEndDate || null, notice, expectedTargetsVersion });
}

/** 휴업 일정 취소: 시작 전(scheduled)만, 시작 뒤 409. 일정이 없으면 200. 이미 취소된 예약은 복구하지 않는다 */
export function cancelClosure() {
  return api.delete('/api/v1/owner/store/closure');
}

/** 직접 영업 재개(휴업 중 · 재개 지연). 이미 영업 중이면 200. 휴업으로 취소된 예약은 복구하지 않는다 */
export function resumeClosure() {
  return api.post('/api/v1/owner/store/closure/resume');
}

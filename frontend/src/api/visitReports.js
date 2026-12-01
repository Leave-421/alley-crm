import { api } from '@/api/client.js';

// 방문 신고(C23 → C24) — CONTRACTS_API.md 「방문 신고」, C24 계약 확정안(#334 댓글, 11-30). 상인회(A-11) · 사장님(신고 확인) · 회원이 쓴다.
// 상인회 · 사장님 응답에는 손님 이름 · 연락처 · 손님 ID가 없다(FR-STL-08 #5).

/** 신고 종류(CONTRACTS.md 「3」 visitReport.type) */
export const VISIT_REPORT_TYPE_LABELS = Object.freeze({ amount: '금액 신고', not_processed: '미처리 신고' });

/** 신고 상태(visitReport.status) */
export const VISIT_REPORT_STATUS_LABELS = Object.freeze({ received: '접수', owner_check_requested: '사장님 확인 요청', action_pending: '인정 · 처리 대기', done: '처리 완료' });

/** 신고 결과(visitReport.result). 허위 신고 페널티는 없다 */
export const VISIT_REPORT_RESULT_LABELS = Object.freeze({ valid: '인정', invalid: '불인정' });

// ── 회원 쪽(A31): 금액 신고 '금액이 달라요' · 미처리 신고 '방문했어요' ──

/**
 * 신고하기(회원, 자기 예약). type 'amount'(방문 예약) · 'not_processed'(자동 취소 예약). 같은 예약 · 종류는 1건.
 * 11-29: 손님은 금액을 적지 않는다 — 요청에 금액을 보내지 않는다(#334). 응답은 MyVisitReport(status 'received').
 * 실패 conflict: 받을 수 없는 예약 상태 · 그 달 정산 확정됨 · 이미 신고함.
 */
export function reportVisit(reservationId, type) {
  return api.post(`/api/v1/reservations/${encodeURIComponent(reservationId)}/visit-reports`, { type });
}

/**
 * 내 신고(회원). 내 예약에서 reservationId로 맞춰 신고 여부 · 결과를 보인다. 최근 것부터.
 * C24: status received → owner_check_requested → action_pending(인정 · 조치 대기) → done(불인정은 바로 done),
 * acceptedAmount(인정된 신고만, 아니면 null), monthConfirmed(그 달 정산 확정 → 읽기 전용). claimedAmount는 없다.
 */
export function getMyVisitReports() {
  return api.get('/api/v1/visit-reports/mine');
}

/** 내 예약에 보일 신고 처리 상태. 불인정은 판정으로 끝, 인정은 정정 · 늦은 방문 처리까지 끝나야(done) 완료 — 그 전은 '처리 중' */
export function myVisitReportStatusText(report) {
  if (report.status === 'done' && report.result === 'invalid') return '처리 완료 · 확인 결과 기록과 같았어요';
  if (report.status === 'done' && report.result === 'valid') return '처리 완료 · 신고가 인정돼 반영됐어요';
  if (report.status === 'received') return '접수 · 상인회가 확인할 거예요';
  if (report.result === 'valid') return '처리 중 · 신고가 인정돼 반영을 기다리고 있어요'; // action_pending
  return '처리 중 · 상인회가 확인하고 있어요';
}

/** 내 권역 신고 목록(상인회). 오래된 신고부터, 공통 페이지. status 없으면 전부 */
export function getAssociationVisitReports({ status, page = 0, size = 20 } = {}) {
  return api.get('/api/v1/association/visit-reports', { query: { status, page, size } });
}

/** 사장님에게 확인 요청(접수 → 확인 요청). 사장님에게 알림이 간다. 응답은 VisitReport */
export function requestOwnerCheck(reportId) {
  return api.post(`/api/v1/association/visit-reports/${encodeURIComponent(reportId)}/owner-check`);
}

/**
 * 판정(C24): 확인 요청 → 인정이면 action_pending(정정 · 늦은 방문 처리 대기), 불인정이면 바로 done.
 * 인정(valid)은 acceptedAmount 필수(0 ~ 10,000,000원, 쿠폰 할인 전). 금액 신고이고 인정 금액 = 지금 방문 금액이면 바로 done(정정 없음).
 * 불인정(invalid)은 acceptedAmount를 보내지 않는다. 사장님 답변이 없어도 판정할 수 있다. 응답은 VisitReport
 * 판단 근거 reason(12-01 결정, C 계약 확인): 인정 · 불인정 모두 필수, 앞뒤 공백을 뺀 1 ~ 1,000자(UTF-16). 어기면 400 invalid.
 * 서버(String.strip())가 최종 기준이고 화면 검사(trim())는 입력 편의용이다. 상인회 응답에만 associationReason으로 돌아온다.
 */
export function recordVisitReportResult(reportId, result, acceptedAmount, reason) {
  return api.post(`/api/v1/association/visit-reports/${encodeURIComponent(reportId)}/result`, result === 'valid' ? { result, acceptedAmount, reason } : { result, reason });
}

/** 판단 근거 길이(12-01 결정) */
export const REASON_MAX_LENGTH = 1000;

/** 인정 금액 범위(C24) */
export const ACCEPTED_AMOUNT_MAX = 10_000_000;

/**
 * 인정된 신고 대리 처리(D25, 상인회): action_pending인 신고를 판정 때 남긴 인정 금액으로 처리한다. 본문 없음.
 * 금액 신고 → 금액 정정(같은 금액이면 정정 없이 완료), 미처리 신고 → 늦은 방문 처리. 성공하면 신고가 done.
 * 실패: conflict(조치 대기가 아님 · 예약 상태가 맞지 않음 · 그 달 정산 확정됨), insufficient_balance(기금 부족 — 아무것도 반영되지 않고 action_pending에 남아 다시 처리 가능).
 * @returns {Promise<{ reportId, reservationId, type, status, beforeAmount: number | null, afterAmount: number, feeDifference: number, settlementMonth: string, actionCompletedAt: string }>}
 */
export function processVisitReportAction(reportId) {
  return api.post(`/api/v1/association/visit-reports/${encodeURIComponent(reportId)}/action`);
}

// ── 사장님 쪽(B29 → B30): 확인 요청 받은 신고 · 답변과 근거(C24). 정정 · 늦은 방문 처리는 이제 상인회만 한다(C24 ①, D25) ──

/** 내 가게 신고(사장님). 확인 요청을 받은 신고(확인 요청 · 인정 처리 대기 · 처리 완료)만, 최근 것부터, 공통 페이지 */
export function getOwnerVisitReports({ page = 0, size = 20 } = {}) {
  return api.get('/api/v1/owner/visit-reports', { query: { page, size } });
}

/** 사장님 답변 1 ~ 200자 · 근거 0 ~ 1000자(생략 가능). 확인 요청인 동안만, 다시 보내면 둘 다 고쳐 쓴다(C24). 응답은 VisitReport */
export function replyToVisitReport(reportId, reply, evidence) {
  return api.post(`/api/v1/owner/visit-reports/${encodeURIComponent(reportId)}/reply`, { reply, evidence: evidence ?? '' }); // 근거를 비우고 다시 보내면 지운다
}

/** 답변 · 근거 길이(C24) */
export const REPLY_MAX_LENGTH = 200;
export const EVIDENCE_MAX_LENGTH = 1000;

import { api } from '@/api/client.js';

// 방문 신고(C23) — CONTRACTS_API.md 「방문 신고 (C23)」. 상인회 화면(A-11)이 쓰는 API.
// 상인회 · 사장님 응답에는 손님 이름 · 연락처 · 손님 ID가 없다(FR-STL-08 #5).

/** 신고 종류(CONTRACTS.md 「3」 visitReport.type) */
export const VISIT_REPORT_TYPE_LABELS = Object.freeze({ amount: '금액 신고', not_processed: '미처리 신고' });

/** 신고 상태(visitReport.status) */
export const VISIT_REPORT_STATUS_LABELS = Object.freeze({ received: '접수', owner_check_requested: '사장님 확인 요청', done: '처리 완료' });

/** 신고 결과(visitReport.result). 허위 신고 페널티는 없다 */
export const VISIT_REPORT_RESULT_LABELS = Object.freeze({ valid: '맞음', invalid: '아님' });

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

/** 결과 기록(확인 요청 → 처리 완료). result = 'valid' | 'invalid'. 금액 · 예약은 바꾸지 않는다. 응답은 VisitReport */
export function recordVisitReportResult(reportId, result) {
  return api.post(`/api/v1/association/visit-reports/${encodeURIComponent(reportId)}/result`, { result });
}

// ── 사장님 쪽(B29): 확인 요청 받은 신고 · 답변(C23), '맞음' 뒤 금액 정정(D22) · 늦은 방문 처리(D23) ──

/** 내 가게 신고(사장님). 확인 요청을 받은 신고(확인 요청 · 처리 완료)만, 최근 것부터, 공통 페이지 */
export function getOwnerVisitReports({ page = 0, size = 20 } = {}) {
  return api.get('/api/v1/owner/visit-reports', { query: { page, size } });
}

/** 사장님 답변 1 ~ 200자(확인 요청인 동안만, 다시 보내면 고쳐 쓴다). 응답은 VisitReport */
export function replyToVisitReport(reportId, reply) {
  return api.post(`/api/v1/owner/visit-reports/${encodeURIComponent(reportId)}/reply`, { reply });
}

/** 답변 길이(C23) */
export const REPLY_MAX_LENGTH = 200;

/**
 * 방문 금액 정정(D22): '맞음' 금액 신고가 있는 방문 예약만, 신고 한 건에 한 번. 원래 금액 · 수수료는 고치지 않고 정정을 더한다.
 * @returns {Promise<{ reservationId, originalAmount, correctedAmount, feeDifference, settlementMonth, createdAt }>}
 */
export function correctVisitAmount(reservationId, correctedAmount) {
  return api.post(`/api/v1/owner/reservations/${encodeURIComponent(reservationId)}/amount-correction`, { correctedAmount });
}

/** 늦은 방문 처리(D23): '맞음' 미처리 신고가 있는 자동 취소 예약 → 방문. 응답은 방문 처리와 같은 모양 */
export function processLateVisit(reservationId, visitAmount) {
  return api.post(`/api/v1/owner/reservations/${encodeURIComponent(reservationId)}/late-visit`, { visitAmount });
}

import { api } from '@/api/client.js';

// 사장님 고객 목록 · 고객 카드 API — CONTRACTS_API.md 「1」 고객 목록 · 고객 카드 · 손님 등급(C9 · C10).
// 가게는 서버가 세션 계정으로 정한다(요청에 가게 ID를 넣지 않는다).

/** 손님 등급 customer.grade(CONTRACTS.md 「3」). 우리 가게 방문 처리 횟수 기준, 방문이 없으면 null */
export const CUSTOMER_GRADE_LABELS = Object.freeze({
  new: '신규',
  regular: '일반',
  loyal: '단골',
  at_risk: '이탈 위험',
});

/** 등급 필터 순서(FR-CUS-04: 신규 · 일반 · 단골 · 이탈 위험) */
export const CUSTOMER_GRADES = Object.freeze(['new', 'regular', 'loyal', 'at_risk']);

/** 고객 목록(C10, O-04). 공통 페이지, items[] = CustomerSummary. 최근 예약 순 */
export function getOwnerCustomers({ grade, page = 0, size = 20 } = {}) {
  return api.get('/api/v1/owner/customers', { query: { grade, page, size } });
}

/** 메모 최대 길이(C10: 앞뒤 공백을 빼고 500자 이하) */
export const CUSTOMER_MEMO_MAX = 500;

/** 고객 카드(C10, O-05). { customer: CustomerSummary, memo, visits: [Visit] } — 우리 가게 방문 처리된 예약만, 최근 방문부터. 우리 가게 손님이 아니면 404 */
export function getOwnerCustomer(customerId) {
  return api.get(`/api/v1/owner/customers/${encodeURIComponent(customerId)}`);
}

/** 메모 쓰기 · 고치기. 빈 값이면 메모를 지운다. 파기된 비회원이면 409. 응답은 고객 카드 */
export function updateCustomerMemo(customerId, memo) {
  return api.put(`/api/v1/owner/customers/${encodeURIComponent(customerId)}/memo`, { memo });
}

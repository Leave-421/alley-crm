import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous, rejectInvalidCsrf } from '../responses.js';
import { getMockAccount } from '../session.js';

// CONTRACTS_API.md 「1」 고객 목록 · 고객 카드 · 메모(C10)의 목. 목 사장님 가게의 손님만, 최근 예약 순.
// 등급은 우리 가게 방문 처리 횟수로 정해진 값(1회 신규 · 2회 일반 · 3회 이상 단골 · 단골인데 60일 넘게 미방문 이탈 위험, 방문 없으면 null).
// 이름은 가린 이름만, 전화번호 · 다른 가게 방문은 응답에 없다(FR-CUS-05). 파기된 비회원은 purged: true · maskedName null(FR-CUS-07).

const GRADES = ['new', 'regular', 'loyal', 'at_risk'];

const CUSTOMERS = [
  { customerId: 'c-101', customerType: 'member', maskedName: '김*코', grade: 'loyal', visitCount: 6, lastVisitedAt: '2026-11-28T10:00:00Z', recommendedVisitCount: 2, purged: false },
  { customerId: 'c-102', customerType: 'guest', maskedName: '이*우', grade: 'new', visitCount: 1, lastVisitedAt: '2026-11-27T09:30:00Z', recommendedVisitCount: 1, purged: false },
  { customerId: 'c-103', customerType: 'member', maskedName: '박**', grade: null, visitCount: 0, lastVisitedAt: null, recommendedVisitCount: 0, purged: false },
  { customerId: 'c-104', customerType: 'member', maskedName: '최*아', grade: 'regular', visitCount: 2, lastVisitedAt: '2026-11-20T11:00:00Z', recommendedVisitCount: 0, purged: false },
  { customerId: 'c-105', customerType: 'guest', maskedName: null, grade: 'regular', visitCount: 2, lastVisitedAt: '2026-10-02T08:00:00Z', recommendedVisitCount: 1, purged: true },
  { customerId: 'c-106', customerType: 'member', maskedName: '정*진', grade: 'at_risk', visitCount: 4, lastVisitedAt: '2026-09-10T12:00:00Z', recommendedVisitCount: 1, purged: false },
  { customerId: 'c-107', customerType: 'member', maskedName: '한*별', grade: 'loyal', visitCount: 3, lastVisitedAt: '2026-11-15T10:30:00Z', recommendedVisitCount: 3, purged: false },
  { customerId: 'c-108', customerType: 'guest', maskedName: '오*솔', grade: 'new', visitCount: 1, lastVisitedAt: '2026-11-10T07:00:00Z', recommendedVisitCount: 0, purged: false },
];

// 고객 카드의 우리 가게 방문(방문 처리된 예약만, 최근 방문부터)과 메모. 메모리에만 있다
const memos = new Map([['c-101', '창가 자리를 좋아하세요. 디카페인.']]);
function visitsOf(customer) {
  return Array.from({ length: customer.visitCount }, (_, i) => {
    const visitedAt = new Date(Date.parse(customer.lastVisitedAt) - i * 9 * 86400000).toISOString();
    return {
      reservationId: `${customer.customerId}-r${i + 1}`,
      reservationNo: `MK${customer.customerId.slice(2)}${i + 1}`,
      startAt: visitedAt,
      visitedAt,
      partySize: 2 + (i % 2),
      visitAmount: 12000 + i * 3500,
      fromRecommendation: i < customer.recommendedVisitCount,
    };
  });
}
function card(customer) {
  return { customer, memo: customer.purged ? null : (memos.get(customer.customerId) ?? null), visits: visitsOf(customer) };
}
function findOwnCustomer(id) {
  const blocked = rejectAnonymous();
  if (blocked) return { blocked };
  if (getMockAccount().role !== 'owner') return { blocked: errorResponse(403, 'forbidden_role', '사장님만 볼 수 있어요.') };
  const customer = CUSTOMERS.find((item) => item.customerId === id);
  return customer ? { customer } : { blocked: errorResponse(404, 'not_found', '찾을 수 없습니다.') };
}

export const customerHandlers = [
  // GET /api/v1/owner/customers?grade=&page=&size= (C10) — 사장님(내 가게)만
  http.get('/api/v1/owner/customers', ({ request }) => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    if (getMockAccount().role !== 'owner') return errorResponse(403, 'forbidden_role', '사장님만 볼 수 있어요.');
    const query = new URL(request.url).searchParams;
    const grade = query.get('grade');
    const page = Number(query.get('page') ?? 0);
    const size = Number(query.get('size') ?? 20);
    if ((grade && !GRADES.includes(grade)) || !Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100) {
      return errorResponse(400, 'invalid', '입력값을 확인해 주세요.');
    }
    const matched = grade ? CUSTOMERS.filter((customer) => customer.grade === grade) : CUSTOMERS;
    return HttpResponse.json({
      items: matched.slice(page * size, page * size + size),
      page,
      size,
      totalElements: matched.length,
      totalPages: Math.ceil(matched.length / size),
    });
  }),

  // GET /api/v1/owner/customers/{customerId} (C10) — 고객 카드
  http.get('/api/v1/owner/customers/:customerId', ({ params }) => {
    const { blocked, customer } = findOwnCustomer(params.customerId);
    return blocked ?? HttpResponse.json(card(customer));
  }),

  // PUT /api/v1/owner/customers/{customerId}/memo (C10) — 메모 쓰기 · 고치기(빈 값이면 지움)
  http.put('/api/v1/owner/customers/:customerId/memo', async (info) => {
    const csrf = rejectInvalidCsrf(info);
    if (csrf) return csrf;
    const { blocked, customer } = findOwnCustomer(info.params.customerId);
    if (blocked) return blocked;
    const body = await info.request.json().catch(() => null);
    if (!body || !('memo' in body)) return errorResponse(400, 'invalid', '입력값을 확인해 주세요.');
    if (customer.purged) return errorResponse(409, 'conflict', '정보가 파기된 비회원에게는 메모를 남길 수 없어요.');
    const memo = typeof body.memo === 'string' ? body.memo.trim() : '';
    if (memo.length > 500) return errorResponse(400, 'invalid', '메모는 500자까지 쓸 수 있어요.');
    if (memo) memos.set(customer.customerId, memo);
    else memos.delete(customer.customerId);
    return HttpResponse.json(card(customer));
  }),
];

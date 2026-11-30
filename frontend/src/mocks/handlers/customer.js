import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous } from '../responses.js';
import { getMockAccount } from '../session.js';

// CONTRACTS_API.md 「1」 고객 목록(C10)의 목. 목 사장님 가게의 손님만, 최근 예약 순.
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
];

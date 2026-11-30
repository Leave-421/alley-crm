import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous } from '../responses.js';
import { getMockAccount } from '../session.js';

// CONTRACTS_API.md 「1」 사장님 세그먼트 분석(C16)의 목. 네 묶음을 늘 같은 순서로 준다(없으면 0).
// 5명 미만 숨김을 적용하지 않는다(11-23 (2)) — 3명 · 0명 묶음도 그대로 보인다.

const SEGMENTS = [
  { segment: 'exclusive', customerCount: 12, visitCount: 19 },
  { segment: 'mostly', customerCount: 3, visitCount: 7 },
  { segment: 'sometimes', customerCount: 9, visitCount: 11 },
  { segment: 'rarely', customerCount: 0, visitCount: 0 },
];

export const segmentHandlers = [
  // GET /api/v1/owner/segments (C16) — 사장님(내 가게)만
  http.get('/api/v1/owner/segments', () => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    if (getMockAccount().role !== 'owner') return errorResponse(403, 'forbidden_role', '사장님만 볼 수 있어요.');
    return HttpResponse.json({ totalCustomers: SEGMENTS.reduce((sum, item) => sum + item.customerCount, 0), segments: SEGMENTS });
  }),
];

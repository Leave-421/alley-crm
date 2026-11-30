import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous, rejectInvalidCsrf } from '../responses.js';
import { getMockAccount } from '../session.js';

// CONTRACTS_API.md 「1」 정보 공유 설정(C11)의 목. 6개 항목, 처음에는 모두 켜짐. 이름 · 연락처 · 방문한 가게 목록은 필수(끌 수 없음).
// 메모리에만 있어서 새로고침하면 처음으로 돌아간다.

const ORDER = ['name', 'phone', 'visited_stores', 'party_size', 'visit_datetime', 'gender_age_group'];
const REQUIRED = new Set(['name', 'phone', 'visited_stores']);
let enabled = Object.fromEntries(ORDER.map((item) => [item, true]));

const policy = () => ({ items: ORDER.map((item) => ({ item, enabled: enabled[item], required: REQUIRED.has(item) })) });

function rejectNonAssociation() {
  return rejectAnonymous() ?? (getMockAccount().role === 'association' ? null : errorResponse(403, 'forbidden_role', '상인회만 할 수 있어요.'));
}

export const sharePolicyHandlers = [
  // GET /api/v1/association/share-policy (C11)
  http.get('/api/v1/association/share-policy', () => rejectNonAssociation() ?? HttpResponse.json(policy())),

  // PUT /api/v1/association/share-policy/{item} (C11)
  http.put('/api/v1/association/share-policy/:item', async (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonAssociation();
    if (blocked) return blocked;
    const { item } = info.params;
    const body = await info.request.json().catch(() => null);
    if (!ORDER.includes(item) || typeof body?.enabled !== 'boolean') return errorResponse(400, 'invalid', '입력값을 확인해 주세요.');
    if (REQUIRED.has(item) && body.enabled === false) return errorResponse(409, 'conflict', '필수 공유 항목은 끌 수 없어요.');
    enabled = { ...enabled, [item]: body.enabled };
    return HttpResponse.json(policy());
  }),
];

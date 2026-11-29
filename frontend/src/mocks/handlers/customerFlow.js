import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous } from '../responses.js';
import { getMockAccount } from '../session.js';

// CONTRACTS_API.md 「1」 사장님 손님 흐름(C17)의 목. 묶음 숫자만, 1 ~ 4명은 숨김({ count: null, belowMinimum: true }).
// 순서: 보이는 묶음 많은 순 → 숨긴 묶음은 뒤에 가게 ID 순. 값은 화면 확인용 고정 예시(시드 가게).

const shown = (count) => ({ count, belowMinimum: false });
const HIDDEN = Object.freeze({ count: null, belowMinimum: true });

const INBOUND = [
  { storeId: 'S01', storeName: '아침볕 커피', moves: shown(12) },
  { storeId: 'S06', storeName: '골목 국수', moves: shown(7) },
  { storeId: 'S13', storeName: '흙손 도예공방', moves: shown(5) },
  { storeId: 'S03', storeName: '든든한 백반', moves: HIDDEN },
  { storeId: 'S11', storeName: '달빛 포차', moves: HIDDEN },
];

const OUTBOUND = [
  { storeId: 'S15', storeName: '실과 바늘', moves: shown(8) },
  { storeId: 'S09', storeName: '화덕 한 판', moves: shown(6) },
  { storeId: 'S14', storeName: '골목 끝 맥주집', moves: HIDDEN },
];

export const customerFlowHandlers = [
  // GET /api/v1/owner/customer-flows (C17) — 사장님(내 가게)만
  http.get('/api/v1/owner/customer-flows', () => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    if (getMockAccount().role !== 'owner') return errorResponse(403, 'forbidden_role', '사장님만 볼 수 있어요.');
    return HttpResponse.json({ inbound: INBOUND, outbound: OUTBOUND });
  }),
];

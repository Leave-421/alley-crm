import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous } from '../responses.js';
import { getMockAccount } from '../session.js';
import { MOCK_STORES } from '@/map/storeCatalog.js';

// CONTRACTS_API.md 「1」 상인회 가게 성과 비교(C19)의 목. 값은 화면 확인용 고정 예시.
// 칸마다 고유 손님이 1 ~ 4명이면 숫자를 모두 null로 숨긴다(belowMinimum: true). 수락률은 숨기지 않는다.

const HIDDEN_RESERVATIONS = { total: null, visited: null, canceled: null, cancelRate: null, cancelRateByReason: null, belowMinimum: true };
const HIDDEN_REVISIT = { customers: null, revisitedCustomers: null, rate: null, belowMinimum: true };
/** 고유 손님 1 ~ 4명이면 숨긴 값, 아니면 보이는 값 */
const hideFew = (n, shown, hidden) => (n > 0 && n < 5 ? hidden : shown(n));
const round4 = (value) => Math.round(value * 10000) / 10000;

function sample(i) {
  const visited = [40, 3, 22, 0, 31, 12, 2, 45, 18, 9, 27, 20, 4, 15, 8][i] ?? 0;
  const canceled = Math.round(visited / 4);
  const decided = visited + canceled;
  const customerCanceled = Math.ceil(canceled / 2);
  const storeRejected = Math.floor((canceled - customerCanceled) / 2);
  const autoCanceled = canceled - customerCanceled - storeRejected;
  const rate = (n) => (decided === 0 ? null : round4(n / decided));
  const fewPeople = visited > 0 && visited < 5;
  return {
    reservations: fewPeople
      ? HIDDEN_RESERVATIONS
      : {
          total: decided + 2,
          visited,
          canceled,
          cancelRate: rate(canceled),
          cancelRateByReason: decided === 0 ? null : { customerCanceled: rate(customerCanceled), storeRejected: rate(storeRejected), autoCanceled: rate(autoCanceled) },
          belowMinimum: false,
        },
    referral: {
      sent: hideFew((i * 3) % 11, (n) => ({ count: n, belowMinimum: false }), { count: null, belowMinimum: true }),
      received: hideFew((i * 5) % 13, (n) => ({ count: n, feePaid: n * 520, belowMinimum: false }), { count: null, feePaid: null, belowMinimum: true }),
    },
    revisit: fewPeople ? HIDDEN_REVISIT : { customers: visited, revisitedCustomers: Math.floor(visited * 0.2), rate: visited === 0 ? null : round4(Math.floor(visited * 0.2) / visited), belowMinimum: false },
    acceptance: i === 3 ? { shownProposals: 0, acceptedProposals: 0, rate: null } : { shownProposals: 20 + i, acceptedProposals: i % 5, rate: round4((i % 5) / (20 + i)) },
  };
}

export const storePerformanceHandlers = [
  // GET /api/v1/association/store-performance (C19) — 상인회만(자기 권역)
  http.get('/api/v1/association/store-performance', () => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    if (getMockAccount().role !== 'association') return errorResponse(403, 'forbidden_role', '상인회만 볼 수 있어요.');
    const stores = MOCK_STORES.map((store, i) => ({ storeId: store.id, storeName: store.name, ...sample(i) })).sort((a, b) =>
      a.storeName.localeCompare(b.storeName, 'ko'),
    );
    return HttpResponse.json({ revisitDays: 60, stores });
  }),
];

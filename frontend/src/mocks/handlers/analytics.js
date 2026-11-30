import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous } from '../responses.js';
import { getMockAccount } from '../session.js';
import { MOCK_STORES } from '@/map/storeCatalog.js';

// CONTRACTS_API.md 「1」 상인회 방문 흐름(C20) · 성공 지표(C18)의 목. 숫자 묶음은 5명 미만이면 숨긴다({ count: null, belowMinimum: true }).
// 값은 화면 확인용 고정 예시(같은 가게 쌍은 늘 같은 값).

const MIN_PEOPLE = 5;

/** 고정 예시 숫자(0 · 1 ~ 4(숨김) · 5 이상이 섞이게) */
function sampleCount(a, b, salt) {
  // 목업 지도처럼 선이 20 ~ 30개쯤 되게 대부분은 0
  const seed = (a * 7 + b * 13 + salt * 29) % 37;
  if (seed < 30) return 0;
  if (seed < 32) return 1 + (seed % 4);
  return 5 + ((a + b + seed) * 7) % 40;
}

const group = (count) => (count > 0 && count < MIN_PEOPLE ? { count: null, belowMinimum: true } : { count, belowMinimum: false });

function mockLinks() {
  const links = [];
  MOCK_STORES.forEach((from, i) => {
    MOCK_STORES.forEach((to, j) => {
      if (i === j) return;
      const moves = sampleCount(i, j, 1);
      const exposures = sampleCount(j, i, 2) * 3;
      if (moves === 0 && exposures === 0) return;
      links.push({ fromStoreId: from.id, toStoreId: to.id, moves: group(moves), exposures: group(exposures) });
    });
  });
  return links;
}

export const analyticsHandlers = [
  // GET /api/v1/association/visit-flows (C20) — 상인회만(자기 권역)
  http.get('/api/v1/association/visit-flows', () => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    if (getMockAccount().role !== 'association') return errorResponse(403, 'forbidden_role', '상인회만 볼 수 있어요.');
    const links = mockLinks();
    const top = links
      .filter((link) => !link.moves.belowMinimum && link.moves.count > 0)
      .sort((a, b) => b.moves.count - a.moves.count || a.fromStoreId.localeCompare(b.fromStoreId) || a.toStoreId.localeCompare(b.toStoreId))
      .slice(0, 3);
    return HttpResponse.json({ links, top });
  }),
  // GET /api/v1/association/success-metrics?month= (C18) — 상인회만(자기 권역)
  http.get('/api/v1/association/success-metrics', ({ request }) => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    if (getMockAccount().role !== 'association') return errorResponse(403, 'forbidden_role', '상인회만 볼 수 있어요.');
    const month = new URL(request.url).searchParams.get('month') ?? '2026-11';
    if (!/^\d{4}-(0[1-9]|1[0-2])$/.test(month)) return errorResponse(400, 'invalid', '달을 확인해 주세요.');
    const revisit = (customers, revisited) =>
      customers > 0 && customers < MIN_PEOPLE
        ? { customers: null, revisitedCustomers: null, rate: null, belowMinimum: true }
        : { customers, revisitedCustomers: revisited, rate: customers === 0 ? null : Math.round((revisited / customers) * 10000) / 10000, belowMinimum: false };
    const stores = MOCK_STORES.map((store, i) => {
      const customers = [42, 3, 18, 0, 25, 9, 2, 31, 12, 7, 20, 15, 4, 11, 6][i] ?? 0;
      return { storeId: store.id, storeName: store.name, revisit: revisit(customers, Math.floor(customers * 0.3)) };
    }).sort((a, b) => a.storeName.localeCompare(b.storeName, 'ko'));
    return HttpResponse.json({
      acceptance: { shownProposals: 200, acceptedProposals: 30, rate: 0.15 },
      revisit: { revisitDays: 60, region: revisit(205, 61), stores },
      referralFee: { month, amount: month === '2026-11' ? 34728 : 40776 },
      // 권역 취소율(#394): 전체 기간, C19 reservations와 같은 모양. 예약한 손님 1 ~ 4명이면 모두 null · belowMinimum
      cancellation: {
        total: 812, visited: 640, canceled: 151, cancelRate: 0.1909,
        cancelRateByReason: { customerCanceled: 0.1188, storeRejected: 0.0455, autoCanceled: 0.0265 },
        canceledByReason: { customerCanceled: 94, storeRejected: 36, autoCanceled: 21 },
        belowMinimum: false,
      },
    });
  }),
];

import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous } from '../responses.js';
import { getMockAccount } from '../session.js';

// CONTRACTS_API.md 「1」 추가 지표 · 쿠폰 지표(C21)의 목. 값은 화면 확인용 고정 예시, 두 경로의 모양이 같다.
// 상인회: 이동 · 업종별 이동 · 시간대별 칸 · 쿠폰 묶음마다 고유 손님 1 ~ 4명이면 숫자를 null로 숨긴다(belowMinimum: true).
// 사장님: 다른 가게가 섞이는 이동만 숨기고, 내 가게만의 숫자는 숨기지 않는다. associationCoupons는 상인회만(사장님 null).

const HIDDEN_MOVE = { moves: null, ratio: null, belowMinimum: true };

/** 시간대별 예약: 예약이 있는 칸만, 요일(1 월 ~ 7 일) · 시 순서 */
function hourly(scale, hideSmall) {
  const cells = [];
  for (let day = 1; day <= 7; day += 1) {
    for (const hour of [11, 12, 13, 18, 19, 20]) {
      const weekend = day >= 6 ? 2 : 1;
      const reservations = Math.round(((hour === 12 || hour === 19 ? 6 : 3) * weekend * scale) / 2);
      if (reservations === 0) continue;
      const few = reservations < 5;
      cells.push(hideSmall && few ? { dayOfWeek: day, hour, reservations: null, belowMinimum: true } : { dayOfWeek: day, hour, reservations, belowMinimum: false });
    }
  }
  return cells;
}

function ownerMetrics() {
  return {
    funnel: { clicks: 128, exposures: 342, reservations: 57, visits: 41 },
    recommendationConversion: { exposedPairs: 210, convertedPairs: 18, rate: 0.0857 },
    confirmedMoves: { count: 12, belowMinimum: false },
    categoryMoves: [
      { fromCategory: 'cafe', toCategory: 'dessert', moves: 8, ratio: 0.6667, belowMinimum: false },
      { fromCategory: 'restaurant', toCategory: 'cafe', ...HIDDEN_MOVE },
    ],
    hourlyReservations: hourly(1, false),
    storeCoupons: { downloads: 24, applied: 15, applyRate: 0.625, expired: 4, expireRate: 0.1667, appliedVisited: 11, visitCompletionRate: 0.7333, used: 11, belowMinimum: false },
    associationCoupons: null,
  };
}

function associationMetrics() {
  return {
    funnel: { clicks: 1840, exposures: 5210, reservations: 812, visits: 640 },
    recommendationConversion: { exposedPairs: 2980, convertedPairs: 233, rate: 0.0782 },
    confirmedMoves: { count: 186, belowMinimum: false },
    categoryMoves: [
      { fromCategory: 'cafe', toCategory: 'dessert', moves: 42, ratio: 0.2258, belowMinimum: false },
      { fromCategory: 'pub', toCategory: 'restaurant', ...HIDDEN_MOVE },
      { fromCategory: 'restaurant', toCategory: 'cafe', moves: 61, ratio: 0.328, belowMinimum: false },
      { fromCategory: 'workshop', toCategory: 'cafe', moves: 9, ratio: 0.0484, belowMinimum: false },
    ],
    hourlyReservations: hourly(1.5, true),
    storeCoupons: { downloads: 310, applied: 174, applyRate: 0.5613, expired: 61, expireRate: 0.1968, appliedVisited: 139, visitCompletionRate: 0.7989, used: 139, belowMinimum: false },
    associationCoupons: { downloads: null, applied: null, applyRate: null, expired: null, expireRate: null, appliedVisited: null, visitCompletionRate: null, used: null, belowMinimum: true },
  };
}

export const extraMetricsHandlers = [
  // GET /api/v1/owner/extra-metrics (C21) — 사장님(내 가게)만
  http.get('/api/v1/owner/extra-metrics', () => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    if (getMockAccount().role !== 'owner') return errorResponse(403, 'forbidden_role', '사장님만 볼 수 있어요.');
    return HttpResponse.json(ownerMetrics());
  }),

  // GET /api/v1/association/extra-metrics (C21) — 상인회(권역)만
  http.get('/api/v1/association/extra-metrics', () => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    if (getMockAccount().role !== 'association') return errorResponse(403, 'forbidden_role', '상인회만 볼 수 있어요.');
    return HttpResponse.json(associationMetrics());
  }),
];

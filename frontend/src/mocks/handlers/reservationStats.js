import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous } from '../responses.js';
import { getMockAccount } from '../session.js';

// CONTRACTS_API.md 「1」 사장님 예약 · 취소 분석(#394)의 목. 값은 화면 확인용 고정 예시.
// 기간은 운영 시간대 날짜 기준, 주는 월 ~ 일, from · to는 둘 다 포함. 우리 가게 숫자라 reservations는 숨기지 않는다.
// revisit은 기간과 관계없는 전체 기간 값(1 ~ 4명이면 숨김).

const PERIODS = ['week', 'month'];
const round4 = (value) => Math.round(value * 10000) / 10000;

/** 운영 시간대(Asia/Seoul) 오늘 날짜 'YYYY-MM-DD' */
function seoulToday() {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' }).format(new Date());
}

/** 이번 주(월 ~ 일) · 이번 달(1일 ~ 말일)의 첫날 · 마지막 날 */
function rangeOf(period) {
  const [y, m, d] = seoulToday().split('-').map(Number);
  const today = new Date(Date.UTC(y, m - 1, d));
  const key = (date) => date.toISOString().slice(0, 10);
  if (period === 'week') {
    const back = (today.getUTCDay() + 6) % 7; // 월요일까지 며칠
    const from = new Date(today.getTime() - back * 86400000);
    return { from: key(from), to: key(new Date(from.getTime() + 6 * 86400000)) };
  }
  return { from: key(new Date(Date.UTC(y, m - 1, 1))), to: key(new Date(Date.UTC(y, m, 0))) };
}

function reservationsOf(period) {
  const [visited, byReason, pending] = period === 'week' ? [18, { customerCanceled: 2, storeRejected: 1, autoCanceled: 1 }, 6] : [71, { customerCanceled: 9, storeRejected: 3, autoCanceled: 2 }, 11];
  const canceled = byReason.customerCanceled + byReason.storeRejected + byReason.autoCanceled;
  const decided = visited + canceled;
  const rate = (n) => (decided === 0 ? null : round4(n / decided));
  return {
    total: decided + pending,
    visited,
    canceled,
    cancelRate: rate(canceled),
    cancelRateByReason: { customerCanceled: rate(byReason.customerCanceled), storeRejected: rate(byReason.storeRejected), autoCanceled: rate(byReason.autoCanceled) },
    canceledByReason: byReason,
    belowMinimum: false,
  };
}

export const reservationStatsHandlers = [
  // GET /api/v1/owner/reservation-stats?period=week|month (#394) — 사장님(내 가게)만
  http.get('/api/v1/owner/reservation-stats', ({ request }) => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    if (getMockAccount().role !== 'owner') return errorResponse(403, 'forbidden_role', '사장님만 볼 수 있어요.');
    const period = new URL(request.url).searchParams.get('period') ?? 'month';
    if (!PERIODS.includes(period)) return errorResponse(400, 'invalid', '입력값을 확인해 주세요.');
    return HttpResponse.json({
      period,
      ...rangeOf(period),
      reservations: reservationsOf(period),
      revisitDays: 60,
      revisit: { customers: 48, revisitedCustomers: 11, rate: round4(11 / 48), belowMinimum: false },
    });
  }),
];

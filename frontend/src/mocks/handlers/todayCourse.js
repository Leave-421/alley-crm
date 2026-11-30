import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectInvalidCsrf } from '../responses.js';
import { MOCK_STORES } from '@/map/storeCatalog.js';
import { hasMockCouponOffer } from './coupon.js';

// CONTRACTS_API.md 3.7 오늘의 코스(E10) · 3.3 오늘의 코스 노출 · 클릭 기록(E3)의 목.
// 코스는 화면 확인용 고정 예시(시드 가게, 첫 가게가 서로 다름). 칸(요일 구분 × 시간대)은 지금 시각(Asia/Seoul)으로 정한다.

const COURSES = [
  ['1', '3', '4'], // 아침볕 커피 → 든든한 백반 → 책갈피 서점
  ['6', '8', '10'], // 골목 국수 → 구름 디저트 → 작은 서랍
  ['11', '12', '14'], // 달빛 포차 → 숯불 한 상 → 골목 끝 맥주집
];
const DAY_TYPES = ['weekday', 'weekend'];
const TIME_BANDS = ['night', 'morning', 'lunch', 'afternoon', 'evening', 'late'];

/** 지금 칸: 서울 요일(토 · 일 = 주말) × 시간대(00 · 06 · 11 · 14 · 17 · 21시 경계, CONTRACTS.md 「3」) */
function currentCell() {
  const parts = Object.fromEntries(
    new Intl.DateTimeFormat('en-US', { timeZone: 'Asia/Seoul', weekday: 'short', hour: '2-digit', hourCycle: 'h23' }).formatToParts(new Date()).map((p) => [p.type, p.value]),
  );
  const hour = Number(parts.hour);
  const timeBand = hour < 6 ? 'night' : hour < 11 ? 'morning' : hour < 14 ? 'lunch' : hour < 17 ? 'afternoon' : hour < 21 ? 'evening' : 'late';
  return { dayType: parts.weekday === 'Sat' || parts.weekday === 'Sun' ? 'weekend' : 'weekday', timeBand };
}

const toStore = (id) => {
  const s = MOCK_STORES.find((store) => store.id === id);
  return { id: s.id, name: s.name, category: s.category, alley: s.alley, mapX: s.mapX, mapY: s.mapY };
};

export const todayCourseHandlers = [
  // GET /api/v1/today-courses?regionId= (3.7) — 누구나, 기록 없음, 최대 3개
  http.get('/api/v1/today-courses', ({ request }) => {
    const regionId = new URL(request.url).searchParams.get('regionId');
    if (!regionId) return errorResponse(400, 'invalid', '권역을 확인해 주세요.');
    if (regionId !== '1') return errorResponse(404, 'not_found', '권역을 찾을 수 없어요.');
    const items = COURSES.map((ids, i) => ({ rank: i + 1, stores: ids.map(toStore), badge: 'visit_data', couponStoreCount: ids.filter(hasMockCouponOffer).length }));
    return HttpResponse.json({ ...currentCell(), items }, { headers: { 'Cache-Control': 'no-store' } });
  }),

  // POST /api/v1/store-clicks (3.3) — 누구나, 지도에서 가게를 눌러 확대할 때, 204
  http.post('/api/v1/store-clicks', async (info) => {
    const csrf = rejectInvalidCsrf(info);
    if (csrf) return csrf;
    const body = await info.request.json().catch(() => null);
    if (typeof body?.storeId !== 'string' || !/^\d+$/.test(body.storeId)) return errorResponse(400, 'invalid', '가게를 확인해 주세요.');
    if (!MOCK_STORES.some((store) => store.id === body.storeId)) return errorResponse(404, 'not_found', '가게를 찾을 수 없어요.');
    return new HttpResponse(null, { status: 204 });
  }),

  // POST /api/v1/course-previews (3.3) — 누구나, 노출 · 클릭 기록, 204
  http.post('/api/v1/course-previews', async (info) => {
    const csrf = rejectInvalidCsrf(info);
    if (csrf) return csrf;
    const body = await info.request.json().catch(() => null);
    const ids = body?.storeIds;
    const valid =
      ['impression', 'click'].includes(body?.type) &&
      DAY_TYPES.includes(body?.dayType) &&
      TIME_BANDS.includes(body?.timeBand) &&
      Array.isArray(ids) &&
      ids.length === 3 &&
      new Set(ids).size === 3;
    if (!valid) return errorResponse(400, 'invalid', '기록 값을 확인해 주세요.');
    if (!ids.every((id) => MOCK_STORES.some((store) => store.id === id))) return errorResponse(404, 'not_found', '가게를 찾을 수 없어요.');
    return new HttpResponse(null, { status: 204 });
  }),
];

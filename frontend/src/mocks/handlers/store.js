import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous, rejectInvalidCsrf } from '../responses.js';
import { getMockAccount } from '../session.js';
import { MOCK_STORES } from '@/map/storeCatalog.js';
import { clearMockClosure, mockEffectiveStatus } from './ownerClosure.js'; // 실제 영업 상태 · 운영 중단 때 휴업 일정 비우기(C26)

// CONTRACTS_API.md 「1」의 가게 가입(C5) · 가게 목록 · 위치(C6) · 사장님 내 가게(C22) 목. 계정(C2) 목은 account.js.
// 목 사장님 계정의 가게는 storeId '3'(account.js).
// 목 권역은 '1' 하나(목 상인회 계정의 regionId). 상태는 메모리에만 있어서 새로고침하면 처음으로 돌아간다.

const MOCK_REGION_ID = '1';
const ALLEYS = ['front_gate', 'center', 'back_street'];
const JOIN_STATUSES = ['requested', 'approved', 'rejected', 'withdraw_requested', 'withdrawn'];

const store = (id, name, category, alley, extra = {}) => ({
  id,
  regionId: MOCK_REGION_ID,
  name,
  category,
  alley,
  mapX: null,
  mapY: null,
  realLat: null,
  realLng: null,
  address: null,
  openTime: '11:00',
  closeTime: '21:00',
  closedDays: [],
  businessStatus: 'open',
  reservationEnabled: true,
  closure: null,
  joinStatus: 'approved',
  ...extra,
});

// 참여 가게 = 시드 15곳(ID '1' ~ '15', storeCatalog의 MOCK_STORES와 같은 값). 손님 골목 · 추천 · 예약 목이 같은 ID를 쓴다(#344)
let stores = [
  ...MOCK_STORES.map(({ id, name, category, alley, mapX, mapY, address, openTime, closeTime, closedDays }) =>
    store(id, name, category, alley, { mapX, mapY, address, openTime, closeTime, closedDays: [...closedDays] }),
  ),
  // 가입 신청 · 거절 가게(참여 가게 목록에는 나오지 않음). 신청 시각 순
  store('16', '새벽 베이커리', 'dessert', 'center', { joinStatus: 'requested', openTime: '07:00', closeTime: '19:00', closedDays: ['tue'] }),
  store('17', '책방 오후', 'bookstore', 'back_street', { joinStatus: 'requested', openTime: '12:00', closeTime: '21:00' }),
  store('18', '반짝 소품', 'gift_shop', 'front_gate', { joinStatus: 'rejected' }),
];

// 손님 화면 시연용 영업 상태 사례(C26 #490 가게 응답 모양): 휴업 예정 · 유한 휴업 중 · 종료 예정일 지남(재개 지연) · 운영 중단.
// 날짜는 목을 연 날 기준이라 새로고침하면 그날 기준으로 다시 계산한다.
const KST_OFFSET_MS = 9 * 60 * 60 * 1000;
const kstDay = (days) => new Date(Date.now() + KST_OFFSET_MS + days * 86_400_000).toISOString().slice(0, 10);
const DEMO_STATUS = {
  11: { businessStatus: 'paused', closure: { phase: 'overdue', startDate: kstDay(-4), expectedEndDate: kstDay(-1), notice: '사장님이 영업을 다시 시작하면 예약할 수 있어요.\n재료 수급 문제로 쉬고 있어요.' } },
  12: { businessStatus: 'open', closure: { phase: 'scheduled', startDate: kstDay(3), expectedEndDate: kstDay(5), notice: '내부 공사로 쉬어요' } },
  13: { businessStatus: 'paused', closure: { phase: 'active', startDate: kstDay(-1), expectedEndDate: kstDay(2), notice: null } },
  14: { businessStatus: 'closed', closure: null },
};
stores = stores.map((item) => (item.id in DEMO_STATUS ? { ...item, ...DEMO_STATUS[item.id] } : item));

// 탈퇴 신청 가게(C7): 참여 가게로 그대로 운영된다. 상인회 A-09 목록에 나온다
// withdrawRequestedAt: 신청 시각(#380). 가게 15는 칸이 생기기 전(#373) 신청이라 null인 예
const WITHDRAW_REQUESTED_AT = { 4: '2026-11-27T01:00:00Z', 15: null };
stores = stores.map((item) => (item.id in WITHDRAW_REQUESTED_AT ? { ...item, joinStatus: 'withdraw_requested', withdrawRequestedAt: WITHDRAW_REQUESTED_AT[item.id] } : item));

// 최종 탈퇴 조건(C7 후속 2 #401 · #434): ① 남은 신청 · 확정 예약 없음 ② 그 가게 예약이 있는 달 · 소개 수수료를 낸 달 정산이 모두 확정.
// 월 정산 목(settlement.js)의 확정 전 달(2026-11)과 맞춘 고정 값. 탈퇴 신청은 언제나 받고 두 조건은 처리 때만 본다.
const UNSETTLED_STORE_IDS = new Set(['2', '3', '4']);
const OPEN_RESERVATIONS = { 3: 2, 4: 1 };

/** 남은 예약 · 달별 소개 수수료: 예약이 있는 달 · 수수료를 낸 달마다, 달 순. 수수료가 없는 달은 fee 0. 5의 배수 가게는 예약 · 수수료가 없다 */
function feesOf(id) {
  const n = Number(id);
  const openReservationCount = OPEN_RESERVATIONS[id] ?? 0;
  if (n % 5 === 0) return { openReservationCount, items: [] };
  const items = [
    { month: '2026-09', fee: 0, confirmed: true }, // 예약은 있었지만 소개 수수료가 없는 달
    { month: '2026-10', fee: 1200 + n * 130, confirmed: true },
  ];
  if (UNSETTLED_STORE_IDS.has(id)) items.push({ month: '2026-11', fee: n === 4 ? 0 : 900 + n * 210, confirmed: false });
  return { openReservationCount, items };
}

const isParticipating = (item) => item.joinStatus === 'approved' || item.joinStatus === 'withdraw_requested';

/** 그 날짜(KST)에 새 예약을 받는지 — 서버의 날짜 접수 판단(StoreDayRule)을 목에서 흉내 낸다. 예약 가능 기간은 보지 않는다 */
export function mockAcceptsOn(id, date) {
  const item = stores.find((candidate) => candidate.id === id);
  if (!item) return true;
  if (item.businessStatus === 'closed' || item.reservationEnabled === false) return false;
  const { closure } = item;
  if (!closure) return true;
  if (closure.phase === 'overdue') return false;
  if (date < closure.startDate) return true;
  return closure.expectedEndDate != null && date > closure.expectedEndDate; // 무기한이면 시작일 뒤 모든 날 막힘
}

/** reservable: 오늘 포함 7일 안에 접수 가능한 날이 하루라도 있으면 true(빈 슬롯은 보장하지 않는다) */
function toStore(item) {
  const reservable = Array.from({ length: 7 }, (_, index) => kstDay(index)).some((day) => mockAcceptsOn(item.id, day));
  return { ...item, closure: item.closure ?? null, reservable };
}

function toStoreJoin(item) {
  const { id, regionId, name, category, alley, openTime, closeTime, closedDays, joinStatus } = item;
  return { storeId: id, regionId, name, category, alley, openTime, closeTime, closedDays, joinStatus, withdrawRequestedAt: item.withdrawRequestedAt ?? null };
}

/** 상인회 API의 역할 검사: 로그인 안 함 401, 상인회가 아니면 403 forbidden_role. 통과하면 null. */
function rejectNonAssociation() {
  return (
    rejectAnonymous() ??
    (getMockAccount().role === 'association' ? null : errorResponse(403, 'forbidden_role', '상인회만 쓸 수 있어요.'))
  );
}

/** 위치 칸: null 또는 −999.9999 ~ 999.9999, 소수 넷째 자리까지 */
const isMapValue = (value) =>
  value === null ||
  (typeof value === 'number' && Math.abs(value) <= 999.9999 && Math.abs(Math.round(value * 10_000) - value * 10_000) < 1e-6);

/**
 * 사장님 내 가게(C22)의 검사: 로그인 안 함 401, 사장님이 아니거나 가게가 승인 전 · 거절이면 403 forbidden_role.
 * 통과하면 { store }, 막히면 { blocked }.
 */
function ownApprovedStore() {
  const blocked = rejectAnonymous();
  if (blocked) return { blocked };
  const account = getMockAccount();
  const store = account.role === 'owner' ? stores.find((item) => item.id === account.storeId) : null;
  if (!store || !isParticipating(store)) return { blocked: errorResponse(403, 'forbidden_role', '승인된 가게의 사장님만 쓸 수 있어요.') };
  return { store };
}

const BUSINESS_STATUSES = ['open', 'paused', 'closed'];
const WEEKDAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'];
const HOURS_TIME = /^([01]\d|2[0-3]):[0-5]\d$/;

function decideJoin(nextStatus) {
  return (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonAssociation();
    if (blocked) return blocked;
    const found = stores.find((item) => item.id === info.params.storeId && item.regionId === getMockAccount().regionId);
    if (!found) return errorResponse(404, 'not_found', '가게를 찾을 수 없어요.');
    if (found.joinStatus !== 'requested') return errorResponse(409, 'conflict', '이미 처리된 가입 신청이에요.');
    const updated = { ...found, joinStatus: nextStatus };
    stores = stores.map((item) => (item.id === found.id ? updated : item));
    return HttpResponse.json(toStoreJoin(updated));
  };
}

function withdrawStoreHandler(info) {
  const blocked = rejectInvalidCsrf(info) ?? rejectNonAssociation();
  if (blocked) return blocked;
  const found = stores.find((item) => item.id === info.params.storeId && item.regionId === getMockAccount().regionId);
  if (!found) return errorResponse(404, 'not_found', '가게를 찾을 수 없어요.');
  if (found.joinStatus !== 'withdraw_requested') return errorResponse(409, 'conflict', '탈퇴 신청 상태가 아니에요.');
  const { openReservationCount, items } = feesOf(found.id);
  if (openReservationCount > 0) return errorResponse(409, 'conflict', `남은 신청 · 확정 예약이 ${openReservationCount}건 있어 탈퇴를 처리할 수 없어요.`);
  if (items.some((item) => !item.confirmed)) return errorResponse(409, 'conflict', '정산이 확정되지 않은 달이 있어 탈퇴를 처리할 수 없어요.');
  const updated = { ...found, joinStatus: 'withdrawn' };
  stores = stores.map((item) => (item.id === found.id ? updated : item));
  return HttpResponse.json(toStoreJoin(updated));
}

function requestWithdrawalHandler(info) {
  const blocked = rejectInvalidCsrf(info) ?? rejectAnonymous();
  if (blocked) return blocked;
  const account = getMockAccount();
  if (account.role !== 'owner') return errorResponse(403, 'forbidden_role', '사장님만 할 수 있어요.');
  const found = stores.find((item) => item.id === account.storeId);
  if (!found || found.joinStatus !== 'approved') return errorResponse(409, 'conflict', found?.joinStatus === 'withdraw_requested' ? '이미 탈퇴를 신청했어요.' : '승인된 가게가 아니에요.');
  const updated = { ...found, joinStatus: 'withdraw_requested', withdrawRequestedAt: new Date().toISOString() };
  stores = stores.map((item) => (item.id === found.id ? updated : item));
  return HttpResponse.json(toStoreJoin(updated));
}

export const storeHandlers = [
  // GET /api/v1/owner/store (C22) — 로그인한 사장님의 승인된 가게
  http.get('/api/v1/owner/store', () => {
    const { blocked, store: own } = ownApprovedStore();
    return blocked ?? HttpResponse.json(toStore({ ...own, businessStatus: mockEffectiveStatus() })); // 실제 상태(휴업 일정 반영, C26)
  }),

  // PUT /api/v1/owner/store/status (C22) — 영업 상태 · 예약 받기, 둘 다 필수
  http.put('/api/v1/owner/store/status', async (info) => {
    const csrf = rejectInvalidCsrf(info);
    if (csrf) return csrf;
    const { blocked, store: own } = ownApprovedStore();
    if (blocked) return blocked;
    const body = await info.request.json().catch(() => null);
    if (!BUSINESS_STATUSES.includes(body?.businessStatus) || typeof body?.reservationEnabled !== 'boolean') {
      return errorResponse(400, 'invalid', '영업 상태와 예약 받기를 확인해 주세요.');
    }
    // C26: 실제 상태 기준으로 새 휴업 · 실제 휴업 중 영업 전환은 409(휴업 일정 API로). 같은 상태면 예약 받기만 바꾼다
    const actual = mockEffectiveStatus();
    if (body.businessStatus === 'paused' && actual !== 'paused') return errorResponse(409, 'conflict', '휴업은 휴업 일정에서 기간과 함께 정해요.');
    if (body.businessStatus === 'open' && actual === 'paused') return errorResponse(409, 'conflict', '휴업 중에는 영업 재개로 다시 열어요.');
    const nextStatus = body.businessStatus === actual ? own.businessStatus : body.businessStatus;
    if (body.businessStatus === 'closed' && actual !== 'closed') clearMockClosure();
    const updated = { ...own, businessStatus: nextStatus, reservationEnabled: body.reservationEnabled };
    stores = stores.map((item) => (item.id === own.id ? updated : item));
    return HttpResponse.json(toStore({ ...updated, businessStatus: mockEffectiveStatus() }));
  }),

  // PUT /api/v1/owner/store/hours (C22) — 영업시간 · 휴무일. 규칙은 StoreJoinInfo와 같고 휴무일은 요일 순(mon → sun)으로 저장
  http.put('/api/v1/owner/store/hours', async (info) => {
    const csrf = rejectInvalidCsrf(info);
    if (csrf) return csrf;
    const { blocked, store: own } = ownApprovedStore();
    if (blocked) return blocked;
    const body = await info.request.json().catch(() => null);
    const closedDays = body?.closedDays ?? [];
    const validTimes = HOURS_TIME.test(body?.openTime ?? '') && HOURS_TIME.test(body?.closeTime ?? '') && body.openTime < body.closeTime;
    const validDays = Array.isArray(closedDays) && closedDays.every((day) => WEEKDAYS.includes(day)) && new Set(closedDays).size === closedDays.length;
    if (!validTimes || !validDays) return errorResponse(400, 'invalid', '영업시간과 휴무일을 확인해 주세요.');
    const updated = { ...own, openTime: body.openTime, closeTime: body.closeTime, closedDays: WEEKDAYS.filter((day) => closedDays.includes(day)) };
    stores = stores.map((item) => (item.id === own.id ? updated : item));
    return HttpResponse.json(toStore(updated));
  }),

  // GET /api/v1/stores?regionId= (C6) — 누구나. 참여 가게만, ID순
  http.get('/api/v1/stores', ({ request }) => {
    const regionId = new URL(request.url).searchParams.get('regionId');
    if (!regionId) return errorResponse(400, 'invalid', '권역을 확인해 주세요.');
    if (regionId !== MOCK_REGION_ID) return errorResponse(404, 'not_found', '권역을 찾을 수 없어요.');
    return HttpResponse.json({ items: stores.filter(isParticipating).map(toStore) });
  }),

  // PUT /api/v1/stores/{storeId}/location (C6) — 상인회, 자기 권역 가게만
  http.put('/api/v1/stores/:storeId/location', async (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonAssociation();
    if (blocked) return blocked;
    const found = stores.find((item) => item.id === info.params.storeId && item.regionId === getMockAccount().regionId);
    if (!found) return errorResponse(404, 'not_found', '가게를 찾을 수 없어요.');
    const body = await info.request.json().catch(() => null);
    const address = body?.address ?? null;
    const valid =
      body &&
      (address === null || (typeof address === 'string' && address.length <= 200)) &&
      ALLEYS.includes(body.alley) &&
      isMapValue(body.mapX ?? null) &&
      isMapValue(body.mapY ?? null);
    if (!valid) return errorResponse(400, 'invalid', '입력값을 확인해 주세요.');
    const updated = { ...found, address, alley: body.alley, mapX: body.mapX ?? null, mapY: body.mapY ?? null };
    stores = stores.map((item) => (item.id === found.id ? updated : item));
    return HttpResponse.json(toStore(updated));
  }),

  // GET /api/v1/store-joins?status=&page=&size= (C5) — 상인회, 자기 권역, 오래된 신청부터
  http.get('/api/v1/store-joins', ({ request }) => {
    const blocked = rejectNonAssociation();
    if (blocked) return blocked;
    const params = new URL(request.url).searchParams;
    const status = params.get('status') ?? 'requested';
    const page = Number(params.get('page') ?? 0);
    const size = Number(params.get('size') ?? 20);
    if (!JOIN_STATUSES.includes(status) || !Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100) {
      return errorResponse(400, 'invalid', '조회 조건을 확인해 주세요.');
    }
    const matched = stores.filter((item) => item.regionId === getMockAccount().regionId && item.joinStatus === status);
    return HttpResponse.json({
      items: matched.slice(page * size, (page + 1) * size).map(toStoreJoin),
      page,
      size,
      totalElements: matched.length,
      totalPages: Math.ceil(matched.length / size),
    });
  }),

  // POST /api/v1/store-joins/{storeId}/approve · /reject (C5)
  http.post('/api/v1/store-joins/:storeId/approve', decideJoin('approved')),
  http.post('/api/v1/store-joins/:storeId/reject', decideJoin('rejected')),

  // POST /api/v1/store-joins/{storeId}/withdraw (C7) — 상인회 탈퇴 처리
  http.post('/api/v1/store-joins/:storeId/withdraw', withdrawStoreHandler),
  // POST /api/v1/owner/store/withdrawal (C7) — 사장님 탈퇴 신청
  http.post('/api/v1/owner/store/withdrawal', requestWithdrawalHandler),
  // GET /api/v1/owner/store/withdrawal/fees (C7 후속 #380) — 사장님, 내 가게 달별 소개 수수료
  http.get('/api/v1/owner/store/withdrawal/fees', () => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    const account = getMockAccount();
    if (account.role !== 'owner') return errorResponse(403, 'forbidden_role', '사장님만 볼 수 있어요.');
    return HttpResponse.json(feesOf(account.storeId));
  }),
  // GET /api/v1/store-joins/{storeId}/fees (C7 후속 #380) — 상인회, 자기 권역 가게(다른 권역 404)
  http.get('/api/v1/store-joins/:storeId/fees', ({ params }) => {
    const blocked = rejectNonAssociation();
    if (blocked) return blocked;
    const found = stores.find((item) => item.id === params.storeId && item.regionId === getMockAccount().regionId);
    if (!found) return errorResponse(404, 'not_found', '가게를 찾을 수 없어요.');
    return HttpResponse.json(feesOf(found.id));
  }),
];

// 사장님 쪽 가게 가입(storeJoin.js)이 같은 가게 목록을 쓰도록 내보낸다.
export const mockRegionId = MOCK_REGION_ID;
export const findMockStore = (id) => stores.find((item) => item.id === id) ?? null;
export const toMockStoreJoin = (item) => toStoreJoin(item);

/** 새 가게를 더하고 id를 돌려준다. */
export function addMockStore(fields) {
  const id = String(Math.max(...stores.map((item) => Number(item.id))) + 1);
  stores = [...stores, store(id, fields.name, fields.category, fields.alley, { ...fields })];
  return id;
}

/** 가게 칸을 바꾸고 바뀐 가게를 돌려준다. */
export function updateMockStore(id, fields) {
  stores = stores.map((item) => (item.id === id ? { ...item, ...fields } : item));
  return findMockStore(id);
}

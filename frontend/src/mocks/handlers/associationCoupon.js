import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous, rejectInvalidCsrf } from '../responses.js';
import { getMockAccount } from '../session.js';
import { findMockStore } from './store.js';
import { reserveMockFundBudget } from './wallet.js';

// CONTRACTS_API.md 「3.8 상인회 쿠폰 행사」(담당 E, E18 #161)의 목. 권역은 로그인한 상인회 계정으로 정한다.
// 예산은 wallet.js의 공동 기금에서 잡는다(D20). 메모리에만 있어서 새로고침하면 처음으로 돌아간다.

let events = [
  {
    id: '1',
    title: '11월 골목 첫 방문 할인',
    benefitType: 'fixed_discount',
    discountAmount: 2000,
    discountPercent: null,
    maxDiscountAmount: null,
    eligibleStoreScope: 'all',
    storeIds: [],
    totalQuantity: 20,
    issuedCount: 20,
    issueStartAt: '2026-11-01T00:00:00Z',
    issueEndAt: '2026-11-30T15:00:00Z',
    validStartAt: '2026-11-01T00:00:00Z',
    validEndAt: '2026-12-15T15:00:00Z',
    reservedBudget: 40000,
    usedBudget: 18000,
    budgetReleasedAt: null,
    confirmedAt: '2026-10-31T03:00:00Z',
    stoppedAt: null,
  },
  // 회원이 알림함에서 지금 받을 수 있는 행사(G-11). 날짜는 목을 연 때 기준
  {
    id: '2',
    title: '12월 골목 주말 할인',
    benefitType: 'percent_discount',
    discountAmount: null,
    discountPercent: 10,
    maxDiscountAmount: 5000,
    eligibleStoreScope: 'selected',
    storeIds: ['3', '7'],
    totalQuantity: 30,
    issuedCount: 12,
    issueStartAt: new Date(Date.now() - 86_400_000).toISOString(),
    issueEndAt: new Date(Date.now() + 7 * 86_400_000).toISOString(),
    validStartAt: new Date(Date.now() - 86_400_000).toISOString(),
    validEndAt: new Date(Date.now() + 14 * 86_400_000).toISOString(),
    reservedBudget: 150000,
    usedBudget: 0,
    budgetReleasedAt: null,
    confirmedAt: new Date(Date.now() - 86_400_000).toISOString(),
    stoppedAt: null,
  },
  // B33(#495) 상태별 확인용: 쓰는 기간이 끝나 예산 반환까지 끝난 행사(반환 완료 → 중단 버튼 없음)
  {
    id: '3',
    title: '10월 골목 가을 할인',
    benefitType: 'fixed_discount',
    discountAmount: 1000,
    discountPercent: null,
    maxDiscountAmount: null,
    eligibleStoreScope: 'all',
    storeIds: [],
    totalQuantity: 10,
    issuedCount: 6,
    issueStartAt: '2026-10-01T00:00:00Z',
    issueEndAt: '2026-10-15T15:00:00Z',
    validStartAt: '2026-10-01T00:00:00Z',
    validEndAt: '2026-10-31T15:00:00Z',
    reservedBudget: 10000,
    usedBudget: 4000,
    budgetReleasedAt: '2026-11-01T00:05:00Z',
    confirmedAt: '2026-09-30T03:00:00Z',
    stoppedAt: null,
  },
  // 받는 기간 안이지만 수량이 다 나간 행사(받기 마감이어도 중단은 할 수 있다, stoppable true)
  {
    id: '4',
    title: '12월 첫 주 선착순',
    benefitType: 'fixed_discount',
    discountAmount: 3000,
    discountPercent: null,
    maxDiscountAmount: null,
    eligibleStoreScope: 'selected',
    storeIds: ['1', '2'],
    totalQuantity: 5,
    issuedCount: 5,
    issueStartAt: new Date(Date.now() - 2 * 86_400_000).toISOString(),
    issueEndAt: new Date(Date.now() + 3 * 86_400_000).toISOString(),
    validStartAt: new Date(Date.now() - 2 * 86_400_000).toISOString(),
    validEndAt: new Date(Date.now() + 10 * 86_400_000).toISOString(),
    reservedBudget: 15000,
    usedBudget: 6000,
    budgetReleasedAt: null,
    confirmedAt: new Date(Date.now() - 3 * 86_400_000).toISOString(),
    stoppedAt: null,
  },
  // 쓰는 기간이 끝났지만 예산 반환 처리 전(사용 종료 · 반환 대기 → 중단 불가)
  {
    id: '5',
    title: '11월 마지막 주 할인',
    benefitType: 'fixed_discount',
    discountAmount: 2000,
    discountPercent: null,
    maxDiscountAmount: null,
    eligibleStoreScope: 'all',
    storeIds: [],
    totalQuantity: 10,
    issuedCount: 7,
    issueStartAt: new Date(Date.now() - 12 * 86_400_000).toISOString(),
    issueEndAt: new Date(Date.now() - 6 * 86_400_000).toISOString(),
    validStartAt: new Date(Date.now() - 12 * 86_400_000).toISOString(),
    validEndAt: new Date(Date.now() - 60 * 60_000).toISOString(),
    reservedBudget: 20000,
    usedBudget: 8000,
    budgetReleasedAt: null,
    confirmedAt: new Date(Date.now() - 13 * 86_400_000).toISOString(),
    stoppedAt: null,
  },
  // 받기 시작 전(발급 시작 전에도 중단할 수 있다, stoppable true · issuable false)
  {
    id: '6',
    title: '연말 골목 할인',
    benefitType: 'percent_discount',
    discountAmount: null,
    discountPercent: 15,
    maxDiscountAmount: 3000,
    eligibleStoreScope: 'all',
    storeIds: [],
    totalQuantity: 10,
    issuedCount: 0,
    issueStartAt: new Date(Date.now() + 5 * 86_400_000).toISOString(),
    issueEndAt: new Date(Date.now() + 12 * 86_400_000).toISOString(),
    validStartAt: new Date(Date.now() + 5 * 86_400_000).toISOString(),
    validEndAt: new Date(Date.now() + 20 * 86_400_000).toISOString(),
    reservedBudget: 30000,
    usedBudget: 0,
    budgetReleasedAt: null,
    confirmedAt: new Date(Date.now() - 86_400_000).toISOString(),
    stoppedAt: null,
  },
];
let nextId = 7;

// 회원이 받은 상인회 쿠폰(3.9). 한 사람당 행사마다 1장
const claimed = []; // { accountId, coupon }

/** 회원에게 보이는 행사 카드(3.9 AssociationCouponOffer). 발급 수 · 남은 수 · 예산은 넣지 않는다 */
function toOffer(event, accountId) {
  const mine = claimed.find((row) => row.accountId === accountId && row.coupon.associationCouponEventId === event.id);
  const now = Date.now();
  let status = 'available';
  if (mine) status = 'received';
  else if (event.stoppedAt !== null || event.issuedCount >= event.totalQuantity || now >= Date.parse(event.issueEndAt)) status = 'closed';
  else if (now < Date.parse(event.issueStartAt)) status = 'upcoming';
  const { id, title, benefitType, discountAmount, discountPercent, maxDiscountAmount, eligibleStoreScope, issueStartAt, issueEndAt, validStartAt, validEndAt } = event;
  return {
    id, title, benefitType, discountAmount, discountPercent, maxDiscountAmount, eligibleStoreScope,
    stores: event.storeIds.map((storeId) => ({ id: storeId, name: findMockStore(storeId)?.name ?? '' })),
    issueStartAt, issueEndAt, validStartAt, validEndAt, status,
    myCouponId: mine?.coupon.couponId ?? null,
  };
}

/** 회원 쿠폰 목록(E24 #403)용: 이 회원의 상인회 쿠폰 + 행사 요약(id · 제목 · 유효기간) */
export function mockMyAssociationCoupons(accountId) {
  return claimed
    .filter((row) => row.accountId === accountId)
    .map(({ coupon }) => {
      const event = events.find((item) => item.id === coupon.associationCouponEventId);
      return { ...coupon, associationEvent: { id: event.id, title: event.title, validStartAt: event.validStartAt, validEndAt: event.validEndAt } };
    });
}

/** 예약 화면 쿠폰 목록(3.10): 그 가게에서 지금 쓸 수 있는 이 회원의 상인회 쿠폰 */
export function mockUsableAssociationCoupons(accountId, storeId) {
  const now = Date.now();
  return claimed
    .filter((row) => row.accountId === accountId && row.coupon.status === 'downloaded')
    .map((row) => row.coupon)
    .filter((coupon) => {
      const event = events.find((item) => item.id === coupon.associationCouponEventId);
      const storeOk = event.eligibleStoreScope === 'all' || event.storeIds.includes(storeId);
      return storeOk && Date.parse(event.validStartAt) <= now && now < Date.parse(coupon.expiresAt);
    });
}

function rejectNonMember() {
  return rejectAnonymous() ?? (getMockAccount().role === 'customer' ? null : errorResponse(403, 'forbidden_role', '회원만 받을 수 있어요.'));
}

/** 회원용(3.9): 행사 카드 · 선착순 받기 */
const memberHandlers = [
  http.get('/api/v1/association-coupon-events/:eventId', ({ params }) => {
    const blocked = rejectNonMember();
    if (blocked) return blocked;
    const event = events.find((item) => item.id === params.eventId);
    if (!event) return errorResponse(404, 'not_found', '쿠폰 행사를 찾을 수 없어요.');
    return HttpResponse.json(toOffer(event, getMockAccount().id));
  }),

  http.post('/api/v1/association-coupon-events/:eventId/claim', (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonMember();
    if (blocked) return blocked;
    const event = events.find((item) => item.id === info.params.eventId);
    if (!event) return errorResponse(404, 'not_found', '쿠폰 행사를 찾을 수 없어요.');
    const accountId = getMockAccount().id;
    if (toOffer(event, accountId).status !== 'available') return errorResponse(409, 'conflict', '지금은 받을 수 없어요.');
    event.issuedCount += 1; // 조건부 UPDATE(issued < total)의 목
    const coupon = {
      couponId: `acp-${event.id}-${claimed.length + 1}`, issuerKind: 'association', associationCouponEventId: event.id, eventId: null, storeId: null,
      status: 'downloaded', benefitType: event.benefitType, discountAmount: event.discountAmount, discountPercent: event.discountPercent,
      maxDiscountAmount: event.maxDiscountAmount, serviceName: null, conditions: null, downloadedAt: new Date().toISOString(), expiresAt: event.validEndAt,
    };
    claimed.push({ accountId, coupon });
    return HttpResponse.json(coupon, { status: 201 });
  }),
];

function toResponse(event) {
  const now = Date.now();
  const remainingQuantity = event.totalQuantity - event.issuedCount;
  const issuable =
    event.stoppedAt === null && Date.parse(event.issueStartAt) <= now && now < Date.parse(event.issueEndAt) && remainingQuantity >= 1;
  return { ...event, remainingQuantity, remainingBudget: event.reservedBudget - event.usedBudget, issuable, stoppable: isStoppable(event, now) };
}

/** 3.8 stoppable(E29): 발급 종료 전 · 사용 종료 전이고 수동 중단 · 반환 완료 이력이 없을 때. 받기 전 · 수량 소진도 중단할 수 있다 */
function isStoppable(event, now = Date.now()) {
  return event.stoppedAt === null && event.budgetReleasedAt === null && now < Date.parse(event.issueEndAt) && now < Date.parse(event.validEndAt);
}

function rejectNonAssociation() {
  return rejectAnonymous() ?? (getMockAccount().role === 'association' ? null : errorResponse(403, 'forbidden_role', '상인회만 쓸 수 있어요.'));
}

const isPositiveInt = (value) => Number.isInteger(value) && value >= 1;
const isTime = (value) => typeof value === 'string' && !Number.isNaN(Date.parse(value));

/** 3.8 「검사」 그대로. 맞으면 저장할 값, 틀리면 null */
function validate(body) {
  if (!body || typeof body !== 'object') return null;
  const { title, benefitType, eligibleStoreScope, totalQuantity, issueStartAt, issueEndAt, validStartAt, validEndAt } = body;
  if (typeof title !== 'string' || title.trim().length < 1 || title.length > 50) return null;
  if (!['fixed_discount', 'percent_discount'].includes(benefitType)) return null;
  const fixed = benefitType === 'fixed_discount';
  if (fixed && !isPositiveInt(body.discountAmount)) return null;
  if (!fixed && (!Number.isInteger(body.discountPercent) || body.discountPercent < 1 || body.discountPercent > 50 || !isPositiveInt(body.maxDiscountAmount))) return null;
  if (!isPositiveInt(totalQuantity)) return null;
  if (!['all', 'selected'].includes(eligibleStoreScope)) return null;
  let storeIds = [];
  if (eligibleStoreScope === 'selected') {
    storeIds = Array.isArray(body.storeIds) ? body.storeIds : [];
    const regionId = getMockAccount().regionId;
    const valid =
      storeIds.length >= 1 &&
      new Set(storeIds).size === storeIds.length &&
      storeIds.every((id) => {
        const store = findMockStore(id);
        return store && store.regionId === regionId && store.joinStatus === 'approved';
      });
    if (!valid) return null;
    storeIds = [...storeIds].sort((a, b) => Number(a) - Number(b));
  }
  if (![issueStartAt, issueEndAt, validStartAt, validEndAt].every(isTime)) return null;
  const [is, ie, vs, ve] = [issueStartAt, issueEndAt, validStartAt, validEndAt].map(Date.parse);
  if (!(is < ie && vs < ve && ie <= ve && ie > Date.now())) return null;
  return {
    title: title.trim(),
    benefitType,
    discountAmount: fixed ? body.discountAmount : null,
    discountPercent: fixed ? null : body.discountPercent,
    maxDiscountAmount: fixed ? null : body.maxDiscountAmount,
    eligibleStoreScope,
    storeIds,
    totalQuantity,
    issueStartAt,
    issueEndAt,
    validStartAt,
    validEndAt,
  };
}

export const associationCouponHandlers = [
  ...memberHandlers,
  // GET /api/v1/association/coupon-events — 그 권역 행사 전부, 최근에 만든 순
  http.get('/api/v1/association/coupon-events', () => {
    const blocked = rejectNonAssociation();
    return blocked ?? HttpResponse.json({ items: [...events].reverse().map(toResponse) });
  }),

  // POST /api/v1/association/coupon-events — 만들기 = 확정, 기금에서 예산을 잡는다(모자라면 409 insufficient_balance)
  http.post('/api/v1/association/coupon-events', async (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonAssociation();
    if (blocked) return blocked;
    const saved = validate(await info.request.json().catch(() => null));
    if (!saved) return errorResponse(400, 'invalid', '입력값을 확인해 주세요.');
    const id = String(nextId);
    const reservedBudget = saved.totalQuantity * (saved.discountAmount ?? saved.maxDiscountAmount);
    if (!reserveMockFundBudget(reservedBudget, id)) {
      return errorResponse(409, 'insufficient_balance', '공동 기금이 모자라 행사를 만들 수 없어요.');
    }
    nextId += 1;
    const event = { id, ...saved, issuedCount: 0, reservedBudget, usedBudget: 0, budgetReleasedAt: null, confirmedAt: new Date().toISOString(), stoppedAt: null };
    events = [...events, event];
    return HttpResponse.json(toResponse(event), { status: 201 });
  }),

  // POST /api/v1/association/coupon-events/{eventId}/stop — 새로 받기만 멈춘다. 예산은 지금 돌려주지 않는다.
  // stoppable과 같은 조건(E29): 받는 기간 끝 · 쓰는 기간 끝 · 이미 중단 · 반환 완료면 409 conflict
  http.post('/api/v1/association/coupon-events/:eventId/stop', (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonAssociation();
    if (blocked) return blocked;
    const found = events.find((event) => event.id === info.params.eventId);
    if (!found) return errorResponse(404, 'not_found', '행사를 찾을 수 없어요.');
    if (!isStoppable(found)) return errorResponse(409, 'conflict', '이미 끝났거나 중단 · 예산 반환된 행사라 중단할 수 없어요.');
    const stopped = { ...found, stoppedAt: new Date().toISOString() };
    events = events.map((event) => (event.id === found.id ? stopped : event));
    return HttpResponse.json(toResponse(stopped));
  }),
];

import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous, rejectInvalidCsrf } from '../responses.js';
import { getMockAccount } from '../session.js';
import { mockNowMs } from './reservation.js';
import { findMockStore, updateMockStore } from './store.js';

// 사장님 휴업 API(C26 #490) 목 — 12-04 최종 계약 1-5 ~ 1-7(기획 저장소 reviews/contract-2026-12-04-closure-final.md).
// 실제 휴업 API가 머지되기 전 화면(B32 #494)을 맞추는 용도. 메모리에만 있어서 새로고침하면 처음으로 돌아간다.
// 취소 대상은 이 목 안의 확정 예약 몇 건(사장님 예약 목록 목과 따로)이고, 저장하면 그중 휴업 기간 안 예약을 취소 · 전액 환불한다.

const KST_OFFSET_MS = 9 * 60 * 60 * 1000;
const DAY_MS = 86_400_000;
const NOTICE_MAX = 500;
const DATE = /^\d{4}-\d{2}-\d{2}$/;

const kstDate = (ms) => new Date(ms + KST_OFFSET_MS).toISOString().slice(0, 10);
const todayKey = () => kstDate(mockNowMs());
/** 오늘 + days일 KST hh:mm → UTC ISO */
const kstAt = (days, time) => new Date(Date.parse(`${kstDate(mockNowMs() + days * DAY_MS)}T${time}:00Z`) - KST_OFFSET_MS).toISOString();

let plan = null; // { startDate, expectedEndDate, notice }
let version = 1;
const targetsVersion = () => `v${version}`;

// 휴업 미리보기 · 저장에 걸릴 확정 예약(시작 전). 2 · 3 · 5 · 9 · 20일 뒤(장기 예약 포함)
let reservations = null;
function mockReservations() {
  if (!reservations) {
    reservations = [
      { reservationId: 'cl-1', days: 2, time: '12:00', partySize: 2, maskedName: '김*수', depositAmount: 20000 },
      { reservationId: 'cl-2', days: 3, time: '18:30', partySize: 4, maskedName: '이*린', depositAmount: 40000 },
      { reservationId: 'cl-3', days: 5, time: '19:00', partySize: 1, maskedName: '박*호', depositAmount: 0 },
      { reservationId: 'cl-4', days: 9, time: '13:00', partySize: 2, maskedName: '최*아', depositAmount: 10000 },
      { reservationId: 'cl-5', days: 20, time: '18:00', partySize: 3, maskedName: '정*늘', depositAmount: 30000 },
    ].map(({ days, time, ...rest }) => ({ ...rest, startAt: kstAt(days, time), status: 'confirmed' }));
  }
  return reservations;
}

/** 1-1 phase: 시작 전 scheduled · 종료 예정일 다음 날부터 overdue · 그 밖 active */
function phaseOf(saved, today = todayKey()) {
  if (today < saved.startDate) return 'scheduled';
  if (saved.expectedEndDate && today > saved.expectedEndDate) return 'overdue';
  return 'active';
}

function ownStore() {
  return findMockStore(getMockAccount().storeId);
}

/** phase와 businessStatus 관계(1-1): scheduled → open, active · overdue → paused. 운영 중단이면 closure null */
function businessStatus() {
  const store = ownStore();
  if (store?.businessStatus === 'closed') return 'closed';
  if (!plan) return store?.businessStatus === 'paused' ? 'paused' : 'open';
  return phaseOf(plan) === 'scheduled' ? 'open' : 'paused';
}

function syncStoreStatus() {
  const store = ownStore();
  if (store && store.businessStatus !== 'closed') updateMockStore(store.id, { businessStatus: businessStatus() });
}

const closureOf = () => (plan && businessStatus() !== 'closed' ? { phase: phaseOf(plan), ...plan } : null);

/** 휴업 기간 [startDate, expectedEndDate](무기한이면 끝 없음) 안의 시작 전 확정 예약 */
function targetsIn(startDate, expectedEndDate) {
  const now = mockNowMs();
  return mockReservations().filter((item) => {
    const day = kstDate(Date.parse(item.startAt));
    return item.status === 'confirmed' && Date.parse(item.startAt) > now && day >= startDate && (!expectedEndDate || day <= expectedEndDate);
  });
}

function rejectNonOwner() {
  return rejectAnonymous() ?? (getMockAccount().role === 'owner' ? null : errorResponse(403, 'forbidden_role', '사장님만 쓸 수 있어요.'));
}

/** 날짜 검사(1-6): 형식, 새 일정 · 시작 전 시작일 변경은 오늘 이후, 종료 예정일 ≥ 시작일. 틀리면 오류 응답 */
function checkDates(body, { forSave }) {
  const startDate = body?.startDate;
  const expectedEndDate = body?.expectedEndDate ?? null;
  if (typeof startDate !== 'string' || !DATE.test(startDate) || (expectedEndDate !== null && (typeof expectedEndDate !== 'string' || !DATE.test(expectedEndDate)))) {
    return errorResponse(400, 'invalid', '날짜를 확인해 주세요.');
  }
  const started = plan && phaseOf(plan) !== 'scheduled';
  if (started && startDate !== plan.startDate) {
    return forSave ? errorResponse(409, 'conflict', '휴업이 시작돼 시작일은 바꿀 수 없어요.') : errorResponse(409, 'conflict', '휴업이 시작돼 시작일은 바꿀 수 없어요.');
  }
  if (!started && startDate < todayKey()) return errorResponse(400, 'invalid', '휴업 시작일은 오늘이나 그 뒤로 정해 주세요.');
  if (expectedEndDate !== null && expectedEndDate < startDate) return errorResponse(400, 'invalid', '종료 예정일은 시작일과 같거나 뒤여야 해요.');
  // 시작한 휴업의 종료 예정일을 오늘보다 앞으로 바꾸기(저장된 값 그대로는 허용) — 영업 재개를 쓴다
  if (started && expectedEndDate !== null && expectedEndDate < todayKey() && expectedEndDate !== plan.expectedEndDate) {
    return errorResponse(400, 'invalid', '종료 예정일은 오늘이나 그 뒤로 정해 주세요.');
  }
  return null;
}

/** 다른 목(가게 상태 C22)이 쓰는 실제 영업 상태: 휴업 일정이 시작됐으면 저장값이 open이어도 paused */
export function mockEffectiveStatus() {
  return businessStatus();
}

/** 운영 중단으로 바꾸면 휴업 일정 · 공지를 비운다(계약 「PUT /owner/store/status」) */
export function clearMockClosure() {
  if (plan) {
    plan = null;
    version += 1;
  }
}

const summary = () => ({ closure: closureOf(), businessStatus: businessStatus(), targetsVersion: targetsVersion() });

export const ownerClosureHandlers = [
  // GET /api/v1/owner/store/closure — 일정 · 실제 상태 · 대상 버전 · 휴업 기간과 겹치는데 남은 확정 예약
  http.get('/api/v1/owner/store/closure', () => {
    const blocked = rejectNonOwner();
    if (blocked) return blocked;
    const conflicts = closureOf()
      ? targetsIn(plan.startDate, plan.expectedEndDate).map(({ reservationId, startAt, partySize, maskedName, status }) => ({ reservationId, startAt, partySize, maskedName, status }))
      : [];
    return HttpResponse.json({ ...summary(), conflicts });
  }),

  // POST …/closure/preview — 저장 · 취소 없이 대상 · 예상 환불(남은 예약금 전액)
  http.post('/api/v1/owner/store/closure/preview', async (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonOwner();
    if (blocked) return blocked;
    if (businessStatus() === 'closed') return errorResponse(409, 'conflict', '운영 중단 중에는 휴업을 정할 수 없어요.');
    const body = await info.request.json().catch(() => null);
    const invalid = checkDates(body, { forSave: false });
    if (invalid) return invalid;
    const targets = targetsIn(body.startDate, body.expectedEndDate ?? null).map(({ reservationId, startAt, partySize, maskedName, depositAmount }) => ({
      reservationId, startAt, partySize, maskedName, depositAmount, refundAmount: depositAmount,
    }));
    return HttpResponse.json({ targets, targetCount: targets.length, totalRefund: targets.reduce((sum, item) => sum + item.refundAmount, 0), targetsVersion: targetsVersion() });
  }),

  // PUT …/closure — 저장 · 연장 · 단축 · 공지 수정. 버전이 다르면 409, 같은 값을 다시 보내면 처리 0건 200
  http.put('/api/v1/owner/store/closure', async (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonOwner();
    if (blocked) return blocked;
    if (businessStatus() === 'closed') return errorResponse(409, 'conflict', '운영 중단 중에는 휴업을 정할 수 없어요.');
    const body = await info.request.json().catch(() => null);
    const invalid = checkDates(body, { forSave: true });
    if (invalid) return invalid;
    const notice = typeof body.notice === 'string' && body.notice.trim() ? body.notice.trim() : null;
    if (notice && notice.length > NOTICE_MAX) return errorResponse(400, 'invalid', `공지는 ${NOTICE_MAX}자까지 쓸 수 있어요.`);
    const next = { startDate: body.startDate, expectedEndDate: body.expectedEndDate ?? null, notice };
    if (plan && plan.startDate === next.startDate && plan.expectedEndDate === next.expectedEndDate && plan.notice === next.notice) {
      return HttpResponse.json({ ...summary(), canceledCount: 0, totalRefund: 0 }); // 같은 요청 재전송: 추가 처리 없음
    }
    if (body.expectedTargetsVersion !== targetsVersion()) return errorResponse(409, 'conflict', '그사이 예약이나 휴업 일정이 바뀌었어요. 다시 확인해 주세요.');
    const targets = targetsIn(next.startDate, next.expectedEndDate);
    for (const item of targets) item.status = 'canceled';
    plan = next;
    version += 1;
    syncStoreStatus();
    return HttpResponse.json({ ...summary(), canceledCount: targets.length, totalRefund: targets.reduce((sum, item) => sum + item.depositAmount, 0) });
  }),

  // DELETE …/closure — 시작 전만. 시작 뒤 409, 일정이 없으면 200
  http.delete('/api/v1/owner/store/closure', (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonOwner();
    if (blocked) return blocked;
    if (plan && phaseOf(plan) !== 'scheduled') return errorResponse(409, 'conflict', '휴업이 이미 시작돼 취소할 수 없어요. 영업 재개를 써 주세요.');
    if (plan) {
      plan = null;
      version += 1;
      syncStoreStatus();
    }
    return HttpResponse.json(summary());
  }),

  // POST …/closure/resume — 직접 영업 재개. 이미 영업 중이면 200. 취소된 예약은 복구하지 않는다
  http.post('/api/v1/owner/store/closure/resume', (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonOwner();
    if (blocked) return blocked;
    if (businessStatus() === 'closed') return errorResponse(409, 'conflict', '운영 중단 중이에요. 영업 상태에서 바꿔 주세요.');
    if (plan || businessStatus() === 'paused') {
      plan = null;
      version += 1;
      const store = ownStore();
      if (store) updateMockStore(store.id, { businessStatus: 'open' });
    }
    return HttpResponse.json(summary());
  }),
];

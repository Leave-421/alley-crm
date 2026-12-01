import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous, rejectInvalidCsrf } from '../responses.js';
import { getMockAccount } from '../session.js';
import { findMockCustomerReservation } from './reservation.js';

// 회원이 낸 신고 [{ accountId, report: MyVisitReport }]. 11-29: 손님은 금액을 적지 않는다(claimedAmount 없음, #334)
// C24: acceptedAmount(인정된 신고만) · monthConfirmed(그 달 정산 확정 → 읽기 전용)
let myReports = [];
const seededAccounts = new Set();

/** 시연용: 자동 취소 예약(m-{계정}-32, reservation.js 시드)의 미처리 신고가 인정돼 늦은 방문 처리를 기다리는 상태 */
function seedMyReports(accountId) {
  if (seededAccounts.has(accountId)) return;
  seededAccounts.add(accountId);
  const report = {
    id: `mr-seed-${accountId}`, reservationId: `m-${accountId}-32`, type: 'not_processed', status: 'action_pending', result: 'valid',
    acceptedAmount: 18000, monthConfirmed: false, createdAt: new Date(Date.now() - 3 * 86_400_000).toISOString(), handledAt: new Date(Date.now() - 86_400_000).toISOString(),
  };
  myReports = [...myReports, { accountId, report }];
}

// CONTRACTS_API.md 「1」 방문 신고의 상인회 · 사장님 쪽 목. C24 계약 확정안(#334 댓글, 11-30) 모양:
// 상태 received → owner_check_requested → (불인정) done · (인정) action_pending → (상인회 대리 처리, D25) done.
// claimedAmount 없음. ownerEvidence · acceptedAmount(인정만) · actionCompletedAt · monthConfirmed(그 달 정산 확정 → 읽기 전용).
// 정정 · 늦은 방문 처리는 상인회만 한다(C24 ①, D25 대리 처리 POST …/action). 손님 이름 · 연락처 · 손님 ID는 응답에 없다.
// 판단 근거(12-01 결정): 판정 요청 reason 필수(앞뒤 공백 뺀 1 ~ 1,000자) → associationReason. 상인회 응답(목록 · 판정 · 확인 요청)에만 있고
// 사장님 응답에는 칸 자체가 없다(forOwner).
// 메모리에만 있어서 새로고침하면 처음으로 돌아간다.

const base = { associationReason: null, ownerReply: null, ownerEvidence: null, ownerRepliedAt: null, acceptedAmount: null, handledAt: null, actionCompletedAt: null, monthConfirmed: false };
let reports = [
  { ...base, id: '1', type: 'not_processed', status: 'received', result: null, storeId: '4', storeName: '책갈피 서점', reservationId: 'r-081', reservationNo: 'K7Q2M9XP', startAt: '2026-11-21T11:00:00Z', month: '2026-11', visitAmount: null, createdAt: '2026-11-23T02:00:00Z' },
  { ...base, id: '2', type: 'amount', status: 'owner_check_requested', result: null, storeId: '3', storeName: '든든한 백반', reservationId: 'r-104', reservationNo: 'K7Q2M9XR', startAt: '2026-11-20T10:00:00Z', month: '2026-11', visitAmount: 30000, ownerReply: '영수증을 다시 보니 25,000원이 맞아요.', ownerEvidence: '카드 승인 내역 11/20 19:12 25,000원', ownerRepliedAt: '2026-11-22T05:00:00Z', createdAt: '2026-11-21T01:00:00Z' },
  { ...base, id: '3', type: 'amount', status: 'done', result: 'invalid', storeId: '1', storeName: '아침볕 커피', reservationId: 'r-095', reservationNo: 'K7Q2M9XS', startAt: '2026-10-15T09:00:00Z', month: '2026-10', visitAmount: 42000, ownerReply: '추가 주문이 있었어요.', ownerRepliedAt: '2026-10-17T03:00:00Z', createdAt: '2026-10-16T01:00:00Z', handledAt: '2026-10-18T02:00:00Z', monthConfirmed: true, associationReason: '사장님이 보낸 주문 내역에 추가 주문이 있어 기록 금액이 맞아요.' },
  // 목 사장님 가게(든든한 백반, storeId '3'): 인정 · 처리 대기(미처리 신고) · 인정 · 처리 완료(금액 신고)
  { ...base, id: '4', type: 'not_processed', status: 'action_pending', result: 'valid', storeId: '3', storeName: '든든한 백반', reservationId: 'r-110', reservationNo: 'K7Q2M9XT', startAt: '2026-11-12T10:30:00Z', month: '2026-11', visitAmount: null, ownerReply: '그날 방문하셨는데 처리를 놓쳤어요.', ownerRepliedAt: '2026-11-14T02:00:00Z', acceptedAmount: 18000, createdAt: '2026-11-13T01:00:00Z', handledAt: '2026-11-15T01:00:00Z', associationReason: '사장님이 방문을 인정했고 결제 금액 18,000원을 확인했어요.' },
  { ...base, id: '5', type: 'amount', status: 'done', result: 'valid', storeId: '3', storeName: '든든한 백반', reservationId: 'r-099', reservationNo: 'K7Q2M9XU', startAt: '2026-11-05T09:00:00Z', month: '2026-11', visitAmount: 34000, ownerReply: '할인 전 금액을 잘못 넣었어요.', ownerRepliedAt: '2026-11-07T02:00:00Z', acceptedAmount: 34000, createdAt: '2026-11-06T01:00:00Z', handledAt: '2026-11-08T01:00:00Z', actionCompletedAt: '2026-11-08T03:00:00Z', associationReason: '할인 전 금액 34,000원이 기록과 같아 고칠 것이 없어요.' },
];
reports.push({ ...base, id: '6', type: 'amount', status: 'action_pending', result: 'valid', storeId: '8', storeName: '구름 디저트', reservationId: 'r-121', reservationNo: 'K7Q2M9XW', startAt: '2026-11-18T08:00:00Z', month: '2026-11', visitAmount: 52000, ownerReply: '세트 할인을 빼먹었어요.', ownerRepliedAt: '2026-11-20T02:00:00Z', acceptedAmount: 12000, createdAt: '2026-11-19T01:00:00Z', handledAt: '2026-11-21T01:00:00Z', associationReason: '세트 할인 영수증으로 12,000원을 확인했어요.' });
const STATUSES = ['received', 'owner_check_requested', 'action_pending', 'done'];

// 대리 처리 목(D25): 소개로 온 예약인지 · 기금 부족을 보여 줄 예약. 수수료율은 목 기본값 4%
const REFERRAL_FEE_RATE = 0.04;
const FROM_RECOMMENDATION = new Set(['r-104', 'r-110', 'r-121']);
const SHORT_FUND = new Set(['r-121']);

function rejectNonAssociation() {
  return rejectAnonymous() ?? (getMockAccount().role === 'association' ? null : errorResponse(403, 'forbidden_role', '상인회만 볼 수 있어요.'));
}

function update(id, fields) {
  reports = reports.map((report) => (report.id === id ? { ...report, ...fields } : report));
  return reports.find((report) => report.id === id);
}

/** 사장님 쪽 검사: 로그인 안 함 401, 사장님이 아니면 403 */
function rejectNonOwner() {
  return rejectAnonymous() ?? (getMockAccount().role === 'owner' ? null : errorResponse(403, 'forbidden_role', '사장님만 쓸 수 있어요.'));
}

/** 사장님 응답: 상인회 판단 근거 칸을 뺀다(12-01 결정) */
// eslint-disable-next-line no-unused-vars
const forOwner = ({ associationReason, ...rest }) => rest;

const isAmount = (value) => Number.isInteger(value) && value >= 0 && value <= 10_000_000;

/** 회원 손님만(비회원 · 사장님 · 상인회는 403) */
function rejectNonMember() {
  return rejectAnonymous() ?? (getMockAccount().role === 'customer' ? null : errorResponse(403, 'forbidden_role', '회원만 신고할 수 있어요.'));
}

export const visitReportHandlers = [
  // POST /api/v1/reservations/{reservationId}/visit-reports (C23) — 회원 자기 예약. 금액 신고는 방문, 미처리 신고는 자동 취소만, 종류마다 1건
  http.post('/api/v1/reservations/:reservationId/visit-reports', async (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonMember();
    if (blocked) return blocked;
    const body = await info.request.json().catch(() => null);
    if (!['amount', 'not_processed'].includes(body?.type)) return errorResponse(400, 'invalid', '신고 종류를 확인해 주세요.');
    const account = getMockAccount();
    seedMyReports(account.id);
    const reservation = findMockCustomerReservation(info.params.reservationId);
    if (!reservation || reservation.accountId !== account.id) return errorResponse(404, 'not_found', '예약을 찾을 수 없어요.');
    const fits = body.type === 'amount' ? reservation.status === 'visited' : reservation.status === 'canceled' && reservation.cancelReason === 'auto_canceled';
    const duplicate = myReports.some((row) => row.accountId === account.id && row.report.reservationId === reservation.id && row.report.type === body.type);
    if (!fits || duplicate) return errorResponse(409, 'conflict', '이 예약은 신고할 수 없어요.');
    const report = {
      id: `mr-${myReports.length + 1}`, reservationId: reservation.id, type: body.type, status: 'received', result: null,
      acceptedAmount: null, monthConfirmed: false, createdAt: new Date().toISOString(), handledAt: null,
    };
    myReports = [{ accountId: account.id, report }, ...myReports];
    return HttpResponse.json(report, { status: 201 });
  }),

  // GET /api/v1/visit-reports/mine (C23) — 회원, 최근 것부터. 사장님 답변은 넣지 않는다
  http.get('/api/v1/visit-reports/mine', () => {
    const blocked = rejectNonMember();
    if (blocked) return blocked;
    const accountId = getMockAccount().id;
    seedMyReports(accountId);
    return HttpResponse.json({ items: myReports.filter((row) => row.accountId === accountId).map((row) => row.report) });
  }),

  // GET /api/v1/owner/visit-reports — 내 가게 신고 중 확인 요청을 받은 것(확인 요청 · 인정 처리 대기 · 처리 완료), 최근 것부터
  http.get('/api/v1/owner/visit-reports', ({ request }) => {
    const blocked = rejectNonOwner();
    if (blocked) return blocked;
    const params = new URL(request.url).searchParams;
    const page = Number(params.get('page') ?? 0);
    const size = Number(params.get('size') ?? 20);
    const storeId = getMockAccount().storeId;
    const mine = reports.filter((report) => report.storeId === storeId && report.status !== 'received').sort((a, b) => b.createdAt.localeCompare(a.createdAt));
    return HttpResponse.json({ items: mine.slice(page * size, (page + 1) * size).map(forOwner), page, size, totalElements: mine.length, totalPages: Math.ceil(mine.length / size) });
  }),

  // POST /api/v1/owner/visit-reports/{reportId}/reply — 답변 1 ~ 200자 · 근거 0 ~ 1000자, 확인 요청인 동안만, 다시 보내면 둘 다 고쳐 쓴다(C24)
  http.post('/api/v1/owner/visit-reports/:reportId/reply', async (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonOwner();
    if (blocked) return blocked;
    const body = await info.request.json().catch(() => null);
    const reply = typeof body?.reply === 'string' ? body.reply.trim() : '';
    const evidence = typeof body?.evidence === 'string' ? body.evidence.trim() : '';
    if (reply.length < 1 || reply.length > 200 || evidence.length > 1000) return errorResponse(400, 'invalid', '답변은 1 ~ 200자, 근거는 1000자까지 넣어 주세요.');
    const found = reports.find((report) => report.id === info.params.reportId && report.storeId === getMockAccount().storeId);
    if (!found) return errorResponse(404, 'not_found', '신고를 찾을 수 없어요.');
    if (found.status !== 'owner_check_requested') return errorResponse(409, 'conflict', '확인 요청 중인 신고에만 답변할 수 있어요.');
    return HttpResponse.json(forOwner(update(found.id, { ownerReply: reply, ownerEvidence: evidence || null, ownerRepliedAt: new Date().toISOString() })));
  }),

  // GET /api/v1/association/visit-reports?status=&page=&size= — 오래된 신고부터
  http.get('/api/v1/association/visit-reports', ({ request }) => {
    const blocked = rejectNonAssociation();
    if (blocked) return blocked;
    const params = new URL(request.url).searchParams;
    const status = params.get('status');
    const page = Number(params.get('page') ?? 0);
    const size = Number(params.get('size') ?? 20);
    if ((status !== null && !STATUSES.includes(status)) || !Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100) {
      return errorResponse(400, 'invalid', '조회 조건을 확인해 주세요.');
    }
    const matched = reports.filter((report) => status === null || report.status === status).sort((a, b) => a.createdAt.localeCompare(b.createdAt));
    return HttpResponse.json({ items: matched.slice(page * size, (page + 1) * size), page, size, totalElements: matched.length, totalPages: Math.ceil(matched.length / size) });
  }),

  // POST …/{reportId}/owner-check — 접수 → 사장님 확인 요청
  http.post('/api/v1/association/visit-reports/:reportId/owner-check', (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonAssociation();
    if (blocked) return blocked;
    const found = reports.find((report) => report.id === info.params.reportId);
    if (!found) return errorResponse(404, 'not_found', '신고를 찾을 수 없어요.');
    if (found.status !== 'received') return errorResponse(409, 'conflict', '접수 상태인 신고만 확인을 요청할 수 있어요.');
    return HttpResponse.json(update(found.id, { status: 'owner_check_requested' }));
  }),

  // POST …/{reportId}/result — 판정(C24). 인정은 acceptedAmount 필수 → action_pending(금액 신고이고 같은 금액이면 바로 done), 불인정은 바로 done.
  // reason 필수(인정 · 불인정 모두, 앞뒤 공백 뺀 1 ~ 1,000자) → associationReason
  http.post('/api/v1/association/visit-reports/:reportId/result', async (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonAssociation();
    if (blocked) return blocked;
    const body = await info.request.json().catch(() => null);
    if (!['valid', 'invalid'].includes(body?.result)) return errorResponse(400, 'invalid', '결과를 확인해 주세요.');
    if (body.result === 'valid' ? !isAmount(body.acceptedAmount) : body.acceptedAmount !== undefined) return errorResponse(400, 'invalid', '인정 금액을 확인해 주세요.');
    const reason = typeof body.reason === 'string' ? body.reason.trim() : '';
    if (reason.length < 1 || reason.length > 1000) return errorResponse(400, 'invalid', '판단 근거를 1 ~ 1,000자로 넣어 주세요.');
    const found = reports.find((report) => report.id === info.params.reportId);
    if (!found) return errorResponse(404, 'not_found', '신고를 찾을 수 없어요.');
    if (found.status !== 'owner_check_requested') return errorResponse(409, 'conflict', '사장님 확인 요청 상태인 신고만 판정할 수 있어요.');
    const now = new Date().toISOString();
    if (body.result === 'invalid') return HttpResponse.json(update(found.id, { status: 'done', result: 'invalid', handledAt: now, associationReason: reason }));
    const sameAmount = found.type === 'amount' && body.acceptedAmount === found.visitAmount;
    return HttpResponse.json(update(found.id, { status: sameAmount ? 'done' : 'action_pending', result: 'valid', acceptedAmount: body.acceptedAmount, handledAt: now, actionCompletedAt: sameAmount ? now : null, associationReason: reason }));
  }),

  // POST …/{reportId}/action — 인정된 신고 대리 처리(D25). 본문 없음, 인정 금액으로 금액 정정 · 늦은 방문 처리 → done
  http.post('/api/v1/association/visit-reports/:reportId/action', (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectNonAssociation();
    if (blocked) return blocked;
    const found = reports.find((report) => report.id === info.params.reportId);
    if (!found) return errorResponse(404, 'not_found', '신고를 찾을 수 없어요.');
    if (found.status !== 'action_pending' || found.monthConfirmed) return errorResponse(409, 'conflict', '처리를 기다리는 인정된 신고가 아니에요.');
    const before = found.type === 'amount' ? found.visitAmount : null;
    const after = found.acceptedAmount;
    const fee = (amount) => (FROM_RECOMMENDATION.has(found.reservationId) ? Math.floor(amount * REFERRAL_FEE_RATE) : 0);
    const feeDifference = found.type === 'amount' ? fee(after) - fee(before) : 0;
    if (SHORT_FUND.has(found.reservationId) && feeDifference < 0) {
      return errorResponse(409, 'insufficient_balance', '공동 기금이 모자라 줄어든 수수료를 가게에 돌려줄 수 없어요.');
    }
    const now = new Date().toISOString();
    update(found.id, { status: 'done', actionCompletedAt: now, visitAmount: found.type === 'amount' ? after : found.visitAmount });
    return HttpResponse.json({ reportId: found.id, reservationId: found.reservationId, type: found.type, status: 'done', beforeAmount: before, afterAmount: after, feeDifference, settlementMonth: found.month, actionCompletedAt: now });
  }),
];

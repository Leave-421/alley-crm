// 3 · 5: 방문 처리 · 소개 수수료 · 자동 취소 · 미처리/금액 신고 · 상인회 판정 · 대리 처리 · 정산 확정 (시연 시계 사용)
import { Session, check, invariants, summary, one, sql, kst, kstDate } from './lib.mjs';

const assoc = new Session('assoc'); await assoc.login('demoassoc');
const cust = new Session('cust'); await cust.login('democustomer');
await cust.post('/api/v1/wallets/me/charge', { amount: 200000 });
const storeA = one(`SELECT store_id FROM account WHERE login_id='demoowner'`);
const ownerA = new Session('ownerA'); await ownerA.login('demoowner');
const clock = async (body) => (await assoc.post('/api/v1/demo/clock', body)).body;
const now0 = Date.parse((await assoc.get('/api/v1/demo/clock')).body.now);
const walletOf = (type, id) => +(one(`SELECT balance FROM wallet WHERE owner_type='${type}' AND owner_id=${id}`) ?? 0);
const custId = one(`SELECT c.id FROM customer c JOIN account a ON a.id=c.account_id WHERE a.login_id='democustomer'`);
const mine = () => new Set(sql(`SELECT DATE_FORMAT(start_at,'%Y-%m-%dT%H:%i:00Z') FROM reservation WHERE customer_id=${custId} AND status='confirmed'`).map((r) => r[0]));
const slot = async (store, d, minIdx = 0) => { const m = mine(); return (await cust.get(`/api/v1/stores/${store}/available-slots?date=${kstDate(d, now0)}`)).body.slots.filter((x) => x.available && !m.has(x.startAt)).map((x) => x.startAt)[minIdx]; };

// ── 소개: 기준 예약(A, 내일 이른 시각) → 정식 제안 → 다음 코스 B 예약
const rootAt = await slot(storeA, 1, 0);
const root = (await cust.post('/api/v1/reservations', { storeId: storeA, startAt: rootAt, partySize: 2, shareConsent: true })).body;
const cp = (await cust.get(`/api/v1/course-proposals?baseReservationId=${root.id}`)).body;
const cand = cp.items?.[0];
check('정식 제안 조회', !!cand, JSON.stringify(cp).slice(0, 150));
const storeB = cand.storeId ?? cand.store?.id;
const shown = (await cust.post('/api/v1/course-proposals', { baseReservationId: root.id, storeIds: [storeB] })).body;
const proposalId = shown.items?.[0]?.courseProposalId;
const bAt = (await cust.get(`/api/v1/stores/${storeB}/available-slots?date=${kstDate(1, now0)}`)).body.slots.filter((x) => x.available && x.startAt > rootAt).map((x) => x.startAt)[1];
let r = await cust.post('/api/v1/reservations', { storeId: storeB, startAt: bAt, partySize: 2, shareConsent: true, courseRootId: root.id, courseProposalId: proposalId });
check('다음 코스 예약 201', r.status === 201, `${r.status} ${JSON.stringify(r.body).slice(0, 150)}`);
const next = r.body;
// 일반(소개 아님) 예약 C: B 가게, 같은 날 다른 시각
const cAt = (await cust.get(`/api/v1/stores/${storeB}/available-slots?date=${kstDate(2, now0)}`)).body.slots.filter((x) => x.available)[2].startAt;
const plain = (await cust.post('/api/v1/reservations', { storeId: storeB, startAt: cAt, partySize: 1, shareConsent: true })).body;
// 미처리될 예약 D: A 가게 내일, 방문 처리 안 함
const dAt = await slot(storeA, 1, 4);
const noProc = (await cust.post('/api/v1/reservations', { storeId: storeA, startAt: dAt, partySize: 1, shareConsent: true })).body;

const ownerBLogin = one(`SELECT login_id FROM account WHERE store_id=${storeB} AND role='owner'`);
const ownerB = new Session('ownerB'); await ownerB.login(ownerBLogin);

// ── 시각을 내일 저녁으로 → 방문 처리
await clock({ at: new Date(Date.parse(bAt) + 2 * 3600e3).toISOString() });
const regionId = one(`SELECT region_id FROM store WHERE id=${storeA}`);
const wA0 = walletOf('fund', regionId), wB0 = walletOf('store', storeB);
r = await ownerA.post(`/api/v1/owner/reservations/${root.id}/visit`, { visitAmount: 30000 });
check('기준 예약 방문 처리 200', r.status === 200, `${r.status} ${JSON.stringify(r.body).slice(0, 120)}`);
r = await ownerB.post(`/api/v1/owner/reservations/${next.id}/visit`, { visitAmount: 40000 });
check('다음 코스 방문 처리 200', r.status === 200, `${r.status} ${JSON.stringify(r.body).slice(0, 160)}`);
r = await ownerB.post(`/api/v1/owner/reservations/${next.id}/visit`, { visitAmount: 40000 });
check('방문 처리 두 번 → 409', r.status === 409, `${r.status}`);
const fee = sql(`SELECT fee_amount, fee_rate, receiving_store_id, sender_store_id, fee_base FROM referral_fee WHERE reservation_id=${next.id}`);
check('소개 수수료 1건 생성', fee.length === 1, JSON.stringify(fee));
const feeAmt = +(fee[0]?.[0] ?? 0);
check('수수료 = 수수료 기준액 × 비율', feeAmt === Math.floor(+(fee[0]?.[4] ?? 0) * +(fee[0]?.[1] ?? 0)), JSON.stringify(fee[0]));
check('B 지갑 −수수료', wB0 - walletOf('store', storeB) === feeAmt, `${wB0} → ${walletOf('store', storeB)}`);
check('공동 기금 +수수료', walletOf('fund', regionId) - wA0 === feeAmt, `${wA0} → ${walletOf('fund', regionId)}`);
check('기준 예약에는 수수료 없음', +one(`SELECT COUNT(*) FROM referral_fee WHERE reservation_id=${root.id}`) === 0);

// ── 금액 신고 → 인정(50,000) → 대리 정정 → 수수료 차액
r = await cust.post(`/api/v1/reservations/${next.id}/visit-reports`, { type: 'amount' });
check('금액 신고 201', r.status === 201, `${r.status} ${JSON.stringify(r.body).slice(0, 100)}`);
const rep1 = r.body.id;
r = await cust.post(`/api/v1/reservations/${next.id}/visit-reports`, { type: 'amount' });
check('같은 예약 신고 중복 → 거절', r.status >= 400, `${r.status}`);
await assoc.post(`/api/v1/association/visit-reports/${rep1}/owner-check`);
r = await assoc.post(`/api/v1/association/visit-reports/${rep1}/result`, { result: 'valid', acceptedAmount: 50000, reason: '영수증 확인' });
check('판정 인정 → action_pending', r.status === 200 && r.body.status === 'action_pending', `${r.status} ${r.body?.status}`);
const wB1 = walletOf('store', storeB);
r = await assoc.post(`/api/v1/association/visit-reports/${rep1}/action`);
check('대리 정정 200', r.status === 200, `${r.status} ${JSON.stringify(r.body).slice(0, 150)}`);
// 원래 수수료 행은 그대로 두고 차액을 visit_amount_correction에 남긴다(정산이 더해 계산)
const fee2 = feeAmt + +one(`SELECT COALESCE(SUM(fee_difference),0) FROM visit_amount_correction WHERE reservation_id=${next.id}`);
check('정정 뒤 수수료(원래 + 차액) = 50,000 × 비율', fee2 === Math.floor(50000 * +fee[0][1]), `${feeAmt} → ${fee2}`);
check('B 지갑 차액만큼 더 빠짐', wB1 - walletOf('store', storeB) === fee2 - feeAmt, `${wB1} → ${walletOf('store', storeB)}`);
r = await assoc.post(`/api/v1/association/visit-reports/${rep1}/action`);
check('대리 처리 두 번 → 거절', r.status >= 400, `${r.status}`);

// ── 일반 예약 방문 → 수수료 없음
await clock({ at: new Date(Date.parse(cAt) + 3600e3).toISOString() });
r = await ownerB.post(`/api/v1/owner/reservations/${plain.id}/visit`, { visitAmount: 20000 });
check('일반 예약 방문 200 · 수수료 없음', r.status === 200 && +one(`SELECT COUNT(*) FROM referral_fee WHERE reservation_id=${plain.id}`) === 0, `${r.status}`);

// ── 미처리 D: 예약일 다음 날 끝 → 자동 취소(환불 없음)
const dDay = kstDate(1, now0);
await clock({ at: new Date(`${dDay}T00:00:00+09:00`).getTime() + 2 * 86400e3 + 3600e3 > Date.parse((await assoc.get('/api/v1/demo/clock')).body.now) ? new Date(new Date(`${dDay}T00:00:00+09:00`).getTime() + 2 * 86400e3 + 3600e3).toISOString() : (await assoc.get('/api/v1/demo/clock')).body.now });
const dRow = sql(`SELECT status, cancel_reason, IFNULL(refund_amount,'-'), IFNULL(cancel_detail,'-') FROM reservation WHERE id=${noProc.id}`)[0];
check('다음 날 끝나면 자동 취소(auto_canceled)', dRow?.[0] === 'canceled' && dRow?.[1] === 'auto_canceled', dRow?.join('/'));
const dNet = +one(`SELECT -COALESCE(SUM(amount),0) FROM wallet_tx WHERE reservation_id=${noProc.id}`);
check('일반 자동 취소는 환불 없음(예약금 10,000 그대로 지출)', dNet === 10000, `${dNet}`);
r = await ownerA.post(`/api/v1/owner/reservations/${noProc.id}/visit`, { visitAmount: 15000 });
check('자동 취소 뒤 사장님 방문 처리 → 거절', r.status === 409, `${r.status}`);

// ── 미처리 신고 → 사장님 확인 요청 → 답변 → 인정 → 늦은 방문 대리 처리
r = await cust.post(`/api/v1/reservations/${noProc.id}/visit-reports`, { type: 'not_processed' });
check('미처리 신고 201', r.status === 201, `${r.status} ${JSON.stringify(r.body).slice(0, 120)}`);
const rep2 = r.body.id;
r = await assoc.post(`/api/v1/association/visit-reports/${rep2}/owner-check`);
check('사장님 확인 요청 200', r.status === 200, `${r.status}`);
const ownerRep = (await ownerA.get('/api/v1/owner/visit-reports')).body;
check('사장님 신고 목록에 보임', JSON.stringify(ownerRep).includes(`"${rep2}"`) || JSON.stringify(ownerRep).includes(`:${rep2},`));
r = await ownerA.post(`/api/v1/owner/visit-reports/${rep2}/reply`, { reply: '방문했어요', evidence: '카드 영수증' });
check('사장님 답변 200', r.status === 200, `${r.status}`);

// ── 정산: 신고가 조치 대기면 확정 막힘
const month = dDay.slice(0, 7);
r = await assoc.post(`/api/v1/association/visit-reports/${rep2}/result`, { result: 'valid', acceptedAmount: 15000, reason: '확인됨' });
check('미처리 신고 인정 → action_pending', r.status === 200 && r.body.status === 'action_pending', `${r.status} ${r.body?.status}`);
const [y, m] = month.split('-').map(Number);
const nextMonth8 = new Date(`${m === 12 ? y + 1 : y}-${String(m === 12 ? 1 : m + 1).padStart(2, '0')}-08T01:00:00+09:00`).toISOString();
await clock({ at: nextMonth8 });
r = await assoc.post(`/api/v1/association/settlements/${month}/confirm`);
check('조치 대기 신고가 있으면 확정 409', r.status === 409, `${r.status} ${JSON.stringify(r.body).slice(0, 150)}`);
r = await assoc.post(`/api/v1/association/visit-reports/${rep2}/action`);
check('늦은 방문 대리 처리 200', r.status === 200, `${r.status} ${JSON.stringify(r.body).slice(0, 150)}`);
const dRow2 = sql(`SELECT status, IFNULL(cancel_reason,'-'), visit_amount FROM reservation WHERE id=${noProc.id}`)[0];
check('늦은 방문 → visited · 취소 사유 지움 · 금액 15,000', dRow2?.[0] === 'visited' && dRow2?.[1] === '-' && +dRow2?.[2] === 15000, dRow2?.join('/'));
// 이 달의 다른 미처리 신고(시드 · 이전 실행)를 불인정으로 정리
for (const [id, st] of sql(`SELECT v.id, v.status FROM visit_report v WHERE v.status IN ('received','owner_check_requested')`)) {
  if (st === 'received') await assoc.post(`/api/v1/association/visit-reports/${id}/owner-check`);
  await assoc.post(`/api/v1/association/visit-reports/${id}/result`, { result: 'invalid', reason: '테스트 정리' });
}
for (const [id] of sql(`SELECT id FROM visit_report WHERE status='action_pending'`)) await assoc.post(`/api/v1/association/visit-reports/${id}/action`);
const st = (await assoc.get(`/api/v1/association/settlements/${month}`)).body;
check('정리 뒤 확정 가능', st.canConfirm === true, `unprocessed=${st.unprocessedReportCount} canConfirm=${st.canConfirm}`);
r = await assoc.post(`/api/v1/association/settlements/${month}/confirm`);
check('정산 확정 200', r.status === 200, `${r.status} ${JSON.stringify(r.body).slice(0, 150)}`);
r = await assoc.post(`/api/v1/association/settlements/${month}/confirm`);
check('정산 확정 두 번 → 거절 또는 그대로', r.status === 409 || r.status === 200, `${r.status}`);
// 확정된 달 예약에 새 신고 → 막힘
r = await cust.post(`/api/v1/reservations/${plain.id}/visit-reports`, { type: 'amount' });
check('확정된 달 예약 신고 → 거절', r.status >= 400, `${r.status} ${r.body?.error?.code}`);

await new Session('reset').login('demoassoc').then(async () => {});
await assoc.del('/api/v1/demo/clock');
invariants('t3');
process.exit(summary() ? 1 : 0);

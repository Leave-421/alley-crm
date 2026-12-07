// 5 · 지연 입력 · 내 예약(예정/지난, cancelable · refundIfCanceled) · 비회원 흐름(신청 · 조회 · 변경 · 취소 · IDOR · 지연)
import { Session, check, invariants, summary, one, sql, kst, kstDate } from './lib.mjs';

const assoc = new Session('assoc'); await assoc.login('demoassoc');
const owner = new Session('owner'); await owner.login('demoowner');
const cust = new Session('cust'); await cust.login('democustomer');
const storeId = one(`SELECT store_id FROM account WHERE login_id='demoowner'`);
await assoc.del('/api/v1/demo/clock');
await cust.post('/api/v1/wallets/me/charge', { amount: 200000 });
let s = (await owner.get('/api/v1/owner/reservation-settings')).body;
await owner.put('/api/v1/owner/reservation-settings', { slotMinutes: s.slotMinutes, capacityPerSlot: 3, maxPartySize: 6, bookingWindowDays: 7, cancelDeadlineHours: 2, lateCancelRefundRate: 0.5, depositPerPerson: 10000 });
const custId = one(`SELECT c.id FROM customer c JOIN account a ON a.id=c.account_id WHERE a.login_id='democustomer'`);
const taken = () => new Set(sql(`SELECT DATE_FORMAT(start_at,'%Y-%m-%dT%H:%i:00Z') FROM reservation WHERE customer_id=${custId} AND status='confirmed'`).map((r) => r[0]));
const slot = async (d, i = 0) => { const m = taken(); return (await cust.get(`/api/v1/stores/${storeId}/available-slots?date=${kstDate(d)}`)).body.slots.filter((x) => x.available && !m.has(x.startAt)).map((x) => x.startAt)[i]; };
const now = async () => Date.parse((await assoc.get('/api/v1/demo/clock')).body.now);

// ── 지연 입력
const r = (await cust.post('/api/v1/reservations', { storeId, startAt: await slot(2, 0), partySize: 2, shareConsent: true })).body;
let d = await cust.post(`/api/v1/reservations/${r.id}/delay`, { delayMinutes: 20 });
check('지연 20분 200 · 도착 = 예약 + 20분', d.status === 200 && Date.parse(d.body.expectedArrivalAt) - Date.parse(r.startAt) === 20 * 60e3, `${d.status} ${JSON.stringify(d.body)}`);
check('예약 시각은 그대로', one(`SELECT DATE_FORMAT(start_at,'%Y-%m-%dT%H:%i:00Z') FROM reservation WHERE id=${r.id}`) === r.startAt);
d = await cust.post(`/api/v1/reservations/${r.id}/delay`, { delayMinutes: 30 });
check('다시 입력 → 새 값(30분)', d.status === 200 && Date.parse(d.body.expectedArrivalAt) - Date.parse(r.startAt) === 30 * 60e3);
const ownerList = (await owner.get(`/api/v1/owner/reservations?date=${kstDate(2)}`)).body;
const row = (ownerList.items ?? ownerList).find?.((x) => x.id === String(r.id));
check('사장님 목록 expectedArrivalAt 보임', row?.expectedArrivalAt && Date.parse(row.expectedArrivalAt) - Date.parse(r.startAt) === 30 * 60e3, JSON.stringify(row ?? ownerList).slice(0, 150));
await new Promise((ok) => setTimeout(ok, 800));
check('사장님에게 delay_reported 알림', +one(`SELECT COUNT(*) FROM notification n JOIN account a ON a.id=n.recipient_id WHERE a.login_id='demoowner' AND n.type='delay_reported' AND n.payload LIKE '%"${r.id}"%'`) >= 1);
check('지연 0분 → 400', (await cust.post(`/api/v1/reservations/${r.id}/delay`, { delayMinutes: 0 })).status === 400);
check('지연 121분 → 400', (await cust.post(`/api/v1/reservations/${r.id}/delay`, { delayMinutes: 121 })).status === 400);
const other = new Session('other'); const ol = 'itdl' + Date.now().toString().slice(-6);
await other.post('/api/v1/auth/signup', { loginId: ol, password: 'localpw12', name: '남' }); await other.login(ol, 'localpw12');
check('남의 예약 지연 → 404', (await other.post(`/api/v1/reservations/${r.id}/delay`, { delayMinutes: 10 })).status === 404);
// 예약 시각 + 1시간: 됨 / + 2시간 1분: 409
await assoc.post('/api/v1/demo/clock', { at: new Date(Date.parse(r.startAt) + 3600e3).toISOString() });
check('예약 1시간 뒤 지연 입력 200', (await cust.post(`/api/v1/reservations/${r.id}/delay`, { delayMinutes: 10 })).status === 200);
await assoc.post('/api/v1/demo/clock', { at: new Date(Date.parse(r.startAt) + 121 * 60e3).toISOString() });
check('예약 2시간 지나면 409', (await cust.post(`/api/v1/reservations/${r.id}/delay`, { delayMinutes: 10 })).status === 409);
await assoc.del('/api/v1/demo/clock');

// ── 내 예약: cancelable · refundIfCanceled (24h 전 100% / 마감 전 50% / 마감 뒤 불가)
const rA = (await cust.post('/api/v1/reservations', { storeId, startAt: await slot(3, 0), partySize: 2, shareConsent: true })).body;
const mineOf = async (id) => (await cust.get('/api/v1/reservations/mine')).body.items.flatMap((g) => g.reservations).find((x) => x.id === String(id));
let m = await mineOf(rA.id);
check('24h 전: cancelable · 환불 20,000', m?.cancelable === true && m.refundIfCanceled === 20000, JSON.stringify(m)?.slice(0, 160));
await assoc.post('/api/v1/demo/clock', { at: new Date(Date.parse(rA.startAt) - 5 * 3600e3).toISOString() });
m = await mineOf(rA.id);
check('5시간 전(마감 2시간 전보다 이전): 환불 10,000', m?.cancelable === true && m.refundIfCanceled === 10000, `${m?.cancelable} ${m?.refundIfCanceled}`);
await assoc.post('/api/v1/demo/clock', { at: new Date(Date.parse(rA.startAt) - 3600e3).toISOString() });
m = await mineOf(rA.id);
check('1시간 전(마감 뒤): cancelable=false · null', m?.cancelable === false && m.refundIfCanceled === null, `${m?.cancelable} ${m?.refundIfCanceled}`);
check('마감 뒤 취소 409', (await cust.post(`/api/v1/reservations/${rA.id}/cancel`)).status === 409);
check('마감 뒤 변경 409', (await cust.post(`/api/v1/reservations/${rA.id}/change`, { partySize: 3 })).status === 409);
await assoc.del('/api/v1/demo/clock');

// ── 비회원 흐름
const tail = String(Date.now()).slice(-4); const phone = '0107771' + tail;
const g = new Session('guest');
const gr = await g.post('/api/v1/reservations', { storeId, startAt: await slot(4, 1), partySize: 2, shareConsent: true, guest: { name: '비회원', phone } });
check('비회원 신청 201 · 확정', gr.status === 201 && gr.body.status === 'confirmed', `${gr.status}`);
check('비회원 예약금 기록(전화번호 deposit_paid 20,000)', +one(`SELECT -SUM(amount) FROM wallet_tx WHERE reservation_id=${gr.body.id} AND type='deposit_paid'`) === 20000);
const bad = new Session('bad');
check('전화번호 틀리면 401', (await bad.post('/api/v1/guest/lookup', { reservationNo: gr.body.reservationNo, phone: '01000000000' })).status === 401);
const lk = await g.post('/api/v1/guest/lookup', { reservationNo: gr.body.reservationNo.toLowerCase(), phone }); g.cookies.delete('XSRF-TOKEN');
check('예약번호 소문자로도 조회 200', lk.status === 200 && lk.body.id === gr.body.id, `${lk.status}`);
check('조회 응답에 이름 · 전화번호 없음', !JSON.stringify(lk.body).includes(phone) && !JSON.stringify(lk.body).includes('비회원'));
const gl = (await g.get('/api/v1/guest/reservations')).body;
check('비회원 목록에 cancelable · refundIfCanceled', gl.items?.some((x) => x.id === gr.body.id && x.cancelable === true && x.refundIfCanceled === 20000), JSON.stringify(gl).slice(0, 150));
check('비회원 세션으로 회원 경로 → 403', (await g.get('/api/v1/reservations/mine')).status === 403);
check('비회원 세션으로 남의 예약 취소 → 404', (await g.post(`/api/v1/guest/reservations/${rA.id}/cancel`)).status === 404);
const gc = await g.post(`/api/v1/guest/reservations/${gr.body.id}/change`, { partySize: 3 });
check('비회원 인원 변경 200 · 차액 10,000 기록', gc.status === 200 && +one(`SELECT -SUM(amount) FROM wallet_tx WHERE reservation_id=${gr.body.id} AND type LIKE 'deposit%'`) === 30000, `${gc.status}`);
const gd = await g.post(`/api/v1/guest/reservations/${gr.body.id}/delay`, { delayMinutes: 10 });
check('비회원 지연 입력 200(POST /guest/reservations/{id}/delay)', gd.status === 200, `${gd.status} ${gd.body?.error?.code}`);
const gx = await g.post(`/api/v1/guest/reservations/${gr.body.id}/cancel`);
check('비회원 취소 200 · 30,000 환불 기록', gx.status === 200 && +one(`SELECT -SUM(amount) FROM wallet_tx WHERE reservation_id=${gr.body.id}`) === 0, `${gx.status}`);
check('계정 세션으로 비회원 목록 → 403', (await cust.get('/api/v1/guest/reservations')).status === 403);
check('로그인 안 함 비회원 목록 → 401', (await new Session('anon').get('/api/v1/guest/reservations')).status === 401);

// 정리
await cust.post(`/api/v1/reservations/${r.id}/cancel`);
invariants('t5');
process.exit(summary() ? 1 : 0);

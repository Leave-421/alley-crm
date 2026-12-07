// 상인회 화면 흐름 준비: 2027-01 방문 1건 + 금액 신고 1건(접수). 결과 { rid, rep }를 출력
import { Session, one, sql } from './lib.mjs';
const assoc = new Session('a'); await assoc.login('demoassoc');
const c = new Session('c'); await c.login('democustomer');
const owner = new Session('o'); await owner.login('demoowner');
const storeId = one(`SELECT store_id FROM account WHERE login_id='demoowner'`);
await owner.del('/api/v1/owner/store/closure');
await assoc.post('/api/v1/demo/clock', { at: '2027-01-05T01:00:00Z' });
const custId = one(`SELECT c.id FROM customer c JOIN account a ON a.id=c.account_id WHERE a.login_id='democustomer'`);
const mine = new Set(sql(`SELECT DATE_FORMAT(start_at,'%Y-%m-%dT%H:%i:00Z') FROM reservation WHERE customer_id=${custId} AND status IN ('confirmed','visited')`).map((x) => x[0]));
const at = (await c.get(`/api/v1/stores/${storeId}/available-slots?date=2027-01-05`)).body.slots.find((x) => x.available && !mine.has(x.startAt)).startAt;
const r = await c.post('/api/v1/reservations', { storeId, startAt: at, partySize: 2, shareConsent: true });
if (r.status !== 201) { console.log('예약 실패', r.status, JSON.stringify(r.body)); process.exit(1); }
await assoc.post('/api/v1/demo/clock', { at: new Date(Date.parse(at) + 10 * 60e3).toISOString() });
const v = await owner.post(`/api/v1/owner/reservations/${r.body.id}/visit`, { visitAmount: 30000 });
if (v.status !== 200) { console.log('방문 처리 실패', v.status, JSON.stringify(v.body)); process.exit(1); }
const rep = await c.post(`/api/v1/reservations/${r.body.id}/visit-reports`, { type: 'amount' });
if (rep.status !== 201 && rep.status !== 200) { console.log('신고 실패', rep.status, JSON.stringify(rep.body)); process.exit(1); }
console.log(JSON.stringify({ rid: r.body.id, rep: rep.body.id, no: r.body.reservationNo }));

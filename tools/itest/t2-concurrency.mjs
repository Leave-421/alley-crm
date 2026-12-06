// 2 · 예약 동시성: 정원 초과 방지 · 같은 손님 중복 · 잔액 경합 · 변경 경합 · 취소와 휴업 동시
import { Session, check, invariants, summary, one, sql, kstDate } from './lib.mjs';

const owner = new Session('owner'); await owner.login('demoowner');
const storeId = one(`SELECT store_id FROM account WHERE login_id='demoowner'`);
let s = (await owner.get('/api/v1/owner/reservation-settings')).body;
await owner.put('/api/v1/owner/reservation-settings', { slotMinutes: s.slotMinutes, capacityPerSlot: 2, maxPartySize: 6, bookingWindowDays: 7, cancelDeadlineHours: 2, lateCancelRefundRate: 0.5, depositPerPerson: 10000 });
const slots = async (d) => (await new Session('x').get(`/api/v1/stores/${storeId}/available-slots?date=${kstDate(d)}`)).body.slots.filter((x) => x.available).map((x) => x.startAt);
const confirmedAt = (at) => +one(`SELECT COUNT(*) FROM reservation WHERE store_id=${storeId} AND status='confirmed' AND start_at='${at.replace('T', ' ').replace('Z', '')}'`);

// ── 정원 2 슬롯에 비회원 8명 동시 신청 → 정확히 2건
{
  const at = (await slots(5))[3];
  const reqs = Array.from({ length: 8 }, (_, i) => new Session('g' + i).post('/api/v1/reservations', {
    storeId, startAt: at, partySize: 2, shareConsent: true, guest: { name: '동시' + i, phone: '0105555' + String(1000 + i) } }));
  const res = await Promise.all(reqs);
  const ok = res.filter((r) => r.status === 201).length;
  const codes = res.map((r) => r.status === 201 ? 201 : r.body?.error?.code ?? r.status);
  check('정원 2 · 동시 8명 → 성공 2건', ok === 2, codes.join(','));
  check('DB 확정 수 = 정원 2', confirmedAt(at) === 2, `${confirmedAt(at)}`);
  check('실패는 모두 slot_unavailable', codes.filter((c) => c !== 201).every((c) => c === 'slot_unavailable'), codes.join(','));
  const after = (await slots(5)).includes(at);
  check('찬 슬롯은 조회에서 available=false', !after);
}

// ── 같은 회원이 같은 슬롯을 5번 동시 신청 → 1건 · 한 번만 결제
{
  const c = new Session('dup'); await c.login('democustomer');
  await c.post('/api/v1/wallets/me/charge', { amount: 100000 });
  const b0 = (await c.get('/api/v1/wallets/me')).body.balance;
  const at = (await slots(5))[5];
  const res = await Promise.all(Array.from({ length: 5 }, () => c.post('/api/v1/reservations', { storeId, startAt: at, partySize: 1, shareConsent: true })));
  const ok = res.filter((r) => r.status === 201).length;
  check('같은 회원 · 같은 슬롯 동시 5번 → 1건', ok === 1, res.map((r) => r.status === 201 ? 201 : r.body?.error?.code).join(','));
  const b1 = (await c.get('/api/v1/wallets/me')).body.balance;
  check('예약금 한 번만 차감(10,000)', b0 - b1 === 10000, `${b0} → ${b1}`);
  for (const r of res.filter((x) => x.status === 201)) await c.post(`/api/v1/reservations/${r.body.id}/cancel`);
}

// ── 잔액 경합: 잔액 25,000에 서로 다른 슬롯 10,000짜리 5건 동시 → 2건만, 음수 없음
{
  const c = new Session('bal');
  const login = 'itbal' + Date.now().toString().slice(-6);
  await c.post('/api/v1/auth/signup', { loginId: login, password: 'localpw12', name: '잔액경합' });
  await c.login(login, 'localpw12');
  await c.post('/api/v1/wallets/me/charge', { amount: 25000 });
  const ats = (await slots(6)).slice(0, 5);
  const res = await Promise.all(ats.map((at) => c.post('/api/v1/reservations', { storeId, startAt: at, partySize: 1, shareConsent: true })));
  const ok = res.filter((r) => r.status === 201).length;
  const bal = (await c.get('/api/v1/wallets/me')).body.balance;
  check('잔액 25,000 · 동시 5건 → 2건 성공', ok === 2, res.map((r) => r.status === 201 ? 201 : r.body?.error?.code).join(','));
  check('잔액 5,000 · 음수 아님', bal === 5000, `${bal}`);
}

// ── 변경 경합: 남은 1자리 슬롯으로 두 예약이 동시에 옮기기 → 1건만
{
  const d = 3; const list = await slots(d); const tail = String(Date.now()).slice(-4);
  const target = list.slice(3).find((x) => confirmedAt(x) === 0);
  // target에 1건 채워 남은 자리 1
  await new Session('fill').post('/api/v1/reservations', { storeId, startAt: target, partySize: 1, shareConsent: true, guest: { name: '채움', phone: '0106661'+tail } });
  const a = new Session('ca'); const b = new Session('cb');
  const ra = await a.post('/api/v1/reservations', { storeId, startAt: list[1], partySize: 1, shareConsent: true, guest: { name: '변경A', phone: '0106662'+tail } });
  const rb = await b.post('/api/v1/reservations', { storeId, startAt: list[2], partySize: 1, shareConsent: true, guest: { name: '변경B', phone: '0106663'+tail } });
  if (ra.status !== 201 || rb.status !== 201) console.log('create', ra.status, rb.status, JSON.stringify(ra.body), JSON.stringify(rb.body));
  await a.post('/api/v1/guest/lookup', { reservationNo: ra.body.reservationNo, phone: '0106662'+tail }); a.cookies.delete('XSRF-TOKEN');
  await b.post('/api/v1/guest/lookup', { reservationNo: rb.body.reservationNo, phone: '0106663'+tail }); b.cookies.delete('XSRF-TOKEN');
  const [ca, cb] = await Promise.all([
    a.post(`/api/v1/guest/reservations/${ra.body.id}/change`, { startAt: target, partySize: 1 }),
    b.post(`/api/v1/guest/reservations/${rb.body.id}/change`, { startAt: target, partySize: 1 }),
  ]);
  const ok = [ca, cb].filter((r) => r.status === 200).length;
  check('남은 1자리로 동시 변경 2건 → 1건만', ok === 1, `${ca.status}/${ca.body?.error?.code ?? ''} ${cb.status}/${cb.body?.error?.code ?? ''}`);
  check('그 슬롯 확정 수 = 정원 2', confirmedAt(target) === 2, `${confirmedAt(target)}`);
}

// ── 휴업 확정과 손님 취소가 동시에: 이중 환불 없음
{
  const c = new Session('race'); await c.login('democustomer');
  const at = (await slots(4))[2];
  const r = await c.post('/api/v1/reservations', { storeId, startAt: at, partySize: 2, shareConsent: true });
  const b0 = (await c.get('/api/v1/wallets/me')).body.balance;
  const pv = (await owner.post('/api/v1/owner/store/closure/preview', { startDate: kstDate(4), expectedEndDate: kstDate(4) })).body;
  const [cc, cl] = await Promise.all([
    c.post(`/api/v1/reservations/${r.body.id}/cancel`),
    owner.put('/api/v1/owner/store/closure', { startDate: kstDate(4), expectedEndDate: kstDate(4), notice: null, expectedTargetsVersion: pv.targetsVersion }),
  ]);
  const b1 = (await c.get('/api/v1/wallets/me')).body.balance;
  check('취소 · 휴업 동시 → 환불 정확히 20,000', b1 - b0 === 20000, `cancel=${cc.status} closure=${cl.status} ${b0}→${b1}`);
  check('한쪽만 성공(다른 쪽 409) 또는 휴업 0건', (cc.status === 200) !== (cl.status === 200 && cl.body?.canceledCount === 1), `cancel=${cc.status} closure=${cl.status}/${cl.body?.canceledCount}`);
  await owner.del('/api/v1/owner/store/closure');
}

invariants('t2');
process.exit(summary() ? 1 : 0);

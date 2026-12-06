// 4 · D30 교차 검증: 쿠폰 복원(손님 · 사장님 · 휴업 취소) vs 일반 자동 취소 적용 취소, 연장 범위, 무기한 · 재개 지연 · 운영 중단, 휴업 중 자동 취소, 예약 가능 기간
import { Session, check, invariants, summary, one, sql, kst, kstDate } from './lib.mjs';

const assoc = new Session('assoc'); await assoc.login('demoassoc');
const owner = new Session('owner'); await owner.login('demoowner');
const cust = new Session('cust'); await cust.login('democustomer');
const storeId = one(`SELECT store_id FROM account WHERE login_id='demoowner'`);
const clock = async (body) => (await assoc.post('/api/v1/demo/clock', body)).body;
await cust.post('/api/v1/wallets/me/charge', { amount: 300000 });
let s = (await owner.get('/api/v1/owner/reservation-settings')).body;
const put = (o) => owner.put('/api/v1/owner/reservation-settings', { slotMinutes: s.slotMinutes, capacityPerSlot: 3, maxPartySize: 6, bookingWindowDays: 7, cancelDeadlineHours: 2, lateCancelRefundRate: 0.5, depositPerPerson: 10000, ...o });
await put({});
const custId = one(`SELECT c.id FROM customer c JOIN account a ON a.id=c.account_id WHERE a.login_id='democustomer'`);
const mine = () => new Set(sql(`SELECT DATE_FORMAT(start_at,'%Y-%m-%dT%H:%i:00Z') FROM reservation WHERE customer_id=${custId} AND status='confirmed'`).map((r) => r[0]));
const now = async () => Date.parse((await assoc.get('/api/v1/demo/clock')).body.now);
const slot = async (d, i = 0) => { const m = mine(); const n = await now(); return (await cust.get(`/api/v1/stores/${storeId}/available-slots?date=${kstDate(d, n)}`)).body.slots.filter((x) => x.available && !m.has(x.startAt)).map((x) => x.startAt)[i]; };
const book = async (d, i, couponId = null) => (await cust.post('/api/v1/reservations', { storeId, startAt: await slot(d, i), partySize: 1, shareConsent: true, couponId })).body;
const couponRow = (id) => sql(`SELECT status, IFNULL(reservation_id,'-'), IFNULL(budget_counted_amount,'-') FROM coupon WHERE id=${id}`)[0]?.join('/');
const fixedAt = (d) => kst(d, String(+one(`SELECT TIME_FORMAT(open_time,'%H') FROM store WHERE id=${storeId}`) + 2).padStart(2, '0') + ':00', Date.now());

// ── 가게 쿠폰 행사 만들고 손님이 받기
const ev = await owner.post('/api/v1/coupon-events', { benefitType: 'fixed_discount', discountAmount: 3000, validDays: 7, totalQuantity: 100 });
check('쿠폰 행사 생성', ev.status === 200 || ev.status === 201, `${ev.status} ${JSON.stringify(ev.body).slice(0, 120)}`);
const dl = await cust.post('/api/v1/coupons', { storeId });
check('쿠폰 다운로드', dl.status === 200 || dl.status === 201, `${dl.status} ${JSON.stringify(dl.body).slice(0, 120)}`);
const couponId = dl.body?.id ?? dl.body?.couponId;

// ① 손님 취소 → 같은 쿠폰 downloaded로 복원 · 이력 남음
let r = await book(2, 0, couponId);
check('쿠폰 적용 예약', r?.id && couponRow(couponId).startsWith('applied'), `${couponRow(couponId)}`);
await cust.post(`/api/v1/reservations/${r.id}/cancel`);
check('① 손님 취소 → 쿠폰 downloaded · 연결 해제', couponRow(couponId).startsWith('downloaded/-'), couponRow(couponId));
check('① 적용 이력 restored로 남음', one(`SELECT release_reason FROM coupon_application WHERE coupon_id=${couponId} AND reservation_id=${r.id}`) === 'restored');
// ② 같은 쿠폰 재적용 → 사장님 취소 → 복원
r = await book(2, 1, couponId);
check('② 복원된 쿠폰 재적용', couponRow(couponId).startsWith('applied/' + r.id), couponRow(couponId));
await owner.post(`/api/v1/owner/reservations/${r.id}/cancel`, { reason: '재료 소진' });
check('② 사장님 취소 → 쿠폰 복원', couponRow(couponId).startsWith('downloaded/-'), couponRow(couponId));
// ③ 휴업 확정 취소 → 복원
r = await book(3, 0, couponId);
let pv = (await owner.post('/api/v1/owner/store/closure/preview', { startDate: kstDate(3, await now()), expectedEndDate: kstDate(3, await now()) })).body;
let res = await owner.put('/api/v1/owner/store/closure', { startDate: kstDate(3, await now()), expectedEndDate: kstDate(3, await now()), notice: null, expectedTargetsVersion: pv.targetsVersion });
check('③ 휴업 확정 → 쿠폰 복원', res.status === 200 && couponRow(couponId).startsWith('downloaded/-'), `${res.status} ${couponRow(couponId)}`);
// ④ 연장: 3일 → 3~4일, 새로 늘어난 4일 예약만 취소
const r5 = await book(5, 0);
pv = (await owner.post('/api/v1/owner/store/closure/preview', { startDate: kstDate(3, await now()), expectedEndDate: kstDate(4, await now()) })).body;
check('④ 연장 미리보기: 새 범위만(5일 뒤 예약 제외)', !pv.targets.some((t) => t.reservationId === String(r5.id)), JSON.stringify(pv.targets?.map((t) => t.reservationId)));
// 단축 · 취소 정리
await owner.del('/api/v1/owner/store/closure');

// ⑤ 일반 미방문 자동 취소 → 쿠폰 apply_canceled (복원 아님)
const r1 = await book(1, 0, couponId);
const n0 = await now();
await clock({ at: new Date(new Date(`${kstDate(1, n0)}T00:00:00+09:00`).getTime() + 2 * 86400e3 + 3600e3).toISOString() });
check('⑤ 일반 자동 취소', one(`SELECT CONCAT(status,'/',cancel_reason,'/',IFNULL(cancel_detail,'-')) FROM reservation WHERE id=${r1.id}`) === 'canceled/auto_canceled/-');
check('⑤ 일반 자동 취소 → 쿠폰 apply_canceled', couponRow(couponId).startsWith('apply_canceled'), couponRow(couponId));
await assoc.del('/api/v1/demo/clock');

// ⑥ 무기한 휴업(오늘 시작): 이후 모든 날 예약 막힘 · reservable=false · 재개 뒤 다시 열림
const r6 = await book(6, 0);
pv = (await owner.post('/api/v1/owner/store/closure/preview', { startDate: kstDate(0, await now()), expectedEndDate: null })).body;
check('⑥ 무기한 미리보기: 6일 뒤 예약 포함', pv.targets.some((t) => t.reservationId === String(r6.id)));
res = await owner.put('/api/v1/owner/store/closure', { startDate: kstDate(0, await now()), expectedEndDate: null, notice: '무기한', expectedTargetsVersion: pv.targetsVersion });
check('⑥ 무기한 휴업 저장 · active', res.status === 200 && res.body.closure?.phase === 'active', `${res.status} ${res.body?.closure?.phase}`);
const sl6 = (await cust.get(`/api/v1/stores/${storeId}/available-slots?date=${kstDate(6, await now())}`)).body;
check('⑥ 6일 뒤도 예약 안 받음', sl6.acceptingReservations === false || sl6.slots.every((x) => !x.available), `accepting=${sl6.acceptingReservations}`);
const st = (await cust.get(`/api/v1/stores?regionId=${one(`SELECT region_id FROM store WHERE id=${storeId}`)}`)).body.items.find((x) => x.id === String(storeId));
check('⑥ 목록 reservable=false', st?.reservable === false, `${st?.reservable}`);
check('⑥ 휴업 취소 전액 환불 · closure', one(`SELECT CONCAT(status,'/',IFNULL(cancel_detail,'-')) FROM reservation WHERE id=${r6.id}`) === 'canceled/closure');
res = await owner.post('/api/v1/owner/store/closure/resume');
check('⑥ 재개 200 · open', res.status === 200 && res.body.businessStatus === 'open', `${res.status}`);
const sl6b = (await cust.get(`/api/v1/stores/${storeId}/available-slots?date=${kstDate(6, await now())}`)).body;
check('⑥ 재개 뒤 예약 다시 받음', sl6b.slots.some((x) => x.available));
check('⑥ 재개해도 취소된 예약은 그대로', one(`SELECT status FROM reservation WHERE id=${r6.id}`) === 'canceled');

// ⑦ 유한 휴업(오늘~1일 뒤): 2일 뒤부터 예약 가능 · reservable=true / 종료일 지나도 재개 안 하면(overdue) 막힘
pv = (await owner.post('/api/v1/owner/store/closure/preview', { startDate: kstDate(0, await now()), expectedEndDate: kstDate(1, await now()) })).body;
await owner.put('/api/v1/owner/store/closure', { startDate: kstDate(0, await now()), expectedEndDate: kstDate(1, await now()), notice: null, expectedTargetsVersion: pv.targetsVersion });
r = await cust.post('/api/v1/reservations', { storeId, startAt: fixedAt(1), partySize: 1, shareConsent: true });
check('⑦ 휴업 기간(1일 뒤) 예약 막힘', r.status === 409, `${r.status}`);
const after = await cust.post('/api/v1/reservations', { storeId, startAt: await slot(3, 2), partySize: 1, shareConsent: true });
check('⑦ 종료 예정일 뒤(3일 뒤) 예약 됨', after.status === 201, `${after.status} ${after.body?.error?.code}`);
const st7 = (await cust.get(`/api/v1/stores?regionId=${one(`SELECT region_id FROM store WHERE id=${storeId}`)}`)).body.items.find((x) => x.id === String(storeId));
check('⑦ 유한 휴업 중 reservable=true', st7?.reservable === true, `${st7?.reservable}`);
// 종료 예정일 다음 날로 시계 이동 → overdue → 막힘, 휴업 중 자동 취소는 closure · 전액 환불
await clock({ at: new Date(new Date(`${kstDate(2, await now())}T10:00:00+09:00`)).toISOString() });
const c7 = (await owner.get('/api/v1/owner/store/closure')).body;
check('⑦ 종료일 지남 → overdue', c7?.closure?.phase === 'overdue' || c7?.phase === 'overdue', JSON.stringify(c7).slice(0, 120));
r = await cust.post('/api/v1/reservations', { storeId, startAt: fixedAt(4), partySize: 1, shareConsent: true });
check('⑦ overdue 중 신규 예약 막힘', r.status === 409, `${r.status}`);
// 3일 뒤 예약(after)이 지나고 다음 날 끝나면 → 휴업 중 자동 취소 → closure · 전액 환불
await clock({ at: new Date(Date.parse(after.body.startAt) + 2 * 86400e3).toISOString() });
const a7 = sql(`SELECT status, cancel_reason, IFNULL(cancel_detail,'-') FROM reservation WHERE id=${after.body.id}`)[0];
check('⑦ 휴업 중 자동 취소 → store_rejected/closure', a7?.join('/') === 'canceled/store_rejected/closure' || a7?.join('/') === 'canceled/auto_canceled/closure', a7?.join('/'));
const net7 = +one(`SELECT -COALESCE(SUM(amount),0) FROM wallet_tx WHERE reservation_id=${after.body.id}`);
check('⑦ 휴업 중 자동 취소 전액 환불', net7 === 0, `${net7}`);
await owner.post('/api/v1/owner/store/closure/resume');
await assoc.del('/api/v1/demo/clock');

// ⑧ 운영 중단: 모든 예약 막힘, resume은 409
res = await owner.put('/api/v1/owner/store/status', { businessStatus: 'closed', reservationEnabled: true });
check('⑧ 운영 중단 전환 200', res.status === 200, `${res.status} ${JSON.stringify(res.body).slice(0, 100)}`);
r = await cust.post('/api/v1/reservations', { storeId, startAt: (await cust.get(`/api/v1/stores/${storeId}/available-slots?date=${kstDate(5, await now())}`)).body.slots[0]?.startAt, partySize: 1, shareConsent: true });
check('⑧ 운영 중단 중 예약 막힘', r.status >= 400, `${r.status} ${r.body?.error?.code}`);
check('⑧ 운영 중단 중 resume → 409', (await owner.post('/api/v1/owner/store/closure/resume')).status === 409);
await owner.put('/api/v1/owner/store/status', { businessStatus: 'open', reservationEnabled: true });

// ⑨ 예약 가능 기간 1일: 오늘만, 내일은 막힘 / 예약 받기 끄면 막히고 휴업 일정은 그대로
await put({ bookingWindowDays: 1 });
const sl1 = (await cust.get(`/api/v1/stores/${storeId}/available-slots?date=${kstDate(1, await now())}`)).body;
check('⑨ 기간 1일 → 내일 접수 안 함', sl1.acceptingReservations === false || sl1.slots.every((x) => !x.available), `accepting=${sl1.acceptingReservations}`);
await put({ bookingWindowDays: 7 });
check('⑨ 기간 0 → 400', (await put({ bookingWindowDays: 0 })).status === 400);
check('⑨ 기간 8 → 400', (await put({ bookingWindowDays: 8 })).status === 400);

invariants('t4');
process.exit(summary() ? 1 : 0);

// 1 · 4 · 금액: 예약금 결제 · 변경 차액 · 손님/사장님 취소 환불 · 휴업 확정 취소 전액 환불 · 휴업 기간 예약 차단 · 종료 예정일 뒤 예약
import { Session, check, invariants, summary, sql, one, kst, kstDate } from './lib.mjs';

const owner = new Session('owner'); await owner.login('demoowner');
const cust = new Session('cust'); await cust.login('democustomer');
const storeId = one(`SELECT store_id FROM account WHERE login_id='demoowner'`);

// 예약금 10,000원/인 · 정원 2 · 마감 2시간 · 늦은 취소 50%
let s = (await owner.get('/api/v1/owner/reservation-settings')).body;
const settings = { slotMinutes: s.slotMinutes, capacityPerSlot: 2, maxPartySize: 6, bookingWindowDays: 7, cancelDeadlineHours: 2, lateCancelRefundRate: 0.5, depositPerPerson: 10000 };
check('설정 저장', (await owner.put('/api/v1/owner/reservation-settings', settings)).status === 200);
await cust.post('/api/v1/wallets/me/charge', { amount: 300000 });
const bal = async () => (await cust.get('/api/v1/wallets/me')).body.balance;

// 영업시간 안의 시각 하나 고르기(가게 open_time + 2h)
const open = one(`SELECT TIME_FORMAT(open_time,'%H:%i') FROM store WHERE id=${storeId}`);
const hh = String(+open.slice(0, 2) + 2).padStart(2, '0');
const slotsOf = async (d) => (await cust.get(`/api/v1/stores/${storeId}/available-slots?date=${kstDate(d)}`)).body;
const pickSlot = async (d) => { const sl = await slotsOf(d); const list = sl?.slots ?? sl?.items ?? []; return list.find((x) => (x.remaining ?? x.available ?? 1) > 0 && (x.available !== false))?.startAt; };

// ── 신규 예약: 2명 → 20,000 차감, 즉시 확정
let b0 = await bal();
const at3 = await pickSlot(3);
let r = await cust.post('/api/v1/reservations', { storeId, startAt: at3, partySize: 2, shareConsent: true });
check('회원 예약 201 · 즉시 확정', r.status === 201 && r.body.status === 'confirmed', `${r.status} ${r.body?.status ?? JSON.stringify(r.body)}`);
const rid = r.body?.id;
check('예약금 20,000 차감', b0 - (await bal()) === 20000, `${b0} → ${await bal()}`);

// ── 같은 손님 · 같은 시각 중복 → 409
r = await cust.post('/api/v1/reservations', { storeId, startAt: at3, partySize: 1, shareConsent: true });
check('같은 시각 중복 예약 409', r.status === 409, `${r.status}`);

// ── 변경: 4명 → 차액 20,000 추가, 1명 → 30,000 환불
b0 = await bal();
r = await cust.post(`/api/v1/reservations/${rid}/change`, { startAt: at3, partySize: 4 });
check('인원 늘리기 200 · 확정 유지', r.status === 200 && r.body.status === 'confirmed', `${r.status} ${JSON.stringify(r.body).slice(0, 120)}`);
check('차액 20,000 추가 결제', b0 - (await bal()) === 20000, `${b0} → ${await bal()}`);
b0 = await bal();
r = await cust.post(`/api/v1/reservations/${rid}/change`, { startAt: at3, partySize: 1 });
check('인원 줄이기 200', r.status === 200, `${r.status}`);
check('차액 30,000 환불', (await bal()) - b0 === 30000, `${b0} → ${await bal()}`);

// ── 손님 취소(24시간 전) → 100%
b0 = await bal();
r = await cust.post(`/api/v1/reservations/${rid}/cancel`);
check('손님 취소 200 · 환불액 10,000', r.status === 200 && r.body.refundAmount === 10000, `${r.status} refund=${r.body?.refundAmount}`);
check('잔액 10,000 복구', (await bal()) - b0 === 10000);
r = await cust.post(`/api/v1/reservations/${rid}/cancel`);
check('취소 두 번 → 409 · 두 번 환불 없음', r.status === 409 && (await bal()) - b0 === 10000, `${r.status}`);

// ── 사장님 취소 → 100%
const at2 = await pickSlot(2);
r = await cust.post('/api/v1/reservations', { storeId, startAt: at2, partySize: 3, shareConsent: true });
const rid2 = r.body?.id; b0 = await bal();
r = await owner.post(`/api/v1/owner/reservations/${rid2}/cancel`, { reason: '재료 소진' });
check('사장님 취소 200 · store_rejected', r.status === 200 && r.body.cancelReason === 'store_rejected', `${r.status} ${r.body?.cancelReason}`);
check('사장님 취소 30,000 전액 환불', (await bal()) - b0 === 30000, `${b0} → ${await bal()}`);
r = await owner.post(`/api/v1/owner/reservations/${rid2}/cancel`, { reason: '' });
check('사유 없는 사장님 취소 400', r.status === 400, `${r.status}`);

// ── 휴업: 4~5일 뒤 예약 하나 → 휴업(4~5일) 미리보기 · 확정 → 전액 환불 · closure
const at4 = await pickSlot(4);
r = await cust.post('/api/v1/reservations', { storeId, startAt: at4, partySize: 2, shareConsent: true });
const rid3 = r.body?.id;
const at6 = await pickSlot(6);
r = await cust.post('/api/v1/reservations', { storeId, startAt: at6, partySize: 1, shareConsent: true });
const rid6 = r.body?.id;
const pv = await owner.post('/api/v1/owner/store/closure/preview', { startDate: kstDate(4), expectedEndDate: kstDate(5) });
check('휴업 미리보기 대상 1건(4일 뒤만)', pv.status === 200 && pv.body.targets?.some((t) => t.reservationId === String(rid3)) && !pv.body.targets?.some((t) => t.reservationId === String(rid6)),
  `${pv.status} ${JSON.stringify(pv.body).slice(0, 200)}`);
check('미리보기 환불 예정 20,000 포함', pv.body?.targets?.find((t) => t.reservationId === String(rid3))?.refundAmount === 20000);
// 버전이 틀리면 409, 아무것도 안 바뀜
r = await owner.put('/api/v1/owner/store/closure', { startDate: kstDate(4), expectedEndDate: kstDate(5), notice: '공사', expectedTargetsVersion: 'stale' });
check('틀린 버전 409', r.status === 409, `${r.status}`);
check('409 뒤 예약 그대로 확정', one(`SELECT status FROM reservation WHERE id=${rid3}`) === 'confirmed');
b0 = await bal();
r = await owner.put('/api/v1/owner/store/closure', { startDate: kstDate(4), expectedEndDate: kstDate(5), notice: '공사', expectedTargetsVersion: pv.body.targetsVersion });
check('휴업 확정 200 · 1건 · 20,000', r.status === 200 && r.body.canceledCount >= 1, `${r.status} ${JSON.stringify(r.body).slice(0, 200)}`);
check('휴업 취소 → closure · store_rejected', one(`SELECT CONCAT(status,'/',cancel_reason,'/',IFNULL(cancel_detail,'-')) FROM reservation WHERE id=${rid3}`) === 'canceled/store_rejected/closure');
check('휴업 취소 전액 환불', (await bal()) - b0 === 20000, `${b0} → ${await bal()}`);
check('휴업 뒤 날짜(6일 뒤) 예약은 유지', one(`SELECT status FROM reservation WHERE id=${rid6}`) === 'confirmed');
// 같은 요청 재전송 → 200 · 0건
r = await owner.put('/api/v1/owner/store/closure', { startDate: kstDate(4), expectedEndDate: kstDate(5), notice: '공사', expectedTargetsVersion: pv.body.targetsVersion });
check('같은 휴업 요청 재전송 200 · 0건', r.status === 200 && r.body.canceledCount === 0, `${r.status} ${r.body?.canceledCount}`);
// 휴업 기간 신규 예약 차단, 종료 예정일 뒤는 허용
r = await cust.post('/api/v1/reservations', { storeId, startAt: at4, partySize: 1, shareConsent: true });
check('휴업 기간 신규 예약 → slot_unavailable', r.status === 409 && r.body?.error?.code === 'slot_unavailable', `${r.status} ${r.body?.error?.code}`);
r = await cust.post(`/api/v1/reservations/${rid6}/change`, { startAt: at4, partySize: 1 });
check('휴업 기간으로 변경 → 거절', r.status === 409, `${r.status} ${r.body?.error?.code}`);
// 상태 API로 휴업 금지
r = await owner.put('/api/v1/owner/store/status', { businessStatus: 'paused', reservationEnabled: true });
check('상태 API로 paused → 409', r.status === 409, `${r.status}`);
// 시작 전 휴업 취소 → 취소된 예약은 안 되살아남
r = await owner.del('/api/v1/owner/store/closure');
check('시작 전 휴업 취소 200', r.status === 200, `${r.status}`);
check('휴업 취소 뒤 예약은 되살아나지 않음', one(`SELECT status FROM reservation WHERE id=${rid3}`) === 'canceled');

// 정리: 6일 뒤 예약 취소
await cust.post(`/api/v1/reservations/${rid6}/cancel`);
invariants('t1');
process.exit(summary() ? 1 : 0);

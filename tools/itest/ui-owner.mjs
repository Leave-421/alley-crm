// 화면 흐름 · 사장님: 방문 처리 + 금액 입력(→ DB · 손님 화면) / 휴업 일정(미리보기 → 확정 → 전액 환불 · 손님 화면 사유)
import { open, uiLogin, step, dump, shot } from './ui-lib.mjs';
import { Session, check, summary, one, sql, kstDate, invariants } from './lib.mjs';
const storeId = one(`SELECT store_id FROM account WHERE login_id='demoowner'`);
const c = new Session('c'); await c.login('democustomer');
const assoc = new Session('a'); await assoc.login('demoassoc');
const owner = new Session('o'); await owner.login('demoowner');
await assoc.del('/api/v1/demo/clock');
await owner.del('/api/v1/owner/store/closure');
const custId = one(`SELECT c.id FROM customer c JOIN account a ON a.id=c.account_id WHERE a.login_id='democustomer'`);
for (const [id] of sql(`SELECT id FROM reservation WHERE customer_id=${custId} AND status='confirmed' AND start_at > UTC_TIMESTAMP()`)) await c.post(`/api/v1/reservations/${id}/cancel`);
const max0 = +one(`SELECT COALESCE(MAX(id),0) FROM reservation`);
const kstHm = (iso) => new Date(Date.parse(iso) + 9 * 3600e3).toISOString().slice(11, 16);
const bal = async () => (await c.get('/api/v1/wallets/me')).body.balance;

// ── A. 방문 처리 + 금액
const mine = new Set(sql(`SELECT DATE_FORMAT(start_at,'%Y-%m-%dT%H:%i:00Z') FROM reservation WHERE customer_id=${custId} AND status IN ('confirmed','visited')`).map((x) => x[0]));
const slotsToday = (await c.get(`/api/v1/stores/${storeId}/available-slots?date=${kstDate(0)}`)).body.slots.filter((x) => x.available && !mine.has(x.startAt));
const at = slotsToday[slotsToday.length > 1 ? 1 : 0].startAt;
const rr = await c.post('/api/v1/reservations', { storeId, startAt: at, partySize: 2, shareConsent: true });
if (rr.status !== 201) { console.log('예약 준비 실패', rr.status, JSON.stringify(rr.body)); process.exit(1); }
const r = rr.body;
await assoc.post('/api/v1/demo/clock', { at: new Date(Date.parse(at) + 10 * 60e3).toISOString() });
const { browser, page, errs } = await open(1280);
page.setDefaultTimeout(8000);
await uiLogin(page, 'demoowner');
await page.goto('/owner', { waitUntil: 'networkidle' });
const hm = kstHm(at);
const rowX = page.locator(`xpath=//main//a[contains(@href,'/reservations/${r.id}')]/ancestor::*[.//button[normalize-space()='방문 처리']][1]`).first();
await step(page, 'o1-visit', async () => {
  await rowX.getByRole('button', { name: '방문 처리' }).click();
  await page.getByLabel(/방문 금액/).fill('45000');
  await shot(page, 'o1-visit-form');
  await page.getByRole('button', { name: '방문 처리하기' }).click();
  await page.waitForLoadState('networkidle'); await page.waitForTimeout(600);
});
const v = sql(`SELECT status, IFNULL(visit_amount,'-') FROM reservation WHERE id=${r.id}`)[0];
check('화면 방문 처리 → DB visited · 금액 45,000', v[0] === 'visited' && v[1] === '45000', v.join('/'));
const ot = (await page.locator('main').innerText()).replace(/\s+/g, ' ');
check('사장님 화면: "방문을 처리했어요 · 방문 금액 45,000원" 안내', ot.includes('방문을 처리했어요 · 방문 금액 45,000원'), ot.slice(0, 260));
await shot(page, 'o1-after');
// 손님 화면: 지난 예약에 방문 금액
const cp = await open(390); cp.page.setDefaultTimeout(8000);
await uiLogin(cp.page, 'democustomer');
await cp.page.goto('/reservations', { waitUntil: 'networkidle' });
await cp.page.locator('main button').filter({ hasText: /^지난/ }).click().catch(() => {});
await cp.page.waitForTimeout(400);
const ct = (await cp.page.locator('main').innerText()).replace(/\s+/g, ' ');
check('손님 지난 예약: 방문 · 45,000원 보임', ct.includes('45,000원') && /방문/.test(ct), ct.slice(0, 200));
await cp.page.goto('/notifications', { waitUntil: 'networkidle' });
const nt = (await cp.page.locator('main').innerText()).replace(/\s+/g, ' ');
check('손님 알림함: 방문 금액 알림', /45,000원|방문 금액|결제 금액/.test(nt), nt.slice(0, 160));
await assoc.del('/api/v1/demo/clock');

// ── B. 휴업 일정(화면) → 미리보기 → 확정
const d3 = kstDate(3);
const at3 = (await c.get(`/api/v1/stores/${storeId}/available-slots?date=${d3}`)).body.slots.find((x) => x.available).startAt;
const r3 = (await c.post('/api/v1/reservations', { storeId, startAt: at3, partySize: 2, shareConsent: true })).body;
const bB = await bal();
await page.goto('/owner/settings', { waitUntil: 'networkidle' });
let preview = '';
await step(page, 'o2-closure', async () => {
  await page.getByRole('button', { name: '휴업 일정 정하기' }).click();
  await page.getByLabel('휴업 시작일').fill(d3);
  await page.getByLabel('종료 예정일(선택)').fill(d3);
  await page.getByLabel('공지(선택)').fill('화면 흐름 테스트 휴업');
  await page.getByRole('button', { name: '다음' }).click();
  await page.waitForLoadState('networkidle'); await page.waitForTimeout(500);
  preview = (await page.locator('main').innerText()).replace(/\s+/g, ' ');
  await shot(page, 'o2-preview');
});
check('휴업 미리보기: 취소 대상 1건 · 환불 20,000원', /1건/.test(preview) && preview.includes('20,000원'), preview.match(/.{0,80}(취소 대상|환불).{0,120}/)?.[0] ?? preview.slice(0, 200));
await step(page, 'o2-confirm', async () => {
  const btn = page.locator('main button').filter({ hasText: /건 취소하고 저장$|휴업 저장/ }).first();
  await btn.click();
  await page.waitForLoadState('networkidle'); await page.waitForTimeout(800);
});
const c3 = sql(`SELECT status, cancel_reason, IFNULL(cancel_detail,'-'), IFNULL(refund_amount,'-') FROM reservation WHERE id=${r3.id}`)[0];
check('화면 휴업 확정 → 예약 store_rejected/closure · 환불 20,000', c3.join('/') === 'canceled/store_rejected/closure/20000', c3.join('/'));
check('손님 잔액 20,000 복구', (await bal()) - bB === 20000);
const st = (await page.locator('main').innerText()).replace(/\s+/g, ' ');
check('설정 화면에 휴업 일정 · 공지 표시', st.includes('화면 흐름 테스트 휴업') && !st.includes('휴업 일정 없음'), st.match(/휴업 기간 · 공지.{0,120}/)?.[0]);
await shot(page, 'o2-after');
await cp.page.goto('/reservations', { waitUntil: 'networkidle' });
await cp.page.locator('main button').filter({ hasText: /^지난/ }).click().catch(() => {});
await cp.page.waitForTimeout(400);
const ct2 = (await cp.page.locator('main').innerText()).replace(/\s+/g, ' ');
check('손님 화면: 휴업으로 취소 사유 표시', /휴업/.test(ct2), ct2.match(/.{0,60}휴업.{0,60}/)?.[0] ?? ct2.slice(0, 160));
await cp.page.goto(`/alleys/${one(`SELECT alley FROM store WHERE id=${storeId}`)}/reserve?store=${storeId}`, { waitUntil: 'networkidle' });
await cp.page.locator('main button').filter({ hasText: new RegExp(`^\\S+\\s*${+d3.slice(8)}$`) }).first().click().catch(() => {});
await cp.page.waitForTimeout(500);
const rv = (await cp.page.locator('main').innerText()).replace(/\s+/g, ' ');
check('손님 예약 화면: 휴업일 고르면 이유 안내', /휴업/.test(rv), rv.match(/.{0,60}휴업.{0,60}/)?.[0] ?? '안내 없음');
await shot(cp.page, 'o2-customer-reserve');

check('페이지 오류 · 5xx 없음(사장님 · 손님)', errs.length === 0 && cp.errs.length === 0, [...errs, ...cp.errs].join(' | '));
await owner.del('/api/v1/owner/store/closure');
await cp.browser.close(); await browser.close();
invariants('ui-o', max0);
process.exit(summary() ? 1 : 0);

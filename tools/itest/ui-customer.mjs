// 화면 흐름 · 손님: 예약(화면 금액 = 실제 차감) → 내 예약 표시 → 변경(인원 +1, 차액) → 취소(안내 환불 = 실제 환불)
import { open, uiLogin, step, shot, won } from './ui-lib.mjs';
import { Session, check, summary, one, sql, invariants } from './lib.mjs';
const api = new Session('c'); await api.login('democustomer');
const bal = async () => (await api.get('/api/v1/wallets/me')).body.balance;
if ((await bal()) < 100000) await api.post('/api/v1/wallets/me/charge', { amount: 100000 }); // 혼자 돌아도 예약 · 변경 차액을 낼 수 있게
const storeId = one(`SELECT store_id FROM account WHERE login_id='demoowner'`);
const alley = one(`SELECT alley FROM store WHERE id=${storeId}`);
// 아래 금액 검사는 1인 10,000원 기준이다. 시드 값(0원일 수 있음)이나 앞 스크립트에 기대지 않고 혼자 돌아도 되게 맞춘다
sql(`UPDATE store SET deposit_per_person=10000 WHERE id=${storeId}`);
const custId = one(`SELECT c.id FROM customer c JOIN account a ON a.id=c.account_id WHERE a.login_id='democustomer'`);
const row = (id) => { const [st, party, dep, refund, start] = sql(`SELECT status, party_size, deposit_amount, IFNULL(refund_amount,'-'), DATE_FORMAT(CONVERT_TZ(start_at,'+00:00','+09:00'),'%c월 %e일|%H:%i') FROM reservation WHERE id=${id}`)[0]; return { st, party: +party, dep: +dep, refund, start }; };
for (const [id] of sql(`SELECT id FROM reservation WHERE customer_id=${custId} AND status='confirmed' AND start_at > UTC_TIMESTAMP()`)) await api.post(`/api/v1/reservations/${id}/cancel`); // 앞 테스트가 남긴 예정 예약 정리
const { browser, page, errs } = await open();
page.setDefaultTimeout(8000);
await uiLogin(page, 'democustomer');

// ── 1. 예약
const b0 = await bal();
const max0 = +one(`SELECT COALESCE(MAX(id),0) FROM reservation`);
await page.goto(`/alleys/${alley}/reserve?store=${storeId}`, { waitUntil: 'networkidle' });
let shown = {};
await step(page, 'c1-reserve', async () => {
  await page.locator('main button').filter({ hasText: /^(월|화|수|목|금|토|일)\s*\d+$/ }).nth(2).click();
  await page.waitForLoadState('networkidle');
  await page.locator('main button').filter({ hasText: '예약 가능' }).nth(1).click();
  await page.getByRole('button', { name: '인원 늘리기' }).click();
  await page.getByText('[필수] 가게 간 정보 공유에 동의해요').click();
  const dep = (await page.getByRole('region', { name: '예약금' }).innerText()).replace(/\s+/g, ' ');
  shown = { total: won(dep.match(/합계 ([\d,]+)원/)?.[1]), before: won(dep.match(/내 가상 잔액 ([\d,]+)원/)?.[1]), after: won(dep.match(/예약 뒤 잔액 ([\d,]+)원/)?.[1]) };
  await page.getByRole('button', { name: '이대로 예약하기' }).click();
  await page.waitForLoadState('networkidle'); await page.waitForTimeout(600);
});
await shot(page, 'c1-done');
const rid = one(`SELECT MAX(id) FROM reservation WHERE customer_id=${custId} AND id>${max0}`);
if (!rid || rid === 'NULL') { console.log('예약이 만들어지지 않아 중단'); await browser.close(); process.exit(1); }
check('화면 예약 → DB 확정 1건(3명)', row(rid).st === 'confirmed' && row(rid).party === 3, JSON.stringify(row(rid)));
const b1 = await bal();
check('화면 예약금 합계 = 실제 차감', shown.total === 30000 && b0 - b1 === shown.total, `화면 ${shown.total} · 차감 ${b0 - b1}`);
check('화면 "예약 뒤 잔액" = 실제 잔액', shown.after === b1 && shown.before === b0, `화면 ${shown.before}→${shown.after} · 실제 ${b0}→${b1}`);
const doneText = (await page.locator('main').innerText()).replace(/\s+/g, ' ');
check('완료 화면: 가게 · 날짜 · 시각 · 3명 · 30,000원 · 확정(회원은 예약번호 없음, 07-screens G-02)', ['예약이 완료됐어요', one(`SELECT name FROM store WHERE id=${storeId}`), row(rid).start.split('|')[0], row(rid).start.split('|')[1], '3명', '30,000원', '확정'].every((t) => doneText.includes(t)), doneText.slice(0, 200));

// ── 2. 내 예약 카드
const [day, hm] = row(rid).start.split('|');
const cardOf = (party) => page.locator(`main section[aria-label^="${day} "] article`).filter({ hasText: hm }).filter({ hasText: `${party}명` }).first();
await page.goto('/reservations', { waitUntil: 'networkidle' });
const cText = await cardOf(3).innerText().catch(() => '');
check('내 예약에 카드 보임(날짜 · 시각 · 3명 · 확정)', cText.includes('확정'), `${day} ${hm} · ${cText.replace(/\s+/g, ' ').slice(0, 80)}`);
check('카드 환불 안내 30,000원', cText.includes('30,000원'));

// ── 3. 변경: 인원 3 → 4
await step(page, 'c3-change', async () => {
  await cardOf(3).getByRole('link', { name: '변경' }).click();
  await page.waitForLoadState('networkidle');
  await page.getByRole('button', { name: '인원 늘리기' }).click();
  await shot(page, 'c3-change-form');
  await page.getByRole('button', { name: '이대로 바꾸기' }).click();
  await page.getByRole('heading', { name: '예약을 바꿨어요' }).waitFor();
});
const b2 = await bal();
check('변경 → 4명 · 예약금 40,000', row(rid).party === 4 && row(rid).dep === 40000, JSON.stringify(row(rid)));
check('변경 차액 10,000 추가 결제', b1 - b2 === 10000, `${b1}→${b2}`);
const chText = (await page.locator('main').innerText()).replace(/\s+/g, ' ');
check('변경 완료 화면: 4명 · 예약금 40,000원 · 바꾸기 전 3명', ['예약을 바꿨어요', '4명', '40,000원', '3명이었어요'].every((t) => chText.includes(t)), chText.slice(0, 220));

// ── 4. 취소
await page.goto('/reservations', { waitUntil: 'networkidle' });
let dlgText = '';
const c4 = (await cardOf(4).innerText().catch(() => '')).replace(/\s+/g, ' ');
check('변경 뒤 카드: 4명 · 환불 안내 40,000원', c4.includes('40,000원'), c4.slice(0, 120));
await step(page, 'c4-cancel', async () => {
  await cardOf(4).getByRole('button', { name: '취소' }).click();
  const dlg = page.getByLabel('예약 취소 확인');
  await dlg.waitFor();
  dlgText = (await dlg.innerText()).replace(/\s+/g, ' ');
  await shot(page, 'c4-dialog');
  await dlg.getByRole('button', { name: '예약 취소하기' }).click();
  await page.waitForLoadState('networkidle'); await page.waitForTimeout(600);
});
const b3 = await bal();
check('취소 확인 창: 가게 이름 · 취소/유지 버튼', dlgText.includes('예약을 취소할까요') && dlgText.includes('그대로 두기'), dlgText.slice(0, 160));
check('취소 → DB 취소 · 환불 40,000', row(rid).st === 'canceled' && row(rid).refund === '40000', JSON.stringify(row(rid)));
check('잔액 40,000 복구', b3 - b2 === 40000, `${b2}→${b3}`);
await page.goto('/reservations', { waitUntil: 'networkidle' });
await page.locator('main button').filter({ hasText: /^지난/ }).click().catch(() => {});
const pText = await cardOf(4).innerText().catch(() => '없음');
check('취소된 예약은 "지난"에 취소로 보임', /취소/.test(pText), pText.replace(/\s+/g, ' ').slice(0, 100));

// ── 5. 마이 잔액 표시 = API
await page.goto('/my', { waitUntil: 'networkidle' });
const myText = (await page.locator('main').innerText()).replace(/\s+/g, ' ');
check('마이 잔액 표시 = API 잔액', myText.includes(b3.toLocaleString('ko-KR')), `API ${b3} · 화면 ${myText.slice(0, 120)}`);

check('페이지 오류 · 5xx 없음', errs.length === 0, errs.join(' | '));
await browser.close();
invariants('ui-c', max0);
process.exit(summary() ? 1 : 0);

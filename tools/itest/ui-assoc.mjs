// 화면 흐름 · 상인회: 신고 확인 요청 → 사장님 답변(사장님 화면) → 인정 · 금액 → 처리 → 월 정산 확정(차단 → 확정)
// 준비: ui-assoc-setup.mjs가 2027-01 방문 + 금액 신고(접수)를 만든다
import { execFileSync } from 'node:child_process';
import { open, uiLogin, step, dump, shot } from './ui-lib.mjs';
import { Session, check, summary, one, sql, invariants } from './lib.mjs';
const max0 = +one(`SELECT COALESCE(MAX(id),0) FROM reservation`);
const setup = JSON.parse(execFileSync('node', ['ui-assoc-setup.mjs'], { encoding: 'utf8' }).trim().split('\n').pop());
const { rid, rep, no } = setup;
const assoc = new Session('a'); await assoc.login('demoassoc');
const owner = new Session('o'); await owner.login('demoowner');
for (const [id, st] of sql(`SELECT id, status FROM visit_report WHERE status <> 'done' AND id <> ${rep}`)) { // 앞 실행이 남긴 신고 정리
  if (st === 'received') await assoc.post(`/api/v1/association/visit-reports/${id}/owner-check`);
  if (st !== 'action_pending') await assoc.post(`/api/v1/association/visit-reports/${id}/result`, { result: 'invalid', reason: '테스트 정리' });
}
for (const [id] of sql(`SELECT id FROM visit_report WHERE status='action_pending' AND id <> ${rep}`)) await assoc.post(`/api/v1/association/visit-reports/${id}/action`);
const repRow = () => sql(`SELECT status, IFNULL(result,'-'), IFNULL(accepted_amount,'-') FROM visit_report WHERE id=${rep}`)[0].join('/');
const a = await open(1280); a.page.setDefaultTimeout(8000);
const o = await open(1280); o.page.setDefaultTimeout(8000);
await uiLogin(a.page, 'demoassoc'); await uiLogin(o.page, 'demoowner');
const cardA = () => a.page.locator('main article, main li, main section').filter({ hasText: no }).first();

// 1. 확인 요청
await a.page.goto('/association/settlement/reports', { waitUntil: 'networkidle' });
await step(a.page, 'a1-ask', async () => {
  await cardA().getByRole('button', { name: '사장님에게 확인 요청' }).click();
  await a.page.waitForLoadState('networkidle'); await a.page.waitForTimeout(500);
});
check('확인 요청 → owner_check', repRow().startsWith('owner_check'), repRow());

// 2. 사장님 답변(사장님 화면)
await o.page.goto('/owner/reports', { waitUntil: 'networkidle' });
const cardO = () => o.page.locator('main article, main li, main section').filter({ hasText: no }).first();
await step(o.page, 'a2-reply', async () => {
  const t = cardO();
  await t.locator('input').first().fill('손님이 추가 주문해서 35,000원 결제했어요');
  await t.locator('textarea').first().fill('카드 승인 내역 1/5 11:40 35,000');
  await t.getByRole('button', { name: '답변 보내기' }).click();
  await o.page.waitForLoadState('networkidle'); await o.page.waitForTimeout(500);
});
const reply = one(`SELECT IFNULL(owner_reply,'-') FROM visit_report WHERE id=${rep}`);
check('사장님 화면 답변 → DB 저장', reply.includes('35,000원'), reply);
await shot(o.page, 'a2-owner-after');

// 3. 인정 · 금액 35,000
await a.page.goto('/association/settlement/reports', { waitUntil: 'networkidle' });
await step(a.page, 'a3-result', async () => {
  const t = cardA();
  await t.locator('input').first().fill('35000');
  await t.locator('textarea').first().fill('사장님 카드 승인 내역으로 35,000원 확인');
  await shot(a.page, 'a3-form');
  await t.getByRole('button', { name: '인정', exact: true }).click();
  await t.getByRole('button', { name: '판정하기' }).click();
  await a.page.waitForLoadState('networkidle'); await a.page.waitForTimeout(500);
});
check('인정 · 35,000 → action_pending', repRow() === 'action_pending/valid/35000', repRow());

// 4. 월 정산: 처리 대기 신고가 있으면 확정 차단
await assoc.post('/api/v1/demo/clock', { at: '2027-02-08T01:00:00Z' });
await a.page.goto('/association/settlement', { waitUntil: 'networkidle' });
const s1 = (await a.page.locator('main').innerText()).replace(/\s+/g, ' ');
check('정산 화면 2027년 1월 · 처리 안 된 신고 안내', s1.includes('2027년 1월') && /처리.{0,10}신고|신고.{0,20}(남|처리)/.test(s1), s1.slice(0, 300));
check('처리 대기 신고가 있으면 확정 버튼 대신 "신고를 먼저 처리해 주세요"', (await a.page.getByRole('button', { name: '정산 확정' }).count()) === 0 && (await a.page.getByRole('link', { name: /신고를 먼저 처리해 주세요/ }).count()) === 1);

// 5. 처리(신고 화면) → 확정
await a.page.goto('/association/settlement/reports', { waitUntil: 'networkidle' });
await step(a.page, 'a5-action', async () => {
  await cardA().getByRole('button', { name: '금액 정정 하기' }).click();
  await cardA().getByRole('button', { name: '금액 정정 하기' }).click();
  await a.page.waitForLoadState('networkidle'); await a.page.waitForTimeout(500);
});
check('처리 → done', repRow().startsWith('done'), repRow());
const corr = one(`SELECT COUNT(*) FROM visit_amount_correction WHERE reservation_id=${rid}`);
check('금액 정정 기록 생김(30,000 → 35,000)', +corr >= 1, `corrections=${corr}`);
await a.page.goto('/association/settlement', { waitUntil: 'networkidle' });
await step(a.page, 'a6-confirm', async () => {
  await a.page.getByRole('button', { name: '정산 확정' }).click();
  const warn = (await a.page.locator('main').innerText()).replace(/\s+/g, ' ');
  check('확정 확인 문구: "2027년 1월 정산을 확정할까요?"', warn.includes('2027년 1월 정산을 확정할까요'));
  await a.page.getByRole('button', { name: '확정하기' }).click();
  await a.page.waitForLoadState('networkidle'); await a.page.waitForTimeout(600);
});
const sst = one(`SELECT status FROM settlement WHERE month='2027-01'`);
check('화면 정산 확정 → 2027-01 confirmed', sst === 'confirmed', sst);
const s2 = (await a.page.locator('main').innerText()).replace(/\s+/g, ' ');
check('정산 화면: 확정됨 표시', /확정됨|확정했어요|확정 완료/.test(s2), s2.slice(0, 200));
await shot(a.page, 'a6-after');

check('페이지 오류 · 5xx 없음', a.errs.length === 0 && o.errs.length === 0, [...a.errs, ...o.errs].join(' | '));
await assoc.del('/api/v1/demo/clock');
await a.browser.close(); await o.browser.close();
invariants('ui-a', max0);
process.exit(summary() ? 1 : 0);

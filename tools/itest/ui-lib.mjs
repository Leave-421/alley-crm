// 화면 흐름 테스트 공용: 브라우저 · 로그인 · 단계 실패 시 화면 덤프(버튼 · 문구 · 스크린샷)
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
const require = createRequire(import.meta.url);
export const { chromium } = require('playwright');
export const UI = process.env.UI ?? 'http://localhost:5180';
export const OUT_DIR = fileURLToPath(new URL('./out/', import.meta.url));
const SHOTS = OUT_DIR + 'uiflow';
mkdirSync(SHOTS, { recursive: true });

export async function open(width = 390) {
  const browser = await chromium.launch();
  const ctx = await browser.newContext({ baseURL: UI, viewport: { width, height: 900 }, locale: 'ko-KR' });
  const page = await ctx.newPage();
  const errs = [];
  page.on('pageerror', (e) => errs.push('PAGEERROR ' + String(e).slice(0, 200)));
  page.on('response', async (r) => { if (r.status() >= 400 && r.url().includes('/api/') && r.request().method() !== 'GET') console.log('  API', r.status(), r.request().method(), r.url().replace(UI, ''), (await r.text().catch(() => '')).slice(0, 160)); if (r.status() >= 500) errs.push(`HTTP ${r.status()} ${r.request().method()} ${r.url().replace(UI, '')}`); });
  page.on('dialog', (d) => d.accept());
  return { browser, page, errs };
}

export async function uiLogin(page, id, pw = 'localpw') {
  await page.goto('/login');
  await page.getByRole('textbox', { name: '아이디' }).fill(id);
  await page.getByLabel('비밀번호', { exact: true }).fill(pw);
  await page.locator('form button[type="submit"]').click();
  await page.waitForURL((u) => !u.pathname.startsWith('/login'));
}

/** 화면 덤프: 실패한 단계에서 무엇이 보였는지 */
export async function dump(page, tag) {
  await page.screenshot({ path: `${SHOTS}/${tag}.png`, fullPage: true }).catch(() => {});
  const btns = await page.$$eval('main button, main a, [role=dialog] button', (bs) => bs.filter((b) => b.offsetParent).map((b) => `${b.tagName === 'A' ? 'a' : 'b'}:${(b.innerText || b.getAttribute('aria-label') || '').trim().replace(/\s+/g, ' ').slice(0, 40)}`).filter((s) => s.length > 2));
  const text = (await page.evaluate(() => document.querySelector('main')?.innerText ?? document.body.innerText)).replace(/\s+/g, ' ').slice(0, 600);
  console.log(`  ── 덤프 ${tag} ${new URL(page.url()).pathname}${new URL(page.url()).search}\n  버튼: ${[...new Set(btns)].join(' | ')}\n  문구: ${text}`);
}

/** 단계 실행: 실패하면 덤프하고 false */
export async function step(page, tag, fn) {
  try { const v = await fn(); return v ?? true; } catch (e) { console.log(`STEPFAIL ${tag}: ${String(e).split('\n')[0].slice(0, 200)}`); await dump(page, tag); return false; }
}
export const shot = (page, tag) => page.screenshot({ path: `${SHOTS}/${tag}.png`, fullPage: true });
export const won = (s) => +String(s).replace(/[^0-9-]/g, '');

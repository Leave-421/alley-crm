// 데스크톱 폭 점검: 1280 · 1024에서 화면마다 가로 넘침 · 화면 밖으로 나간 요소 · 잘린 글자 · 오류 문구 · 페이지 오류를 모으고 스크린샷을 남긴다
import { mkdirSync } from 'node:fs';
import { chromium, UI, OUT_DIR } from './ui-lib.mjs';
const OUT = OUT_DIR + 'desktop';
mkdirSync(OUT, { recursive: true });
const ids = { customer: 'democustomer', owner: 'demoowner', association: 'demoassoc' };
const pages = {
  owner: ['/owner', '/owner/customers', '/owner/customers/segments', '/owner/customers/reservation-stats', '/owner/store', '/owner/settings', '/owner/coupons', '/owner/settlement', '/owner/reports', '/owner/notifications'],
  association: ['/association', '/association/stores', '/association/stores/manage', '/association/stores/manage/share', '/association/stores/manage/withdrawals', '/association/coupons', '/association/settlement', '/association/settlement/fund', '/association/settlement/fees', '/association/settlement/reports', '/association/settlement/coupons', '/association/policy', '/association/flow'],
  customer: ['/', '/alleys', '/reservations', '/my', '/my/coupons', '/my/activity', '/notifications'],
};
const browser = await chromium.launch();
let issues = 0;
for (const width of [1280, 1024]) {
  for (const [role, paths] of Object.entries(pages)) {
    const ctx = await browser.newContext({ baseURL: UI, viewport: { width, height: 900 }, locale: 'ko-KR' });
    const p = await ctx.newPage();
    const errs = [];
    p.on('pageerror', (e) => errs.push('PAGEERROR ' + String(e).slice(0, 150)));
    p.on('response', (r) => { if (r.status() >= 500) errs.push(`HTTP ${r.status()} ${r.url().replace(UI, '')}`); });
    await p.goto('/login');
    await p.getByRole('textbox', { name: '아이디' }).fill(ids[role]);
    await p.getByLabel('비밀번호', { exact: true }).fill('localpw');
    await p.locator('form button[type="submit"]').click();
    await p.waitForURL((u) => !u.pathname.startsWith('/login'));
    for (const path of paths) {
      errs.length = 0;
      await p.goto(path, { waitUntil: 'networkidle' }); await p.waitForTimeout(300);
      const r = await p.evaluate(() => {
        const vw = document.documentElement.clientWidth;
        const out = [];
        const hscroll = document.documentElement.scrollWidth > vw + 1;
        for (const el of document.querySelectorAll('main *')) {
          const cs = getComputedStyle(el);
          if (cs.visibility === 'hidden' || cs.display === 'none' || !el.offsetParent) continue;
          const b = el.getBoundingClientRect();
          if (b.width === 0) continue;
          // 화면 밖으로 나간 요소(가로 스크롤 컨테이너 안은 제외)
          let sc = el.parentElement, inScroller = false;
          while (sc && sc !== document.body) { const o = getComputedStyle(sc).overflowX; if (o === 'auto' || o === 'scroll' || o === 'hidden') { inScroller = true; break; } sc = sc.parentElement; }
          if (!inScroller && (b.right > vw + 1 || b.left < -1)) out.push(`OUT ${el.tagName.toLowerCase()}.${String(el.className).split(' ')[0].slice(0, 30)} [${Math.round(b.left)}~${Math.round(b.right)}] "${(el.innerText || '').trim().slice(0, 20)}"`);
          // 잘린 글자: 말줄임/숨김 없이 내용이 넘침
          if (el.children.length === 0 && el.innerText?.trim() && el.scrollWidth > el.clientWidth + 2 && cs.overflowX === 'visible' && cs.whiteSpace === 'nowrap') out.push(`CLIP ${el.tagName.toLowerCase()} "${el.innerText.trim().slice(0, 25)}" ${el.scrollWidth}>${el.clientWidth}`);
          // 한 글자씩 세로로 쪼개진 글자(좁은 칸에 긴 글)
          if (el.children.length === 0 && (el.innerText || '').trim().length >= 4 && b.width < 22 && b.height > 60) out.push(`NARROW ${el.tagName.toLowerCase()} "${el.innerText.trim().slice(0, 15)}" w=${Math.round(b.width)} h=${Math.round(b.height)}`);
        }
        const text = document.body.innerText;
        const bad = /undefined|NaN|\[object Object\]|Invalid Date/.test(text) ? 'BADTEXT' : '';
        const err = text.match(/.{0,30}(오류가 났|불러오지 못했|문제가 생).{0,30}/)?.[0];
        return { hscroll, out: [...new Set(out)].slice(0, 8), bad, err };
      });
      const tag = `${width}-${role}${path.replace(/\//g, '_')}`;
      await p.screenshot({ path: `${OUT}/${tag}.png`, fullPage: true });
      const probs = [r.hscroll && 'HSCROLL', ...r.out, r.bad, r.err && `ERRTEXT ${r.err}`, ...errs].filter(Boolean);
      if (probs.length) { issues++; console.log(`${width} ${role} ${path}\n   ${probs.join('\n   ')}`); }
    }
    await ctx.close();
  }
}
await browser.close();
console.log(`\n== 문제 있는 화면 ${issues}개`);

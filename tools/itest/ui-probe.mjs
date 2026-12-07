// 안전 확인용(run-all.sh가 부른다): 화면(UI) 브라우저 안에서 보낸 API 요청이 테스트 DB 백엔드로 가는지 본다.
// run-all.sh가 테스트 DB에만 넣은 임시 계정으로, 화면 주소의 /api(개발 서버 프록시 · 목 모드 포함)를 거쳐 로그인한다.
// 사용: node ui-probe.mjs <임시 아이디> <임시 비밀번호>  → 로그인 200이면 종료 코드 0
import { chromium, UI } from './ui-lib.mjs';
const [id, pw] = process.argv.slice(2);
const browser = await chromium.launch();
try {
  const page = await browser.newPage({ baseURL: UI });
  await page.goto('/login', { waitUntil: 'load' });
  await page.waitForTimeout(1500); // 목 모드면 이 사이 MSW 워커가 요청을 가로채기 시작한다
  const status = await page.evaluate(async ([loginId, password]) => {
    await fetch('/api/v1/csrf', { credentials: 'include' });
    const xsrf = decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');
    const r = await fetch('/api/v1/auth/login', {
      method: 'POST', credentials: 'include',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf },
      body: JSON.stringify({ loginId, password }),
    });
    return r.status;
  }, [id, pw]);
  console.log(`UI ${UI} 로그인 ${status}`);
  process.exitCode = status === 200 ? 0 : 1;
} catch (e) {
  console.log(`UI ${UI} 확인 실패: ${String(e).slice(0, 200)}`);
  process.exitCode = 1;
} finally {
  await browser.close();
}

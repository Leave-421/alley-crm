// 연동 테스트 공용: 계정별 세션(쿠키 · CSRF), DB 조회, 불변식 검사, 결과 기록.
import { execFileSync } from 'node:child_process';

export const BASE = process.env.BASE ?? 'http://localhost:8080';
const results = [];

export class Session {
  constructor(name) { this.name = name; this.cookies = new Map(); }
  cookieHeader() { return [...this.cookies].map(([k, v]) => `${k}=${v}`).join('; '); }
  absorb(res) {
    for (const c of res.headers.getSetCookie?.() ?? []) {
      const [kv] = c.split(';'); const i = kv.indexOf('=');
      const k = kv.slice(0, i).trim(); const v = kv.slice(i + 1).trim();
      if (v === '' || /Max-Age=0/i.test(c)) this.cookies.delete(k); else this.cookies.set(k, v);
    }
  }
  async req(method, path, body) {
    if (method !== 'GET' && !this.cookies.has('XSRF-TOKEN')) {
      const r = await fetch(BASE + '/api/v1/csrf', { headers: { cookie: this.cookieHeader() } }); this.absorb(r); await r.text();
    }
    const headers = { cookie: this.cookieHeader() };
    if (body !== undefined) headers['content-type'] = 'application/json';
    if (method !== 'GET') headers['X-XSRF-TOKEN'] = this.cookies.get('XSRF-TOKEN') ?? '';
    const res = await fetch(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
    this.absorb(res);
    const text = await res.text();
    let json = null; try { json = text ? JSON.parse(text) : null; } catch { json = text; }
    return { status: res.status, body: json };
  }
  get(p) { return this.req('GET', p); }
  post(p, b) { return this.req('POST', p, b ?? {}); }
  put(p, b) { return this.req('PUT', p, b); }
  del(p) { return this.req('DELETE', p); }
  async login(id, pw = 'localpw') {
    const r = await this.post('/api/v1/auth/login', { loginId: id, password: pw });
    if (r.status !== 200) throw new Error(`login ${id} ${r.status} ${JSON.stringify(r.body)}`);
    // 로그인 뒤 CSRF 토큰이 바뀔 수 있어 다시 받는다
    this.cookies.delete('XSRF-TOKEN');
    return r.body;
  }
}

export function sql(q) {
  const out = execFileSync('docker', ['exec', 'alley-crm-mysql', 'sh', '-c',
    `mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -B --default-character-set=utf8mb4 $MYSQL_DATABASE -e "${q.replace(/"/g, '\\"')}" 2>/dev/null`], { encoding: 'utf8' });
  return out.trim() === '' ? [] : out.trim().split('\n').map((l) => l.split('\t'));
}
export const one = (q) => sql(q)[0]?.[0];

export function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? '  — ' + detail : ''}`);
}

/** 지갑 잔액 = 거래 합, 회원 예약별 예약금 순지출이 상태와 맞는지 */
export const startId = +(execFileSync('docker', ['exec', 'alley-crm-mysql', 'sh', '-c', 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -B $MYSQL_DATABASE -e "SELECT COALESCE(MAX(id),0) FROM reservation" 2>/dev/null'], { encoding: 'utf8' }).trim());
export function invariants(tag, minId = startId) {
  const bad = sql(`SELECT w.id, w.owner_type, w.owner_id, w.balance, COALESCE(SUM(t.amount),0) s FROM wallet w
    LEFT JOIN wallet_tx t ON t.wallet_id = w.id GROUP BY w.id HAVING w.balance <> s`);
  check(`[${tag}] 지갑 잔액 = 거래 합`, bad.length === 0, bad.slice(0, 3).map((r) => r.join('/')).join(', '));
  // 예약금: 확정 · 방문은 순지출 = 예약금, 취소는 순지출 = 예약금 − 환불액 (회원 + 비회원 기록 모두)
  const dep = sql(`SELECT r.id, r.status, r.deposit_amount, COALESCE(r.refund_amount, -1), CONCAT(IFNULL(r.cancel_reason,''), ':', IFNULL(r.cancel_detail,'')),
      -COALESCE(SUM(CASE WHEN t.type IN ('deposit_paid','deposit_refunded','deposit_difference_paid','deposit_difference_refunded') THEN t.amount END),0) net
    FROM reservation r LEFT JOIN wallet_tx t ON t.reservation_id = r.id
    WHERE r.id > ${minId}
    GROUP BY r.id`);
  const wrong = dep.filter(([, st, d, refund, reason, net]) => {
    d = +d; net = +net; refund = +refund;
    if (st === 'confirmed' || st === 'visited') return net !== d;
    if (st === 'canceled') {
      const [why, detail] = reason.split(':');
      if (why === 'customer_canceled') return refund >= 0 && net !== d - refund;
      if (why === 'auto_canceled' && detail !== 'closure') return net !== d; // 일반 미방문 자동 취소: 환불 없음
      return net !== 0; // 가게 측 · 휴업 취소는 전액 환불
    }
    return false;
  });
  check(`[${tag}] 예약금 순지출이 상태 · 환불액과 맞음`, wrong.length === 0, wrong.slice(0, 5).map((r) => r.join('/')).join(' | '));
}

export function summary() {
  const f = results.filter((r) => !r.ok);
  console.log(`\n== ${results.length - f.length}/${results.length} 통과`);
  for (const r of f) console.log(`  FAIL ${r.name} ${r.detail}`);
  return f.length;
}

/** KST 날짜(오늘 + d일)의 HH:MM → UTC ISO */
export function kst(d, hhmm, nowMs = Date.now()) {
  const day = new Date(nowMs + 9 * 3600e3 + d * 86400e3).toISOString().slice(0, 10);
  return new Date(`${day}T${hhmm}:00+09:00`).toISOString().replace('.000Z', 'Z');
}
export const kstDate = (d, nowMs = Date.now()) => new Date(nowMs + 9 * 3600e3 + d * 86400e3).toISOString().slice(0, 10);

// NFR-08 패턴 그래프: results/*.tsv → charts/*.svg(밝은 모드 단독 파일) + report.html(밝은 · 어두운 모드, 마우스 올리면 값, 표 보기)
// 사용: node make-charts.mjs   (run.sh 다음에)
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const tsv = (name) => {
  const [head, ...rows] = readFileSync(join(here, 'results', `${name}.tsv`), 'utf8').trim().split(/\r?\n/);
  const cols = head.split('\t');
  return rows.map((r) => Object.fromEntries(r.split('\t').map((v, i) => [cols[i], v])));
};
const esc = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const pct = (n, d) => (d === 0 ? 0 : (100 * n) / d);
const fmt = (v) => `${v.toFixed(1)}%`;
const context = readFileSync(join(here, 'results', '00-context.txt'), 'utf8');
const ctx = Object.fromEntries((() => {
  const lines = context.trim().split(/\r?\n/).filter((l) => l.startsWith('|'));
  const keys = lines[0].split('|').map((s) => s.trim()).filter(Boolean);
  const vals = lines[1].split('|').map((s) => s.trim()).filter(Boolean);
  return keys.map((k, i) => [k, vals[i]]);
})());
const PERIOD = `${ctx.period_from} ~ ${ctx.period_to}`;

// ---- 데이터 ----
const p1 = tsv('1-1').map((r) => ({
  label: r.age_band.replace(/^\d+\s*/, ''),
  num: +r.cafe_then_dessert, den: +r.cafe_visits, people: +r.customers, focus: r.age_band.startsWith('1'),
}));
const p1Agg = tsv('1-2');
const twenties = p1Agg.find((r) => r.grp === '20대 이하');
const others = p1Agg.find((r) => r.grp !== '20대 이하');

const p2 = tsv('2-1').map((r) => ({
  label: r.day_name, evening: +r.evening, late: +r.late, openDays: +r.pub_open_days, dates: +r.dates,
  value: +r.evening / +r.pub_open_days, focus: r.day_name === '금',
}));
const p2Others = p2.filter((d) => !d.focus);
const p2OthersRate = p2Others.reduce((s, d) => s + d.evening, 0) / p2Others.reduce((s, d) => s + d.openDays, 0);
const p2Fri = p2.find((d) => d.focus);
const p2Raw = tsv('2-2')[0];

const p3Region = Object.fromEntries(tsv('3-1').map((r) => [r.grp[0], r]));
const p3Store = Object.fromEntries(tsv('3-2').map((r) => [r.grp.split(' ')[0], r]));
const p3Robust = Object.fromEntries(tsv('3-3').map((r) => [r.grp[0], r]));
const p3 = [
  { metric: '권역 단위', a: { n: +p3Region.A.revisited_customers, d: +p3Region.A.customers, unit: '명' },
    b: { n: +p3Region.B.revisited_customers, d: +p3Region.B.customers, unit: '명' } },
  { metric: '가게 단위', a: { n: +p3Store.A.revisited_pairs, d: +p3Store.A.pairs, unit: '쌍' },
    b: { n: +p3Store.B.revisited_pairs, d: +p3Store.B.pairs, unit: '쌍' } },
];

// ---- 공통 그리기 ----
const FONT = "'Pretendard','Apple SD Gothic Neo','Malgun Gothic','Noto Sans KR',system-ui,sans-serif";
// 밝은 모드 단독 SVG는 값을 직접 넣고, report.html은 같은 마크에 CSS 변수를 쓴다(class로 구분).
const LIGHT = {
  surface: '#ffffff', text: '#191919', text2: '#666666', grid: '#e6e6e6', axis: '#bdbdbd',
  focus: '#257de0', muted: '#a6a6a6', s1: '#257de0', s2: '#f47230',
};
const fill = (cls, standalone) => (standalone ? `fill="${LIGHT[cls]}"` : `class="f-${cls}"`);
const stroke = (cls, standalone) => (standalone ? `stroke="${LIGHT[cls]}"` : `class="s-${cls}"`);
const rect = (x, y, w, h, r, end) => {
  // 데이터 끝만 4px 둥글게(end: 'right' | 'top'), 기준선 쪽은 각지게
  if (w <= 0 || h <= 0) return '';
  r = Math.min(r, end === 'right' ? w : h, end === 'right' ? h / 2 : w / 2);
  return end === 'right'
    ? `M${x},${y}H${x + w - r}A${r},${r} 0 0 1 ${x + w},${y + r}V${y + h - r}A${r},${r} 0 0 1 ${x + w - r},${y + h}H${x}Z`
    : `M${x},${y + h}V${y + r}A${r},${r} 0 0 1 ${x + r},${y}H${x + w - r}A${r},${r} 0 0 1 ${x + w},${y + r}V${y + h}Z`;
};
const svgOpen = (w, h, title, desc, standalone) => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${w} ${h}" width="${w}" height="${h}" role="img" aria-labelledby="t d" font-family="${esc(FONT)}"${standalone ? '' : ' class="chart"'}>
<title id="t">${esc(title)}</title><desc id="d">${esc(desc)}</desc>
${standalone ? `<rect width="${w}" height="${h}" fill="${LIGHT.surface}"/>` : ''}`;
const text = (x, y, s, cls, standalone, extra = '') =>
  `<text x="${x}" y="${y}" ${fill(cls, standalone)} ${extra}>${esc(s)}</text>`;
const header = (lines, standalone) => lines.map((l, i) =>
  text(16, 26 + i * 18, l, i === 0 ? 'text' : 'text2', standalone, i === 0 ? 'font-size="16" font-weight="600"' : 'font-size="12"')).join('\n');

// ---- 그래프 1: 연령 구간별 카페 → 디저트 비율(가로 막대) ----
function chart1(standalone) {
  const W = 720, top = 112, rowH = 34, barH = 18, left = 110, right = 210;
  const H = top + p1.length * rowH + 44;
  const max = 50, scale = (v) => (v / max) * (W - left - right);
  const desc = p1.map((d) => `${d.label} ${fmt(pct(d.num, d.den))}(${d.num}/${d.den})`).join(', ');
  let s = svgOpen(W, H, 'NFR-08 패턴 1 · 연령 구간별 카페 → 디저트 비율', desc, standalone);
  s += header([
    '패턴 1 · 20대 이하의 카페 → 디저트 이동',
    `대상: 방문 처리된 카페 예약을 가진 손님(${p1.reduce((a, d) => a + d.people, 0)}명 · 카페 방문 ${p1.reduce((a, d) => a + d.den, 0)}건) · 관찰 기간 ${PERIOD}(Asia/Seoul)`,
    '분모: 그 연령 구간의 카페 방문 수 · 분자: 같은 손님의 같은 날 바로 다음 방문이 디저트인 수',
    `20대 이하 ${fmt(pct(+twenties.cafe_then_dessert, +twenties.cafe_visits))} vs 그 밖 ${fmt(pct(+others.cafe_then_dessert, +others.cafe_visits))} (${(pct(+twenties.cafe_then_dessert, +twenties.cafe_visits) / pct(+others.cafe_then_dessert, +others.cafe_visits)).toFixed(1)}배)`,
  ], standalone);
  for (const g of [0, 10, 20, 30, 40, 50]) {
    const x = left + scale(g);
    s += `<line x1="${x}" x2="${x}" y1="${top - 6}" y2="${top + p1.length * rowH}" ${stroke('grid', standalone)} stroke-width="1"/>`;
    s += text(x, top + p1.length * rowH + 16, `${g}%`, 'text2', standalone, 'font-size="11" text-anchor="middle"');
  }
  p1.forEach((d, i) => {
    const y = top + i * rowH + (rowH - barH) / 2, v = pct(d.num, d.den);
    const tip = `${d.label}: ${fmt(v)} (${d.num}/${d.den}건, 손님 ${d.people}명)`;
    s += text(left - 10, y + barH / 2 + 4, d.label, 'text', standalone, `font-size="13" text-anchor="end"${d.focus ? ' font-weight="600"' : ''}`);
    s += `<g class="mark" data-tip="${esc(tip)}"><title>${esc(tip)}</title>`
      + `<rect x="${left}" y="${y - 7}" width="${W - left - right + 190}" height="${barH + 14}" fill="transparent"/>`
      + `<path d="${rect(left, y, scale(v), barH, 4, 'right')}" ${fill(d.focus ? 'focus' : 'muted', standalone)}/></g>`;
    s += text(left + scale(v) + 8, y + barH / 2 + 4, `${fmt(v)}  (${d.num}/${d.den})`, 'text', standalone, `font-size="12"${d.focus ? ' font-weight="600"' : ''}`);
  });
  s += `<line x1="${left}" x2="${left}" y1="${top - 6}" y2="${top + p1.length * rowH}" ${stroke('axis', standalone)} stroke-width="1"/>`;
  s += text(16, H - 10, '같은 날 이어진 방문: 손님 · 날짜(예약 시작 시각의 서울 날짜)별 방문 처리 예약을 시작 시각 순으로 놓고 카페 바로 다음 방문의 업종을 봄', 'text2', standalone, 'font-size="11"');
  return s + '</svg>';
}

// ---- 그래프 2: 요일별 주점 저녁 예약(문 연 주점 · 날 1곳당, 세로 막대) ----
function chart2(standalone) {
  const W = 720, H = 400, top = 112, bottom = 330, left = 64, right = 40;
  const max = 4, plotW = W - left - right, band = plotW / p2.length, barW = 44;
  const y = (v) => bottom - (v / max) * (bottom - top);
  const desc = p2.map((d) => `${d.label} ${d.value.toFixed(2)}건(${d.evening}건/${d.openDays}일)`).join(', ');
  let s = svgOpen(W, H, 'NFR-08 패턴 2 · 요일별 주점 저녁 예약', desc, standalone);
  s += header([
    '패턴 2 · 금요일 저녁 주점 예약 집중',
    `대상: 주점 2곳의 취소 아닌 예약 중 저녁(17:00 ~ 20:59, Asia/Seoul) ${p2.reduce((a, d) => a + d.evening, 0)}건 · 관찰 기간 ${PERIOD}(각 요일 ${p2[0].dates}일)`,
    '값: 저녁 예약 수 ÷ 문 연 주점 · 날 수(일요일은 1곳 휴무) · 비교: 다른 요일 합계 기준 평균',
    `금요일 ${p2Fri.value.toFixed(2)}건 vs 다른 요일 ${p2OthersRate.toFixed(2)}건 (${(p2Fri.value / p2OthersRate).toFixed(1)}배) · 예약 수로는 ${p2Raw.friday_evening}건 vs 평균 ${p2Raw.other_days_evening_avg}건`,
  ], standalone);
  for (const g of [0, 1, 2, 3, 4]) {
    s += `<line x1="${left}" x2="${W - right}" y1="${y(g)}" y2="${y(g)}" ${stroke(g === 0 ? 'axis' : 'grid', standalone)} stroke-width="1"/>`;
    s += text(left - 8, y(g) + 4, String(g), 'text2', standalone, 'font-size="11" text-anchor="end"');
  }
  s += text(left - 8, top - 12, '건 / 문 연 주점 · 날', 'text2', standalone, 'font-size="11" text-anchor="start" dx="-40"');
  p2.forEach((d, i) => {
    const cx = left + band * i + band / 2, x = cx - barW / 2;
    const tip = `${d.label}요일 저녁: ${d.evening}건 / 문 연 주점 · 날 ${d.openDays} = ${d.value.toFixed(2)}건 (늦은 밤 21시 이후 ${d.late}건)`;
    s += `<g class="mark" data-tip="${esc(tip)}"><title>${esc(tip)}</title>`
      + `<rect x="${cx - band / 2 + 2}" y="${top}" width="${band - 4}" height="${bottom - top}" fill="transparent"/>`
      + `<path d="${rect(x, y(d.value), barW, bottom - y(d.value), 4, 'top')}" ${fill(d.focus ? 'focus' : 'muted', standalone)}/></g>`;
    s += text(cx, bottom + 18, d.label, 'text', standalone, `font-size="13" text-anchor="middle"${d.focus ? ' font-weight="600"' : ''}`);
    if (d.focus) s += text(cx, y(d.value) - 8, `${d.value.toFixed(2)} (${d.evening}건)`, 'text', standalone, 'font-size="12" font-weight="600" text-anchor="middle"');
  });
  const ya = y(p2OthersRate);
  s += `<line x1="${left}" x2="${W - right}" y1="${ya}" y2="${ya}" ${stroke('text2', standalone)} stroke-width="1.5" stroke-dasharray="4 4"/>`;
  s += text(W - right, ya - 6, `다른 요일 평균 ${p2OthersRate.toFixed(2)}`, 'text2', standalone, 'font-size="11" text-anchor="end"');
  s += text(16, H - 12, '시간대는 프로젝트 공통 TimeBand.EVENING(17 ~ 21시). 예약 수는 대시보드 시간대별 예약(FR-ANL-07)처럼 취소를 뺌', 'text2', standalone, 'font-size="11"');
  return s + '</svg>';
}

// ---- 그래프 3: 집단별 60일 재방문율(묶은 막대, 축 하나 %) ----
function chart3(standalone) {
  const W = 720, H = 516, top = 196, bottom = 400, left = 64, right = 40;
  const y = (v) => bottom - (v / 100) * (bottom - top);
  const groupW = (W - left - right) / p3.length, barW = 56, gap = 6;
  const desc = p3.map((m) => `${m.metric}: 코스 추천 이용자 ${fmt(pct(m.a.n, m.a.d))}(${m.a.n}/${m.a.d}), 그 밖의 회원 ${fmt(pct(m.b.n, m.b.d))}(${m.b.n}/${m.b.d})`).join('; ');
  let s = svgOpen(W, H, 'NFR-08 패턴 3 · 코스 추천 이용자의 60일 재방문율', desc, standalone);
  s += header([
    '패턴 3 · 코스 추천 이용자의 60일 재방문율 (FR-ANL-06 정의)',
    `코스 추천 이용자: 관찰 기간 안의 '다음 코스로 예약하기' 예약이 방문 처리돼 소개가 확정된 회원 ${p3Region.A.customers}명`,
    `비교 집단: 관찰 기간에 방문한 그 밖의 회원 ${p3Region.B.customers}명 · 관찰 기간 ${PERIOD}`,
    `재방문: 바로 앞 방문일과 1 ~ ${ctx.revisit_days}일 간격인 다른 날 방문이 있음(같은 날은 재방문 아님)`,
    '권역 단위: 분모 손님 수 · 분자 재방문 손님 수',
    '가게 단위: 분모 손님 · 가게 쌍(코스 추천 이용자는 소개로 간 그 가게) · 분자 그 가게 재방문 쌍',
  ], standalone);
  // 범례(두 계열)
  const legend = [['s1', '코스 추천 이용자'], ['s2', '그 밖의 회원']];
  legend.forEach(([c, l], i) => {
    const lx = left + i * 150;
    s += `<rect x="${lx}" y="${top - 56}" width="12" height="12" rx="2" ${fill(c, standalone)}/>` + text(lx + 18, top - 46, l, 'text', standalone, 'font-size="12"');
  });
  for (const g of [0, 25, 50, 75, 100]) {
    s += `<line x1="${left}" x2="${W - right}" y1="${y(g)}" y2="${y(g)}" ${stroke(g === 0 ? 'axis' : 'grid', standalone)} stroke-width="1"/>`;
    s += text(left - 8, y(g) + 4, `${g}%`, 'text2', standalone, 'font-size="11" text-anchor="end"');
  }
  p3.forEach((m, i) => {
    const cx = left + groupW * i + groupW / 2;
    [['a', 's1', -1, '코스 추천 이용자'], ['b', 's2', 1, '그 밖의 회원']].forEach(([k, c, side, name]) => {
      const v = pct(m[k].n, m[k].d), x = side < 0 ? cx - gap / 2 - barW : cx + gap / 2;
      const tip = `${m.metric} · ${name}: ${fmt(v)} (${m[k].n}/${m[k].d}${m[k].unit})`;
      s += `<g class="mark" data-tip="${esc(tip)}"><title>${esc(tip)}</title>`
        + `<rect x="${x - 4}" y="${top}" width="${barW + 8}" height="${bottom - top}" fill="transparent"/>`
        + `<path d="${rect(x, y(v), barW, bottom - y(v), 4, 'top')}" ${fill(c, standalone)}/></g>`;
      s += text(x + barW / 2, y(v) - 20, fmt(v), 'text', standalone, 'font-size="12" font-weight="600" text-anchor="middle"');
      s += text(x + barW / 2, y(v) - 6, `${m[k].n}/${m[k].d}`, 'text2', standalone, 'font-size="11" text-anchor="middle"');
    });
    s += text(cx, bottom + 18, m.metric, 'text', standalone, 'font-size="13" text-anchor="middle"');
  });
  s += text(16, H - 66, '해석: 관찰 기간 전체의 재방문을 비교하므로 소개 방문 전에 있었던 재방문도 들어갈 수 있다.', 'text', standalone, 'font-size="11"');
  s += text(16, H - 48, '가상 데이터에서 소개가 확정된 회원의 재방문율이 더 높았다는 뜻이며, 코스 추천이 재방문을 늘렸다는 인과를 뜻하지 않는다.', 'text', standalone, 'font-size="11"');
  s += text(16, H - 30, `참고: 코스 추천 이용자의 그 밖의 가게 ${p3Store.A2.revisit_pct}%(${p3Store.A2.revisited_pairs}/${p3Store.A2.pairs}) · 비회원 권역 ${p3Region.C.revisit_pct}%(${p3Region.C.revisited_customers}/${p3Region.C.customers})`, 'text2', standalone, 'font-size="11"');
  s += text(16, H - 12, `권역 단위는 방문일 수 차이(평균 ${p3Region.A.avg_visit_days}일 vs ${p3Region.B.avg_visit_days}일)의 영향을 받음. 60일을 다 볼 수 있는 손님만: ${p3Robust.A.revisit_pct}% vs ${p3Robust.B.revisit_pct}%`, 'text2', standalone, 'font-size="11"');
  return s + '</svg>';
}

// ---- 출력 ----
mkdirSync(join(here, 'charts'), { recursive: true });
const charts = [['pattern1-cafe-to-dessert', chart1], ['pattern2-friday-evening-pub', chart2], ['pattern3-course-revisit', chart3]];
for (const [name, fn] of charts) writeFileSync(join(here, 'charts', `${name}.svg`), fn(true));

const table = (cols, rows) => `<table><thead><tr>${cols.map((c) => `<th>${esc(c)}</th>`).join('')}</tr></thead><tbody>${
  rows.map((r) => `<tr>${r.map((v) => `<td>${esc(v)}</td>`).join('')}</tr>`).join('')}</tbody></table>`;
const tables = [
  table(['연령 구간', '손님', '카페 방문(분모)', '바로 다음이 디저트(분자)', '비율'], p1.map((d) => [d.label, d.people, d.den, d.num, fmt(pct(d.num, d.den))])),
  table(['요일', '날 수', '문 연 주점 · 날', '저녁 17 ~ 21시', '늦은 밤 21시 ~', '저녁 / 문 연 주점 · 날'], p2.map((d) => [d.label, d.dates, d.openDays, d.evening, d.late, d.value.toFixed(2)])),
  table(['단위', '집단', '분자', '분모', '재방문율'], [
    ...p3.flatMap((m) => [[m.metric, '코스 추천 이용자', m.a.n, `${m.a.d}${m.a.unit}`, fmt(pct(m.a.n, m.a.d))],
      [m.metric, '그 밖의 회원', m.b.n, `${m.b.d}${m.b.unit}`, fmt(pct(m.b.n, m.b.d))]]),
    ['가게 단위(참고)', '코스 추천 이용자 · 그 밖의 가게', p3Store.A2.revisited_pairs, `${p3Store.A2.pairs}쌍`, `${p3Store.A2.revisit_pct}%`],
    ['권역 단위(참고)', '비회원', p3Region.C.revisited_customers, `${p3Region.C.customers}명`, `${p3Region.C.revisit_pct}%`],
    ['권역 · 60일 관찰 가능', '코스 추천 이용자', p3Robust.A.revisited_customers, `${p3Robust.A.customers}명`, `${p3Robust.A.revisit_pct}%`],
    ['권역 · 60일 관찰 가능', '그 밖의 회원', p3Robust.B.revisited_customers, `${p3Robust.B.customers}명`, `${p3Robust.B.revisit_pct}%`],
  ]),
];

const tokens = (o) => `--surface-1:${o.surface};--text-primary:${o.text};--text-secondary:${o.text2};--grid:${o.grid};--axis:${o.axis};--focus:${o.focus};--muted:${o.muted};--series-1:${o.s1};--series-2:${o.s2};`;
const DARK = { surface: '#191919', text: '#efefef', text2: '#9c9c9c', grid: '#2e2e2e', axis: '#555555', focus: '#338ced', muted: '#6b6b6b', s1: '#338ced', s2: '#e76624' };
const html = `<!doctype html>
<html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>NFR-08 패턴 분석</title>
<style>
.viz-root{color-scheme:light;${tokens(LIGHT)}}
@media (prefers-color-scheme: dark){:root:where(:not([data-theme="light"])) .viz-root{color-scheme:dark;${tokens(DARK)}}}
:root[data-theme="dark"] .viz-root{color-scheme:dark;${tokens(DARK)}}
html,body{margin:0;padding:0;}
.viz-root{background:var(--surface-1);color:var(--text-primary);font-family:${FONT};padding:16px;min-height:100vh;box-sizing:border-box;}
.wrap{max-width:760px;margin:0 auto;}
h1{font-size:20px;margin:8px 0 4px}p.meta{color:var(--text-secondary);font-size:13px;margin:0 0 16px}
section{margin:0 0 28px}svg.chart{width:100%;height:auto;display:block}
.f-text{fill:var(--text-primary)}.f-text2{fill:var(--text-secondary)}.f-focus{fill:var(--focus)}.f-muted{fill:var(--muted)}
.f-s1{fill:var(--series-1)}.f-s2{fill:var(--series-2)}.s-grid{stroke:var(--grid)}.s-axis{stroke:var(--axis)}.s-text2{stroke:var(--text-secondary)}
.mark:hover path{opacity:.85}
#tip{position:fixed;pointer-events:none;background:var(--surface-1);color:var(--text-primary);border:1px solid var(--axis);border-radius:6px;padding:6px 8px;font-size:12px;display:none;max-width:320px;box-shadow:0 2px 8px rgba(0,0,0,.15)}
details{margin-top:8px;font-size:13px}table{border-collapse:collapse;width:100%;margin-top:6px}
th,td{border-bottom:1px solid var(--grid);padding:4px 6px;text-align:right}th:first-child,td:first-child{text-align:left}
th{color:var(--text-secondary);font-weight:500}
</style></head>
<body><div class="viz-root"><div class="wrap">
<h1>NFR-08 가상 데이터 패턴 확인</h1>
<p class="meta">격리 MySQL · 스키마 ${esc(ctx.schema_version)} · 가상 손님 ${esc(ctx.customers)}명 · 관찰 기간 예약 ${esc(ctx.reservations_in_period)}건(방문 ${esc(ctx.visited)}) · 소개 수수료 ${esc(ctx.referral_fees)}건(관찰 기간 안 ${esc(ctx.referral_fees_in_period)}건) · 관찰 기간 ${esc(PERIOD)}(Asia/Seoul). 기존 대시보드는 그대로이고 이 자료는 별도 분석 자료다.</p>
${charts.map(([, fn], i) => `<section>${fn(false)}<details><summary>표로 보기</summary>${tables[i]}</details></section>`).join('\n')}
<div id="tip" role="tooltip"></div>
</div>
</div>
<script>
const tip=document.getElementById('tip');
document.querySelectorAll('.mark').forEach(m=>{
  m.addEventListener('pointermove',e=>{tip.textContent=m.dataset.tip;tip.style.display='block';
    const x=Math.min(e.clientX+12,window.innerWidth-tip.offsetWidth-8);tip.style.left=x+'px';tip.style.top=(e.clientY+12)+'px';});
  m.addEventListener('pointerleave',()=>{tip.style.display='none';});
  m.querySelector('title')?.remove();
});
</script>
</body></html>`;
writeFileSync(join(here, 'report.html'), html);
console.log('charts/*.svg 3개, report.html 작성');

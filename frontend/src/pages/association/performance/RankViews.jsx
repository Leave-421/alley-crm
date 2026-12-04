import { useEffect, useRef, useState } from 'react';
import views from './RankViews.module.css';

/**
 * 가게 성과 순위 박스의 지표별 시각화(예약 수 탭의 막대는 StorePerformancePage의 MetricRank 안에 있다).
 * 모두 rows = [{ store, value }](value가 null이면 숨긴 가게 · 값 없음)와 metric({ text, empty, label, ... })을 받는다.
 * 값이 없는 가게는 그림에 넣지 않고 아래 한 줄로 알린다. 숫자는 늘 글자로 같이 적는다.
 */

const tip = (row, metric) => `${row.store.storeName}: ${row.value == null ? metric.empty(row.store) : metric.text(row.value)}`;

/** 그림에 못 넣은 가게(값 없음)를 한 줄로 */
function Unplotted({ rows, metric }) {
  if (rows.length === 0) return null;
  return (
    <p className={views.unplotted}>
      그림에 없는 가게: {rows.map((row) => `${row.store.storeName}(${metric.empty(row.store)})`).join(' · ')}
    </p>
  );
}

/* ── 세로 막대(취소율): 큰 순으로 늘어놓고 막대 위에 값, 아래에 가게 이름 ── */
export function RankColumns({ rows, metric }) {
  const plotted = rows.filter((row) => row.value != null);
  const rest = rows.filter((row) => row.value == null);
  if (plotted.length === 0) return <Unplotted rows={rest} metric={metric} />;
  const max = Math.max(0.0001, ...plotted.map((row) => row.value));
  return (
    <>
      <ol className={views.cols} aria-label={`${metric.label}(높은 순)`}>
        {plotted.map((row) => (
          <li key={row.store.storeId} className={views.col} title={tip(row, metric)}>
            <span className={views.colValue}>{metric.text(row.value)}</span>
            <span className={views.colTrack} aria-hidden="true">
              <span className={views.colBar} style={{ '--p': `${(row.value / max) * 100}%` }} />
            </span>
            <span className={views.colName}>{row.store.storeName}</span>
          </li>
        ))}
      </ol>
      <Unplotted rows={rest} metric={metric} />
    </>
  );
}

/* ── 손님 수 × 재방문율 지도(재방문율): 한 점이 가게 하나. 오른쪽 위일수록 손님도 많고 다시 오는 가게 ── */
const DOT = 14;
const LABEL_H = 16;
const LABEL_GAP = 12;

/** 눈금 간격: 최댓값 안에 눈금이 ticks개쯤 들어가는 보기 좋은 값(1 · 2 · 2.5 · 5 · 10 배) */
function niceStep(max, ticks) {
  const raw = max / ticks;
  const base = 10 ** Math.floor(Math.log10(raw));
  return ([1, 2, 2.5, 5, 10].map((multiple) => multiple * base).find((step) => step >= raw) ?? base * 10);
}

/** 구역 설명 네 칸(자리는 CSS의 zoneTL · zoneTR · zoneBL · zoneBR와 같다) */
const ZONES = [
  { key: 'TL', text: '손님은 적어도 다시 와요' },
  { key: 'TR', text: '손님도 많고 다시 와요' },
  { key: 'BL', text: '손님도 적고 한 번에 그쳐요' },
  { key: 'BR', text: '손님은 많은데 한 번에 그쳐요' },
];

function zoneRect(zone, area) {
  const w = zone.text.length * 10.5;
  const x = zone.key.endsWith('L') ? 10 : area.w - 10 - w;
  const y = zone.key.startsWith('T') ? 8 : area.h - 22 - 14;
  return { x, y, w, h: 14 };
}

const rangeTo = (max, step) => Array.from({ length: Math.round(max / step) + 1 }, (_, i) => i * step);

/**
 * 점 옆 가게 이름 자리 정하기: 오른쪽 → 왼쪽 → 위 → 아래 → 한 줄씩 비껴서 순으로, 다른 이름 · 점과 겹치지 않는 첫 자리를 쓴다.
 * 겹치지 않는 자리가 없어도 이름은 감추지 않고 가장 덜 겹치는 자리에 둔다. points는 중요한 점(고른 가게, 값이 큰 가게)부터.
 * blocked는 이미 글씨가 놓인 자리(구역 설명 · 평균 글씨)라 이름이 피해 간다.
 */
const hit = (a, b) => a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;
const dotRect = (point) => ({ x: point.x - DOT / 2 - 2, y: point.y - DOT / 2 - 2, w: DOT + 4, h: DOT + 4 });

/**
 * 점 겹침 풀기: 가까운 두 점을 서로 반대로 조금씩 밀어 떨어뜨린다.
 * 가게 이름이 점 옆(가로)에 놓이므로, 가로로는 SPREAD_X_WIDE(좁은 화면은 SPREAD_X_NARROW)배 더 넓게 띄운다.
 * 밀린 거리는 점 몇 개 크기라 위치 읽기에 큰 영향이 없고, 정확한 값은 카드 · 툴팁에 그대로 나온다.
 */
const SPREAD_X_WIDE = 2.6;
const SPREAD_X_NARROW = 1.8;

function spreadDots(points, area) {
  const SPREAD_X = area.w < 600 ? SPREAD_X_NARROW : SPREAD_X_WIDE;
  const gap = DOT + 6;
  const out = points.map((point) => ({ ...point, x: point.x / SPREAD_X })); // 가로를 줄여 계산하면 가로 간격이 SPREAD_X배로 넓어진다
  const maxX = area.w / SPREAD_X;
  for (let round = 0; round < 120; round += 1) {
    let moved = false;
    for (let i = 0; i < out.length; i += 1) {
      for (let j = i + 1; j < out.length; j += 1) {
        const dx = out[j].x - out[i].x;
        const dy = out[j].y - out[i].y;
        const dist = Math.hypot(dx, dy);
        if (dist >= gap) continue;
        const ux = dist > 0.01 ? dx / dist : 1;
        const uy = dist > 0.01 ? dy / dist : 0;
        const push = (gap - dist) / 2;
        out[i].x -= ux * push;
        out[i].y -= uy * push;
        out[j].x += ux * push;
        out[j].y += uy * push;
        moved = true;
      }
    }
    out.forEach((point) => {
      point.x = Math.min(maxX - DOT / 2 / SPREAD_X, Math.max(DOT / 2 / SPREAD_X, point.x));
      point.y = Math.min(area.h - DOT / 2, Math.max(DOT / 2, point.y));
    });
    if (!moved) break;
  }
  return out.map((point) => ({ ...point, x: point.x * SPREAD_X }));
}

/** 가게 이름 글씨 너비 어림(12px 굵은 글씨: 한글 12.5 · 띄어쓰기 4 · 나머지 7) */
const textWidth = (name) => [...name].reduce((total, ch) => total + (/[가-힣]/.test(ch) ? 12.5 : ch === ' ' ? 4 : 7), 2);

function placeLabels(points, area, blocked) {
  const overlap = (a, b) => Math.max(0, Math.min(a.x + a.w, b.x + b.w) - Math.max(a.x, b.x)) * Math.max(0, Math.min(a.y + a.h, b.y + b.h) - Math.max(a.y, b.y));
  const dots = points.map(dotRect);
  const taken = [...blocked];
  const spots = {};
  points.forEach((point) => {
    const { x, y, w } = point;
    const beside = (dy) => [
      { ax: x + LABEL_GAP, anchor: 'start', y: y - LABEL_H / 2 + dy },
      { ax: x - LABEL_GAP, anchor: 'end', y: y - LABEL_H / 2 + dy },
    ];
    const aboveBelow = (dist) => [
      { ax: x, anchor: 'mid', y: y - dist - LABEL_H },
      { ax: x, anchor: 'mid', y: y + dist },
    ];
    const candidates = [...beside(0), ...aboveBelow(LABEL_GAP), ...beside(-LABEL_H), ...beside(LABEL_H), ...aboveBelow(LABEL_GAP + LABEL_H), ...beside(-2 * LABEL_H), ...beside(2 * LABEL_H), ...aboveBelow(LABEL_GAP + 2 * LABEL_H)];
    let best = null;
    for (const candidate of candidates) {
      const left = candidate.anchor === 'start' ? candidate.ax : candidate.anchor === 'end' ? candidate.ax - w : candidate.ax - w / 2;
      const rect = { x: left, y: candidate.y, w, h: LABEL_H };
      const outside = Math.max(0, -rect.x, -rect.y, rect.x + rect.w - area.w, rect.y + rect.h - area.h);
      const cost = outside * 1000 + [...taken, ...dots].reduce((total, other) => total + overlap(other, rect), 0);
      if (!best || cost < best.cost) best = { ...candidate, rect, cost };
      if (cost === 0) break;
    }
    taken.push(best.rect);
    spots[point.id] = { ax: best.ax, y: best.y, anchor: best.anchor };
  });
  return spots;
}

const ANCHOR_SHIFT = { start: 'none', end: 'translateX(-100%)', mid: 'translateX(-50%)' };

export function RankScatter({ rows, metric }) {
  const plotted = rows.filter((row) => row.value != null);
  const rest = rows.filter((row) => row.value == null);
  const [pickedId, setPickedId] = useState(null);
  const areaRef = useRef(null);
  const [area, setArea] = useState({ w: 0, h: 0 });
  const hasPlot = plotted.length > 0;

  useEffect(() => {
    const element = areaRef.current;
    if (!element) return undefined;
    const read = () => setArea({ w: element.clientWidth, h: element.clientHeight });
    read();
    const observer = new ResizeObserver(read);
    observer.observe(element);
    return () => observer.disconnect();
  }, [hasPlot]);

  if (!hasPlot) return <Unplotted rows={rest} metric={metric} />;

  const stores = plotted.map((row, index) => ({ row, rank: index + 1, id: row.store.storeId, customers: row.store.revisit.customers, revisited: row.store.revisit.revisitedCustomers, rate: row.value }));
  const xStep = niceStep(Math.max(...stores.map((item) => item.customers)), 5);
  const xMax = Math.ceil(Math.max(...stores.map((item) => item.customers)) / xStep) * xStep;
  const yStep = niceStep(Math.max(...stores.map((item) => item.rate)), 6);
  const yMax = Math.ceil(Math.max(...stores.map((item) => item.rate)) / yStep - 1e-9) * yStep;
  const avgRate = stores.reduce((total, item) => total + item.rate, 0) / stores.length;
  const avgCustomers = stores.reduce((total, item) => total + item.customers, 0) / stores.length;
  const picked = stores.find((item) => item.id === pickedId) ?? stores[0];

  const xPct = (customers) => (customers / xMax) * 100;
  const yPct = (rate) => (rate / yMax) * 100;
  // 이름 자리 정하기: 고른 가게부터, 그다음 재방문율이 높은 순
  const ordered = [picked, ...stores.filter((item) => item !== picked)];
  const home = stores.map((item) => ({ id: item.id, x: (xPct(item.customers) / 100) * area.w, y: (1 - yPct(item.rate) / 100) * area.h }));
  const shown = area.w > 0 ? spreadDots(home, area) : home;
  const shift = Object.fromEntries(shown.map((point, i) => [point.id, { dx: point.x - home[i].x, dy: point.y - home[i].y }]));
  const spots = ordered.map((item) => {
    const point = shown[stores.indexOf(item)];
    return { id: item.id, x: point.x, y: point.y, w: textWidth(item.row.store.storeName) };
  });
  const avgY = (1 - yPct(avgRate) / 100) * area.h;
  const avgX = (xPct(avgCustomers) / 100) * area.w;
  const avgRateText = `평균 ${metric.text(avgRate)}`;
  const avgCustomersText = `평균 ${Math.round(avgCustomers)}명`;
  const avgRects = [
    { x: area.w - 6 - avgRateText.length * 7, y: avgY - 17, w: avgRateText.length * 7, h: 14 },
    { x: avgX + 6, y: area.h - 18, w: avgCustomersText.length * 7, h: 14 },
  ];
  // 구역 설명은 넓은 화면에서만 보이고, 점이 그 자리에 있으면 감춘다
  const wide = !window.matchMedia('(max-width: 899px)').matches;
  const zones = (wide && area.w > 0 ? ZONES : []).map((zone) => ({ ...zone, rect: zoneRect(zone, area) })).filter((zone) => !spots.some((spot) => hit(dotRect(spot), zone.rect)));
  const labels = area.w > 0 ? placeLabels(spots, area, [...avgRects, ...zones.map((zone) => zone.rect)]) : {};

  return (
    <>
      <div className={views.map}>
        <span className={`${views.axisTitle} ${views.axisTitleY}`}>재방문율</span>
        <div ref={areaRef} className={views.mapArea}>
          {rangeTo(yMax, yStep).map((tick) => (
            <span key={`y${tick}`} className={tick === 0 ? `${views.gridH} ${views.gridBase}` : views.gridH} style={{ bottom: `${yPct(tick)}%` }}>
              <i>{Math.round(tick * 100)}%</i>
            </span>
          ))}
          {rangeTo(xMax, xStep).map((tick) => (
            <span key={`x${tick}`} className={views.gridV} style={{ left: `${xPct(tick)}%` }}>
              <i>{tick}</i>
            </span>
          ))}
          {/* 평균보다 손님도 많고 재방문율도 높은 구역 */}
          <span className={views.goodZone} style={{ left: `${xPct(avgCustomers)}%`, bottom: `${yPct(avgRate)}%` }} aria-hidden="true" />
          <span className={views.avgH} style={{ bottom: `${yPct(avgRate)}%` }} aria-hidden="true">
            <b>{avgRateText}</b>
          </span>
          <span className={views.avgV} style={{ left: `${xPct(avgCustomers)}%` }} aria-hidden="true">
            <b>{avgCustomersText}</b>
          </span>
          {zones.map((zone) => (
            <span key={zone.key} className={`${views.zoneText} ${views[`zone${zone.key}`]}`} aria-hidden="true">
              {zone.text}
            </span>
          ))}
          {stores.map((item) => {
            const good = item.customers >= avgCustomers && item.rate >= avgRate;
            const className = [views.point, good && views.pointGood, item === picked && views.pointPicked].filter(Boolean).join(' ');
            return (
              <span key={item.id} className={className} style={{ left: `${xPct(item.customers)}%`, bottom: `${yPct(item.rate)}%`, transform: `translate(${shift[item.id].dx}px, ${shift[item.id].dy}px)` }}>
                <button type="button" className={views.dot} aria-pressed={item === picked} aria-label={`${item.row.store.storeName}: 방문한 손님 ${item.customers}명 중 ${item.revisited}명이 다시 왔어요`} title={tip(item.row, metric)} onClick={() => setPickedId(item.id)} />
              </span>
            );
          })}
          {stores.map((item) => {
            const spot = labels[item.id];
            return (
              spot && (
                <span key={`name${item.id}`} className={item === picked ? `${views.pointName} ${views.pointNamePicked}` : views.pointName} style={{ left: spot.ax, top: spot.y, transform: ANCHOR_SHIFT[spot.anchor] }}>
                  {item.row.store.storeName}
                </span>
              )
            );
          })}
        </div>
        <span className={`${views.axisTitle} ${views.axisTitleX}`}>방문한 손님 수(명)</span>
      </div>

      <div className={views.pick} aria-live="polite">
        <div className={views.pickText}>
          <strong className={views.pickName}>{picked.row.store.storeName}</strong>
          <span>
            방문한 손님 {picked.customers}명 중 {picked.revisited}명이 다시 왔어요. 재방문율 {picked.rank}위예요.
          </span>
        </div>
        <strong className={views.pickRate}>{metric.text(picked.rate)}</strong>
      </div>
      <p className={views.mapHint}>점을 누르면 가게별 숫자를 볼 수 있어요.</p>
      <Unplotted rows={rest} metric={metric} />
    </>
  );
}

/* ── 네모 쌓기(받은 손님): 네모 하나가 손님 한 명. 많으면 여러 명을 한 칸으로 묶는다 ── */
const MAX_BLOCKS = 30;

export function RankBlocks({ rows, metric }) {
  const plotted = rows.filter((row) => row.value != null);
  const rest = rows.filter((row) => row.value == null);
  if (plotted.length === 0) return <Unplotted rows={rest} metric={metric} />;
  const unit = Math.max(1, Math.ceil(Math.max(...plotted.map((row) => row.value)) / MAX_BLOCKS)); // 네모 하나가 나타내는 사람 수
  return (
    <>
      <p className={views.blockKey}>
        <i aria-hidden="true" />
        네모 하나는 {unit}명이에요.
      </p>
      <ol className={views.blockList} aria-label={`${metric.label}(많은 순)`}>
        {plotted.map((row, index) => (
          <li key={row.store.storeId} className={views.blockRow} title={tip(row, metric)}>
            <span className={views.no}>{index + 1}</span>
            <span className={views.name}>{row.store.storeName}</span>
            <span className={views.blocks} aria-hidden="true">
              {Array.from({ length: Math.ceil(row.value / unit) }, (_, i) => (
                <i key={i} />
              ))}
            </span>
            <span className={views.blockValue}>{metric.text(row.value)}</span>
          </li>
        ))}
      </ol>
      <Unplotted rows={rest} metric={metric} />
    </>
  );
}

/* ── 세 칸(코스 제안 수락률): 값이 높은 쪽부터 상 · 중 · 하로 나눠 가게 이름표를 모은다 ── */
export function RankTiers({ rows, metric }) {
  const plotted = rows.filter((row) => row.value != null);
  const rest = rows.filter((row) => row.value == null);
  if (plotted.length === 0) return <Unplotted rows={rest} metric={metric} />;
  const size = Math.ceil(plotted.length / 3);
  const tiers = [plotted.slice(0, size), plotted.slice(size, size * 2), plotted.slice(size * 2)];
  let rank = 0;
  return (
    <>
      <div className={views.tiers}>
        {tiers.map(
          (tier, level) =>
            tier.length > 0 && (
              <section key={metric.tiers[level]} className={views.tier} data-level={level}>
                <h3 className={views.tierTitle}>{metric.tiers[level]}</h3>
                <ul className={views.tierList}>
                  {tier.map((row) => {
                    rank += 1;
                    return (
                      <li key={row.store.storeId} title={tip(row, metric)}>
                        <span className={views.no}>{rank}</span>
                        <span className={views.name}>{row.store.storeName}</span>
                        <strong>{metric.text(row.value)}</strong>
                      </li>
                    );
                  })}
                </ul>
              </section>
            ),
        )}
      </div>
      <Unplotted rows={rest} metric={metric} />
    </>
  );
}

import { useLayoutEffect, useMemo, useRef, useState } from 'react';
import { neighborhoodPosition } from '@/map/neighborhoodMap.js';
import neighborhoodPhoto from '@/pages/customer/home/assets/neighborhood.webp';
import { TOP_LINES, countText } from './flowLinks.js';
import styles from './FlowMap.module.css';

// 확정 목업 AssocFlow의 동네 그림(330 × 163.1). 가게 점 위치는 neighborhoodMap(목업 좌표)
const MAP_W = 330;
const MAP_H = 163.1;
const MAP_PX_GUESS = 640; // 지도 폭을 재기 전(첫 그림) 값
const MAP_PX_STEP = 40; // 지도 폭이 이만큼 바뀔 때만 곡선을 다시 고른다
// 곡선 고르기(layoutCurves). 거리는 모두 그림 단위(폭 330)
const BENDS = [0.3, -0.3, 0.4, -0.4, 0.5, -0.5, 0.6, -0.6, 0.75, -0.75, 0.9, -0.9]; // 휘는 정도 후보(두 점 거리 대비, 부호 = 휘는 쪽). 0(직선)은 두지 않는다: 모든 선이 곡선
const SAMPLE_T = Array.from({ length: 15 }, (_, i) => 0.05 + i * 0.0643); // 비교할 곡선 위 지점(0.05 ~ 0.95)
// 이름표(.label)의 실제 크기: 글자 11px(한글 한 자 11px, 띄어쓰기 4px) + 좌우 6px 여백, 높이 18px, 점 아래 15px에 가운데가 온다
const LABEL_CHAR_PX = 11;
const LABEL_SPACE_PX = 4;
const LABEL_PAD_PX = 12;
const LABEL_H_PX = 18;
const LABEL_DROP_PX = 15;
const LABEL_MARGIN_PX = 4; // 이름표 둘레로 이만큼은 선이 비켜 간다
const LABEL_HIT = 40000; // 선 위 한 지점이 이름표에 걸릴 때 벌점. 선끼리 붙음 벌점(한 곡선 최대 약 6000)보다 훨씬 커서 이름표를 피하는 게 먼저
const LABEL_T = Array.from({ length: 81 }, (_, i) => i / 80); // 이름표에 걸리는지 볼 곡선 위 지점(이름표가 좁아 촘촘히)
const END_ZONE = 12; // 끝 가게에서 이 거리 안은 남의 선과 모여도 세지 않는다
const NEAR = 20; // 이보다 가까우면 붙었다고 보고 벌점
const BEND_COST = 900; // 많이 휠수록 더하는 벌점(덜 붙는다면 휘는 쪽을 고를 만큼)
const PASSES = 3; // 한 번 놓은 뒤 남은 선을 다 보고 다시 고르는 횟수
const NEIGHBORS = [-1001, -1000, -999, -1, 0, 1, 999, 1000, 1001]; // 칸 번호(x칸 × 1000 + y칸)의 둘레 9칸

/** 가게 ID → 그림 위 [x, y] */
function storePositions(stores) {
  return new Map(
    stores
      .map((store) => [store.id, neighborhoodPosition(store)])
      .filter(([, position]) => position)
      .map(([id, [u, v]]) => [id, [u * MAP_W, v * MAP_H]]),
  );
}

/** 두 가게 사이 선 하나(방향 둘을 합친 수로 굵기, 많은 순). 숨긴 묶음(5명 미만)은 숫자를 모르므로 가장 얇은 점선 */
function pairLines(links, metric, positions) {
  const pairs = new Map();
  for (const link of links) {
    const group = link[metric];
    if (!group.belowMinimum && !group.count) continue;
    const [a, b] = [link.fromStoreId, link.toStoreId].sort();
    const key = `${a}|${b}`;
    const prev = pairs.get(key) ?? { key, a, b, count: 0, directions: [] };
    pairs.set(key, {
      ...prev,
      count: prev.count + (group.count ?? 0), // 두 방향이 모두 숨긴 묶음이면 0 → 점선(kindOf)
      directions: [...prev.directions, { from: link.fromStoreId, to: link.toStoreId, group }],
    });
  }
  const list = [...pairs.values()].filter((pair) => positions.has(pair.a) && positions.has(pair.b)).sort((x, y) => y.count - x.count);
  const max = Math.max(1, ...list.map((pair) => pair.count));
  return list.map((pair, index) => ({ ...pair, rank: index, width: pair.count ? 1.4 + (3.6 * pair.count) / max : 1 }));
}

/** 두 점 사이 곡선의 조절점: 가운데에서 수직으로 bend(두 점 거리 대비)만큼. 부호가 휘는 쪽 */
const controlPoint = ([x1, y1], [x2, y2], bend) => [(x1 + x2) / 2 - (y2 - y1) * bend, (y1 + y2) / 2 + (x2 - x1) * bend];

/** 2차 곡선 위 t(0 ~ 1) 지점 */
function pointAt([x0, y0], [cx, cy], [x2, y2], t) {
  const u = 1 - t;
  return [u * u * x0 + 2 * u * t * cx + t * t * x2, u * u * y0 + 2 * u * t * cy + t * t * y2];
}

/**
 * 가게 이름표 자리(그림 단위 사각형). 이름표는 화면에서 고정 픽셀 크기라, 지도가 작을수록(그림 단위로는) 더 크다.
 * pxPerUnit = 지도 폭(px) / MAP_W. 반환: id → { id, cx, cy, hw, hh } (가운데 · 절반 폭 · 절반 높이)
 */
function labelBoxes(stores, positions, pxPerUnit) {
  const boxes = new Map();
  for (const store of stores) {
    const position = positions.get(store.id);
    if (!position) continue;
    const textPx = [...store.name].reduce((sum, ch) => sum + (ch === ' ' ? LABEL_SPACE_PX : LABEL_CHAR_PX), 0);
    boxes.set(store.id, {
      id: store.id,
      cx: position[0],
      cy: position[1] + LABEL_DROP_PX / pxPerUnit,
      hw: (textPx + LABEL_PAD_PX) / 2 / pxPerUnit,
      hh: LABEL_H_PX / 2 / pxPerUnit,
    });
  }
  return boxes;
}

/** 점 (x, y)가 사각형 box를 margin(그림 단위)만큼 부풀린 안에 있는지 */
const inBox = (x, y, box, margin) => Math.abs(x - box.cx) < box.hw + margin && Math.abs(y - box.cy) < box.hh + margin;

/**
 * 곡선 위 지점들(points)이 다른 가게 이름표를 지나가는 수. 선이 이어 주는 두 가게(pair.a · pair.b)의 이름표는 세지 않는다 —
 * 이름표가 점 바로 아래에 있어서 아래쪽 가게로 가는 선은 어떤 곡선이든 자기 이름표 위를 지나고, 그건 이름표가 선 끝을 덮는 모양이라 괜찮다.
 * margin은 이름표 둘레 여유(LABEL_MARGIN_PX)를 그림 단위로 바꾼 값(box.hh가 이름표 절반 높이라 비율로 구한다).
 */
function labelHits(points, pair, boxes) {
  let hits = 0;
  for (const box of boxes.values()) {
    if (box.id === pair.a || box.id === pair.b) continue;
    const margin = (LABEL_MARGIN_PX / LABEL_H_PX) * box.hh * 2;
    for (const [x, y] of points) if (inBox(x, y, box, margin)) hits++;
  }
  return hits;
}

/**
 * 선이 서로 나란히 붙지 않게 곡선 모양을 고른다. 선마다 휘는 방향 · 정도 후보 중 '붙음 벌점'이 가장 작은 것을 고른다.
 * 붙음 벌점 = 곡선 위 점마다 (NEAR − 가장 가까운 남의 선 · 다른 가게 점 · 이름표까지 거리)²의 합 + 많이 휜 만큼의 벌점.
 * 가장 가까운 한 점만 보면 같은 가게로 모이는 선끼리는 어느 후보든 점수가 같아져서, 곡선 전체 길이로 본다.
 * 이 선의 끝 가게 둘레(END_ZONE)는 남의 선과 모여도 세지 않는다. 많은 순으로 한 번 놓은 뒤, 남은 선을 다 보고 몇 번 다시 고른다.
 * ponytail: 후보 몇 개 중 고르는 방식이라 전체 최적은 아니다. 선이 수백 개가 되면 묶음(edge bundling)으로 바꾼다.
 * @returns key → { d, mid }
 */
function layoutCurves(lines, positions, boxes) {
  const stops = [...positions.entries()];
  const chosen = new Map(); // key → { control, samples }

  const choose = (pair) => {
    const from = positions.get(pair.a);
    const to = positions.get(pair.b);
    // 거리는 제곱으로 비교한다(Math.hypot은 이 안쪽 루프에서 느리다)
    const nearEnd = ([x, y]) => (x - from[0]) ** 2 + (y - from[1]) ** 2 < END_ZONE ** 2 || (x - to[0]) ** 2 + (y - to[1]) ** 2 < END_ZONE ** 2;
    const obstacles = [
      ...[...chosen].filter(([key]) => key !== pair.key).flatMap(([, line]) => line.samples).filter((point) => !nearEnd(point)),
      ...stops.filter(([id]) => id !== pair.a && id !== pair.b).map(([, [x, y]]) => [x, y]),
    ];
    // NEAR보다 먼 점은 벌점이 없으니, NEAR 크기 칸에 나눠 담고 둘레 9칸만 본다(전체 보기에서 점이 수백 개)
    const cell = (x, y) => Math.floor(x / NEAR) * 1000 + Math.floor(y / NEAR);
    const grid = new Map();
    for (const point of obstacles) {
      const key = cell(point[0], point[1]);
      if (!grid.has(key)) grid.set(key, []);
      grid.get(key).push(point);
    }
    const nearestTo = (x, y) => {
      let nearest2 = NEAR ** 2;
      const home = cell(x, y);
      for (const step of NEIGHBORS) {
        for (const [ox, oy] of grid.get(home + step) ?? []) {
          const d2 = (x - ox) * (x - ox) + (y - oy) * (y - oy);
          if (d2 < nearest2) nearest2 = d2;
        }
      }
      return Math.sqrt(nearest2);
    };
    let best = null;
    for (const bend of BENDS) {
      const control = controlPoint(from, to, bend);
      const samples = SAMPLE_T.map((t) => pointAt(from, control, to, t));
      if (samples.some(([x, y]) => x < 3 || x > MAP_W - 3 || y < 3 || y > MAP_H - 3)) continue; // 지도 밖으로 나가는 곡선은 쓰지 않는다
      let penalty = Math.abs(bend) * BEND_COST;
      for (const [x, y] of samples) penalty += (NEAR - nearestTo(x, y)) ** 2;
      penalty += LABEL_HIT * labelHits(LABEL_T.map((t) => pointAt(from, control, to, t)), pair, boxes);
      if (!best || penalty < best.penalty) best = { penalty, control, samples };
    }
    if (best) return best;
    const gentle = controlPoint(from, to, BENDS[0]); // 모든 후보가 지도 밖으로 나가도 직선은 쓰지 않는다: 가장 덜 휜 곡선(밖으로 나간 부분은 지도가 잘라 낸다)
    return { control: gentle, samples: SAMPLE_T.map((t) => pointAt(from, gentle, to, t)) };
  };

  // 첫 번은 모두, 다시 고르기는 눈에 띄는 앞쪽(많은 순) 선만 — 전체 보기의 옅은 선까지 여러 번 고르면 폰에서 느리다
  for (let pass = 0; pass < PASSES; pass++) {
    for (const pair of pass === 0 ? lines : lines.slice(0, TOP_LINES)) chosen.set(pair.key, choose(pair));
  }
  return new Map(
    lines.map((pair) => {
      const from = positions.get(pair.a);
      const to = positions.get(pair.b);
      const { control } = chosen.get(pair.key);
      return [pair.key, { d: `M${from[0]} ${from[1]} Q${control[0]} ${control[1]} ${to[0]} ${to[1]}`, mid: pointAt(from, control, to, 0.5) }];
    }),
  );
}

/**
 * 숫자를 달 진한 선: 많은 순으로 놓되, 이미 놓은 숫자나 가게 이름표와 겹치면 뺀다(뺀 숫자는 툴팁 · 연결별 목록에 있다).
 * 숫자 배지(약 22 × 18px)의 절반 크기만큼 이름표를 부풀려 본다.
 */
function badgeLines(lines, boxes, pxPerUnit) {
  const placed = [];
  for (const pair of lines) {
    if (pair.kind !== 'strong') continue;
    const [x, y] = pair.mid;
    if (placed.some(({ mid: [px, py] }) => Math.abs(px - x) < 22 / pxPerUnit && Math.abs(py - y) < 18 / pxPerUnit)) continue;
    if ([...boxes.values()].some((box) => Math.abs(x - box.cx) < box.hw + 11 / pxPerUnit && Math.abs(y - box.cy) < box.hh + 9 / pxPerUnit)) continue;
    placed.push(pair);
  }
  return placed;
}

const at = ([x, y]) => ({ left: `${(x / MAP_W) * 100}%`, top: `${(y / MAP_H) * 100}%` });

/** 선의 모양: strong(진한 색 + 숫자) · hidden(5명 미만, 숫자를 몰라 점선). 진한 선이 위로 가게 hidden을 먼저 그린다 */
const kindOf = (pair) => (pair.count ? 'strong' : 'hidden');

/**
 * 동네 그림 위 가게 15곳과 그 사이 연결선(A-03 방문 흐름 · A-06 데스크톱 대시보드 공용).
 * - 기본(showAll=false): 많은 순 위 5개만 진한 색 곡선 + 가운데 숫자(두 방향 합). 나머지는 그리지 않는다.
 * - 전체(showAll): 처음에는 선을 그리지 않고 가게 점만 보여 준다. 점이나 이름을 누르면 그 가게의 연결이 모두 나온다(5명 미만은 점선).
 * - 기본 보기에서 가게 이름에 마우스(또는 키보드 초점)를 올리면 그 가게 선만 미리 진하게, 누르면 그 가게 선만 남긴다(focus). 다시 누르면 푼다.
 * 선에 마우스를 올리면 방향별 숫자를 보여 준다(같은 숫자는 화면의 연결별 목록에도 있다).
 */
export default function FlowMap({ stores, links, metric = 'moves', label, showAll = false, focus = null, onFocus }) {
  const [hover, setHover] = useState(null); // 마우스를 올린 선의 key
  const [peek, setPeek] = useState(null); // 마우스 · 초점을 올린 가게 ID(고르기 전 미리 보기)
  const positions = useMemo(() => storePositions(stores), [stores]);
  const name = (id) => stores.find((store) => store.id === id)?.name ?? '가게';

  // 이름표는 고정 픽셀 크기라 선이 비켜 갈 자리(그림 단위)가 지도 폭에 따라 달라진다 → 지도 폭을 재서(40px 단위로 끊어) 곡선을 다시 고른다
  const mapRef = useRef(null);
  const [mapPx, setMapPx] = useState(MAP_PX_GUESS);
  useLayoutEffect(() => {
    const node = mapRef.current;
    if (!node) return undefined;
    const measure = () => node.clientWidth > 0 && setMapPx(Math.round(node.clientWidth / MAP_PX_STEP) * MAP_PX_STEP);
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(node);
    return () => observer.disconnect();
  }, []);
  const pxPerUnit = mapPx / MAP_W;
  const boxes = useMemo(() => labelBoxes(stores, positions, pxPerUnit), [stores, positions, pxPerUnit]);

  // 그릴 선과 모양. 곡선 고르기는 보기가 바뀔 때만 다시 한다(미리 보기 · 선 hover는 색만 바꾼다)
  const lines = useMemo(() => {
    const touches = (pair) => pair.a === focus || pair.b === focus;
    const picked = pairLines(links, metric, positions).filter((pair) => (focus ? touches(pair) : !showAll && pair.rank < TOP_LINES && pair.count > 0));
    const curves = layoutCurves(picked, positions, boxes);
    return picked.map((pair, order) => ({ ...pair, order, ...curves.get(pair.key), kind: kindOf(pair) }));
  }, [links, metric, positions, boxes, showAll, focus]);
  const drawn = [...lines].sort((x, y) => Number(x.kind === 'strong') - Number(y.kind === 'strong') || y.rank - x.rank);
  const shownStores = new Set(lines.flatMap((pair) => [pair.a, pair.b]));
  const hovered = lines.find((pair) => pair.key === hover);
  const viewKey = `${focus ?? 'all'}-${showAll}`; // 보기가 바뀌면 선을 새로 그려 나타나는 모션을 다시 낸다
  const overview = showAll && !focus; // 전체 보기의 처음 화면: 선 없이 점만
  const peeking = peek && !focus && !hover ? peek : null;
  const lineState = (pair) => {
    if (hover) return hover === pair.key ? '' : styles.lineMuted;
    if (!peeking) return '';
    return pair.a === peeking || pair.b === peeking ? styles.lineLift : styles.lineMuted;
  };

  return (
    <div className={styles.map} ref={mapRef}>
      <img src={neighborhoodPhoto} alt={label} className={styles.mapImage} />
      <div className={styles.mapVeil} aria-hidden="true" />
      <svg key={viewKey} className={styles.mapLines} viewBox={`0 0 ${MAP_W} ${MAP_H}`} preserveAspectRatio="none" aria-hidden="true">
        {drawn.map((pair) => (
          <g key={pair.key} className={`${styles[`line_${pair.kind}`]} ${lineState(pair)}`} style={{ '--order': pair.order }}>
            {pair.kind === 'strong' && <path d={pair.d} className={styles.lineCasing} strokeWidth={pair.width + 2.5} />}
            <path d={pair.d} strokeWidth={pair.width} />
            {/* 마우스로 집기 쉽게 보이지 않는 굵은 선 */}
            <path d={pair.d} className={styles.lineHit} onPointerEnter={() => setHover(pair.key)} onPointerLeave={() => setHover(null)} />
          </g>
        ))}
      </svg>

      {stores.map((store) => {
        const position = positions.get(store.id);
        if (!position) return null;
        const quiet = !overview && !shownStores.has(store.id) && focus !== store.id; // 지금 그린 선에 없는 가게는 흐리게(전체 처음 화면은 모든 점이 눌러 볼 대상이라 흐리지 않는다)
        const on = focus === store.id;
        const labelClass = [styles.label, onFocus && styles.labelButton, on && styles.labelOn, quiet && styles.labelQuiet].filter(Boolean).join(' ');
        return (
          <span key={store.id}>
            {/* 점을 눌러도 고른다(마우스 · 터치 편의, 키보드는 이름 버튼). 점이 작아 누를 자리는 ::after로 넓힌다 */}
            <span
              className={[styles.dot, quiet && styles.dotQuiet, onFocus && styles.dotButton].filter(Boolean).join(' ')}
              style={at(position)}
              aria-hidden="true"
              onClick={onFocus ? () => onFocus(on ? null : store.id) : undefined}
            />
            {onFocus ? (
              <button
                type="button"
                className={labelClass}
                style={at(position)}
                aria-pressed={on}
                onClick={() => onFocus(on ? null : store.id)}
                onPointerEnter={() => setPeek(store.id)}
                onPointerLeave={() => setPeek(null)}
                onFocus={() => setPeek(store.id)}
                onBlur={() => setPeek(null)}
              >
                {store.name}
              </button>
            ) : (
              <span className={labelClass} style={at(position)}>
                {store.name}
              </span>
            )}
          </span>
        );
      })}

      {/* 진한 선 가운데 숫자(두 방향 합) — 선을 고르는 단서라 진한 선에만 단다 */}
      {badgeLines(lines, boxes, pxPerUnit).map((pair) => (
          <span key={pair.key} className={styles.badge} style={at(pair.mid)} aria-hidden="true">
            {pair.count.toLocaleString('ko-KR')}
          </span>
        ))}

      {/* 지도 위쪽 선이면 툴팁을 선 아래로(지도 밖으로 잘리지 않게) */}
      {hovered && (
        <div className={hovered.mid[1] < MAP_H * 0.4 ? `${styles.tip} ${styles.tipBelow}` : styles.tip} style={at(hovered.mid)} role="status">
          <strong>
            {name(hovered.a)} ↔ {name(hovered.b)}
          </strong>
          {hovered.directions.map((direction) => (
            <span key={`${direction.from}-${direction.to}`}>
              {name(direction.from)} → {name(direction.to)} <b>{countText(direction.group)}</b>
            </span>
          ))}
        </div>
      )}
    </div>
  );
}

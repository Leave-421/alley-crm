import { useEffect, useState } from 'react';
import { ApiError } from '@/api/client.js';
import { getVisitFlows } from '@/api/analytics.js';
import { neighborhoodPosition } from '@/map/neighborhoodMap.js';
import { useStores } from '@/map/useStores.js';
import neighborhoodPhoto from '@/pages/customer/home/assets/neighborhood.webp';
import styles from './VisitFlowPage.module.css';

// 확정 목업 AssocFlow의 동네 그림(330 × 163.1). 가게 점 위치는 neighborhoodMap(목업 좌표)
const MAP_W = 330;
const MAP_H = 163.1;

/** 가게 ID → 그림 위 [x, y] */
function storePositions(stores) {
  return new Map(
    stores
      .map((store) => [store.id, neighborhoodPosition(store)])
      .filter(([, position]) => position)
      .map(([id, [u, v]]) => [id, [u * MAP_W, v * MAP_H]]),
  );
}

const METRICS = Object.freeze([
  { key: 'moves', label: '확인된 방문 이동', legend: '선 굵기 = 확인된 연계 방문 수', note: '같은 날 연달아 방문 완료가 확인된 경우만 집계해요.' },
  { key: 'exposures', label: '추천 노출', legend: '선 굵기 = 추천 노출 수', note: '앞 가게를 볼 때 뒤 가게를 추천 카드로 보여준 횟수예요. 실제 이동과는 따로 세요.' },
]);

const countText = (group) => (group.belowMinimum ? '5명 미만' : `${group.count.toLocaleString('ko-KR')}건`);

/** 두 가게 사이 선 하나(방향 둘을 합쳐 굵기). 숨긴 묶음(5명 미만)은 숫자를 모르므로 가장 얇은 강조선 */
function pairLines(links, metric, positions) {
  const pairs = new Map();
  for (const link of links) {
    const group = link[metric];
    if (!group.belowMinimum && !group.count) continue;
    const key = [link.fromStoreId, link.toStoreId].sort().join('|');
    const prev = pairs.get(key) ?? { a: link.fromStoreId, b: link.toStoreId, count: 0, hidden: false };
    pairs.set(key, { ...prev, count: prev.count + (group.count ?? 0), hidden: prev.hidden || group.belowMinimum });
  }
  const list = [...pairs.values()].filter((pair) => positions.has(pair.a) && positions.has(pair.b));
  const max = Math.max(1, ...list.map((pair) => pair.count));
  return list.map((pair) => ({ ...pair, width: pair.count ? 1.6 + (3.4 * pair.count) / max : 1.2 }));
}

/**
 * 상인회 방문 흐름(A-03, A21 · FR-ANL-03 · 05). 확정 목업 AssocFlow: 동네 그림 위 15곳과 그 사이 전체 연결선(선 굵기 = 확인된 연계 방문 수),
 * 인기 연결 TOP 3. '확인된 방문 이동'과 '추천 노출'은 전환으로 나눠 보여주고(목업에 없음, 명세), 연결별 숫자는 5명 미만이면 '5명 미만'.
 * 업종별 이동 비율 · 시간대별 예약(FR-ANL-08)은 여유라 넣지 않았다.
 */
export default function VisitFlowPage() {
  const [loaded, setLoaded] = useState(null); // { data } | { error }
  const [metricKey, setMetricKey] = useState('moves');

  useEffect(() => {
    let active = true;
    getVisitFlows()
      .then((data) => active && setLoaded({ data }))
      .catch((error) => active && setLoaded({ error }));
    return () => {
      active = false;
    };
  }, []);

  const { stores } = useStores();
  const positions = storePositions(stores);
  const storeName = (id) => stores.find((store) => store.id === id)?.name ?? '가게';
  const metric = METRICS.find((item) => item.key === metricKey);
  const links = loaded?.data?.links ?? [];
  const lines = pairLines(links, metricKey, positions);
  const listed = links
    .filter((link) => link[metricKey].belowMinimum || link[metricKey].count > 0)
    .sort((a, b) => (b[metricKey].count ?? 0) - (a[metricKey].count ?? 0) || Number(a[metricKey].belowMinimum) - Number(b[metricKey].belowMinimum));

  return (
    <main className={styles.page}>
      <h1 className={styles.title}>가게와 가게 사이의 연결</h1>

      <div className={styles.metrics} role="tablist" aria-label="보여줄 기록">
        {METRICS.map((item) => (
          <button
            key={item.key}
            type="button"
            role="tab"
            aria-selected={item.key === metricKey}
            className={item.key === metricKey ? `${styles.metric} ${styles.metricOn}` : styles.metric}
            onClick={() => setMetricKey(item.key)}
          >
            {item.label}
          </button>
        ))}
      </div>

      <div className={styles.card}>
        <div className={styles.map}>
          <img src={neighborhoodPhoto} alt={`${stores.length}개 가게 ${metric.label} 지도`} className={styles.mapImage} />
          <div className={styles.mapVeil} aria-hidden="true" />
          <svg className={styles.mapLines} viewBox={`0 0 ${MAP_W} ${MAP_H}`} preserveAspectRatio="none" aria-hidden="true">
            {/* 15곳 사이 전체 연결선(기록 없는 선은 가늘게) */}
            {stores.flatMap((a, i) =>
              stores.slice(i + 1).map((b) => {
                const [x1, y1] = positions.get(a.id) ?? [];
                const [x2, y2] = positions.get(b.id) ?? [];
                return x1 === undefined || x2 === undefined ? null : <line key={`${a.id}-${b.id}`} x1={x1} y1={y1} x2={x2} y2={y2} className={styles.baseLine} />;
              }),
            )}
            {lines.map((pair) => {
              const [x1, y1] = positions.get(pair.a);
              const [x2, y2] = positions.get(pair.b);
              return <line key={`${pair.a}|${pair.b}`} x1={x1} y1={y1} x2={x2} y2={y2} strokeWidth={pair.width} className={pair.count ? styles.flowLine : styles.hiddenLine} />;
            })}
          </svg>
          {stores.map((store) => {
            const [x, y] = positions.get(store.id) ?? [];
            if (x === undefined) return null;
            const style = { left: `${(x / MAP_W) * 100}%`, top: `${(y / MAP_H) * 100}%` };
            return (
              <span key={store.id}>
                <span className={styles.dot} style={style} aria-hidden="true" />
                <span className={styles.label} style={style}>
                  {store.name}
                </span>
              </span>
            );
          })}
        </div>
      </div>
      <p className={styles.legend}>
        {metric.legend}
        <br />
        {metric.note} 5명 미만 연결은 가장 얇은 선으로만 보여요.
      </p>

      {!loaded && <p className={styles.cap}>방문 흐름을 불러오는 중이에요…</p>}
      {loaded?.error && (
        <p className={styles.cap} role="alert">
          {loaded.error instanceof ApiError && loaded.error.status === 403 ? '상인회만 볼 수 있어요.' : '방문 흐름을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.'}
        </p>
      )}

      {loaded?.data && (
        <>
          <h2 className={styles.sectionTitle}>인기 연결 TOP 3</h2>
          <div className={`${styles.card} ${styles.listCard}`}>
            {loaded.data.top.length === 0 && <p className={styles.cap}>아직 확인된 연계 방문이 없어요.</p>}
            {loaded.data.top.map((link, index) => (
              <div key={`${link.fromStoreId}-${link.toStoreId}`} className={styles.row}>
                <span className={styles.rank}>{index + 1}</span>
                <span className={styles.rowName}>
                  {storeName(link.fromStoreId)} → {storeName(link.toStoreId)}
                </span>
                <b className={styles.num}>{countText(link.moves)}</b>
              </div>
            ))}
          </div>
          <p className={styles.cap}>확인된 방문 이동 기준이에요.</p>

          <h2 className={styles.sectionTitle}>
            연결별 {metric.label} <span className={styles.count}>{listed.length}</span>
          </h2>
          <div className={`${styles.card} ${styles.listCard}`}>
            {listed.length === 0 && <p className={styles.cap}>아직 기록이 없어요.</p>}
            {listed.map((link) => (
              <div key={`${link.fromStoreId}-${link.toStoreId}`} className={styles.row}>
                <span className={styles.rowName}>
                  {storeName(link.fromStoreId)} → {storeName(link.toStoreId)}
                </span>
                <b className={link[metricKey].belowMinimum ? `${styles.num} ${styles.hidden}` : styles.num}>{countText(link[metricKey])}</b>
              </div>
            ))}
          </div>
        </>
      )}
    </main>
  );
}

import { useEffect, useState } from 'react';
import { ApiError } from '@/api/client.js';
import { getCustomerFlows } from '@/api/ownerAnalytics.js';
import { getMyStore } from '@/api/ownerStore.js';
import { neighborhoodPosition } from '@/map/neighborhoodMap.js';
import { useStores } from '@/map/useStores.js';
import neighborhoodPhoto from '@/pages/customer/home/assets/neighborhood.webp';
import styles from './CustomerFlowPage.module.css';

const MAP_W = 350;
const MAP_H = 172.95;
const TOP_COUNT = 3;

const TABS = Object.freeze([
  { key: 'outbound', label: '보낸 손님', title: '보낸 손님', note: '우리 가게 다음에 같은 날 이어서 간 가게예요.' },
  { key: 'inbound', label: '받은 손님', title: '받은 손님', note: '다른 가게에 들른 뒤 같은 날 이어서 우리 가게에 온 경우예요.' },
]);

const toPoint = ([u, v]) => ({ x: u * MAP_W, y: v * MAP_H });
const countText = (moves) => (moves.belowMinimum ? '5명 미만' : `${moves.count.toLocaleString('ko-KR')}건`);

/**
 * 사장님 손님 흐름(O-07, A22 · FR-ANL-02). 확정 목업 OwnerAlley: 동네 그림 위 우리 가게와 그 방향(보낸 · 받은) TOP 3 가게를 점선으로 잇고,
 * 아래에 가게별 이동. 숫자는 가게 단위 묶음뿐이고 고유 손님 1 ~ 4명 묶음은 '5명 미만'(서버가 숨김, 순서도 서버 그대로).
 * 목업의 '제안 수락률' 카드는 이 화면 API(C17)에 없어 뺐다.
 */
export default function CustomerFlowPage() {
  const [loaded, setLoaded] = useState(null); // { flows, store } | { error }
  const [tab, setTab] = useState('outbound');

  useEffect(() => {
    let active = true;
    Promise.all([getCustomerFlows(), getMyStore().catch(() => null)])
      .then(([flows, store]) => active && setLoaded({ flows, store }))
      .catch((error) => active && setLoaded({ error }));
    return () => {
      active = false;
    };
  }, []);

  const { stores } = useStores();
  const current = TABS.find((item) => item.key === tab);
  const items = loaded?.flows?.[tab] ?? [];
  const top = items.filter((item) => !item.moves.belowMinimum && item.moves.count > 0).slice(0, TOP_COUNT);
  const topIds = new Set(top.map((item) => item.storeId));
  const ownStore = loaded?.store ?? null;
  const basePosition = ownStore ? neighborhoodPosition(ownStore) : null;
  const base = basePosition ? toPoint(basePosition) : null;
  const maxTop = Math.max(1, ...top.map((item) => item.moves.count));

  return (
    <main className={styles.page}>
      <h1 className={styles.title}>우리 가게와 이어진 손님 흐름</h1>

      <div className={`${styles.card} ${styles.mapCard}`}>
        <div className={styles.map}>
          <img src={neighborhoodPhoto} alt="골목 지도" className={styles.mapImage} />
          <div className={styles.mapVeil} aria-hidden="true" />
          {base && (
            <svg className={styles.mapLines} viewBox={`0 0 ${MAP_W} ${MAP_H}`} preserveAspectRatio="none" aria-hidden="true">
              {top.map((item) => {
                const position = neighborhoodPosition(stores.find((store) => store.id === item.storeId) ?? { id: item.storeId, name: item.storeName });
                if (!position) return null;
                const point = toPoint(position);
                const width = 2 + (4 * item.moves.count) / maxTop;
                return (
                  <g key={item.storeId}>
                    <line x1={base.x} y1={base.y} x2={point.x} y2={point.y} className={styles.lineHalo} strokeWidth={width + 4} />
                    <line x1={base.x} y1={base.y} x2={point.x} y2={point.y} className={styles.line} strokeWidth={width} />
                  </g>
                );
              })}
            </svg>
          )}
          {stores.map((store) => {
            if (ownStore && store.id === ownStore.id) return null;
            const position = neighborhoodPosition(store);
            if (!position) return null;
            const point = toPoint(position);
            const focused = topIds.has(store.id);
            return (
              <Marker key={store.id} point={point} name={store.name} className={focused ? styles.labelFocused : styles.labelDim} showDot={focused} />
            );
          })}
          {base && <Marker point={base} name={ownStore.name} className={styles.labelOwn} showDot dotClass={styles.dotOwn} />}
        </div>
        <div className={styles.mapCap}>점선은 연계 방문 관계예요 · 실제 도보 경로가 아니에요</div>
      </div>

      <div className={styles.notice}>같은 날 연달아 방문 완료가 확인된 경우만 집계해요.</div>

      <div className={styles.tabs} role="tablist" aria-label="손님 방향">
        {TABS.map((item) => (
          <button
            key={item.key}
            type="button"
            role="tab"
            aria-selected={item.key === tab}
            className={item.key === tab ? `${styles.tab} ${styles.tabOn}` : styles.tab}
            onClick={() => setTab(item.key)}
          >
            {item.label}
          </button>
        ))}
      </div>

      <h2 className={styles.sectionTitle}>{current.title}</h2>
      <p className={styles.cap}>{current.note} 5명 미만인 가게는 숫자를 보여주지 않아요.</p>

      {!loaded && <p className={styles.cap}>손님 흐름을 불러오는 중이에요…</p>}
      {loaded?.error && (
        <p className={styles.cap} role="alert">
          {loaded.error instanceof ApiError && loaded.error.status === 403 ? '가입이 승인된 사장님만 볼 수 있어요.' : '손님 흐름을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.'}
        </p>
      )}
      {loaded?.flows && items.length === 0 && <p className={styles.cap}>아직 이어진 방문 기록이 없어요.</p>}

      {items.map((item) => {
        const rank = top.findIndex((topItem) => topItem.storeId === item.storeId);
        return (
          <div key={item.storeId} className={`${styles.card} ${styles.row}`}>
            <span className={rank >= 0 ? styles.rank : `${styles.rank} ${styles.rankNone}`}>{rank >= 0 ? rank + 1 : '·'}</span>
            <span className={styles.rowName}>{item.storeName}</span>
            <b className={item.moves.belowMinimum ? `${styles.num} ${styles.hidden}` : styles.num}>{countText(item.moves)}</b>
          </div>
        );
      })}
    </main>
  );
}

/** 지도 위 가게 점 · 이름표(목업: 이름표는 점 아래 18px) */
function Marker({ point, name, className, showDot, dotClass }) {
  const left = `${(point.x / MAP_W) * 100}%`;
  return (
    <>
      {showDot && <span className={dotClass ? `${styles.dot} ${dotClass}` : styles.dot} style={{ left, top: `${(point.y / MAP_H) * 100}%` }} aria-hidden="true" />}
      <span className={`${styles.label} ${className}`} style={{ left, top: `${((point.y + 18) / MAP_H) * 100}%` }}>
        {name}
      </span>
    </>
  );
}

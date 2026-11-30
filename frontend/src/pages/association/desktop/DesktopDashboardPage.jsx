import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { getSuccessMetrics, getVisitFlows } from '@/api/analytics.js';
import { getAssociationExtraMetrics } from '@/api/extraMetrics.js';
import { getStorePerformance } from '@/api/storePerformance.js';
import Button from '@/components/Button/Button.jsx';
import { neighborhoodPosition } from '@/map/neighborhoodMap.js';
import { useStores } from '@/map/useStores.js';
import flow from '@/pages/association/flow/VisitFlowPage.module.css';
import neighborhoodPhoto from '@/pages/customer/home/assets/neighborhood.webp';
import { formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from './DesktopDashboardPage.module.css';

const BELOW_MINIMUM = '5명 미만';
const MAP_W = 330; // A-03과 같은 동네 그림 비율(330 × 163.1)
const MAP_H = 163.1;

/** 0.3333 → '33.3%' */
const formatRate = (rate) => `${Math.round(rate * 1000) / 10}%`;
const count = (value, unit) => `${Number(value).toLocaleString('ko-KR')}${unit}`;

/**
 * A-06 데스크톱 대시보드(B23, 여유). 기준: 07-screens A-06, FR-ANL-03 · 04 · 05 · 06 · 08 · 09.
 * 1440px 한 화면에 A-01 지표(수락률 · 재방문율 · 확인된 연계 방문 · 쿠폰 현황), 15곳 연계 방문 흐름(선 굵기 = 확인된 연계 방문 수)과
 * 인기 연결 TOP 3, 15곳 가게 성과 표를 모은다. 데이터는 C18 · C20 · C21 · C19 그대로이고, 5명 미만 묶음은 '5명 미만'.
 * 하단 탭 레이아웃(최대 폭 1120px) 밖의 전용 주소다. 진입은 A-01 대시보드의 링크(배치는 B가 정함). 좁은 화면에서는 세로로 쌓인다.
 */
export default function DesktopDashboardPage() {
  const { stores } = useStores();
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  const state = result.key === reloadCount ? result : { status: 'loading', data: null, error: null };

  useEffect(() => {
    let active = true;
    Promise.all([getSuccessMetrics(), getVisitFlows(), getAssociationExtraMetrics(), getStorePerformance()])
      .then(([success, flows, extra, performance]) => {
        if (active) setResult({ key: reloadCount, status: 'ready', data: { success, flows, extra, performance }, error: null });
      })
      .catch((error) => {
        if (active) setResult({ key: reloadCount, status: 'error', data: null, error });
      });
    return () => {
      active = false;
    };
  }, [reloadCount]);

  return (
    <div className={styles.page}>
      <header className={styles.header}>
        <div>
          <h1 className={styles.title}>골목 한눈에 보기</h1>
          <p className={styles.lead}>상인회 주요 지표를 넓은 화면 한 장에 모았어요. 5명 미만 묶음은 숫자를 숨겨요.</p>
        </div>
        <nav className={styles.nav} aria-label="데스크톱 대시보드 바로가기">
          <Link to="/association/flow">방문 흐름 자세히 ›</Link>
          <Link to="/association/settlement">공동 기금 · 월 정산 ›</Link>
          <Link to="/association">대시보드(앱 화면) ›</Link>
        </nav>
      </header>

      {state.status === 'loading' && <p role="status">지표를 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.panel} role="alert">
          <p>지표를 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}
      {state.status === 'ready' && (
        <>
          <Kpis success={state.data.success} extra={state.data.extra} />
          <div className={styles.columns}>
            <FlowPanel stores={stores} flows={state.data.flows} />
            <PerformanceTable performance={state.data.performance} />
          </div>
        </>
      )}
    </div>
  );
}

/** A-01 지표 네 칸: 수락률(C18) · 권역 재방문율(C18) · 확인된 연계 방문(C21) · 쿠폰 현황(C21) */
function Kpis({ success, extra }) {
  const { acceptance, revisit } = success;
  const region = revisit.region;
  const storeCoupons = extra.storeCoupons;
  const associationCoupons = extra.associationCoupons;
  return (
    <section className={styles.kpis} aria-label="주요 지표">
      <article className={styles.kpi}>
        <h2 className={styles.kpiLabel}>코스 제안 수락률</h2>
        <p className={styles.kpiValue}>{acceptance.rate == null ? '—' : formatRate(acceptance.rate)}</p>
        <p className={styles.kpiNote}>
          {acceptance.rate == null ? '아직 표시된 정식 코스 제안이 없어요' : `소개 확정 ${count(acceptance.acceptedProposals, '')} / 표시된 제안 ${count(acceptance.shownProposals, '')}건`}
        </p>
      </article>
      <article className={styles.kpi}>
        <h2 className={styles.kpiLabel}>재방문율({revisit.revisitDays}일, 골목 전체)</h2>
        <p className={styles.kpiValue}>{region.belowMinimum ? BELOW_MINIMUM : region.rate == null ? '—' : formatRate(region.rate)}</p>
        <p className={styles.kpiNote}>
          {region.belowMinimum || region.rate == null ? '방문 손님이 적어 숫자를 숨기거나 아직 없어요' : `다시 온 손님 ${count(region.revisitedCustomers, '')} / ${count(region.customers, '명')}`}
        </p>
      </article>
      <article className={styles.kpi}>
        <h2 className={styles.kpiLabel}>확인된 연계 방문</h2>
        <p className={styles.kpiValue}>{extra.confirmedMoves.belowMinimum ? BELOW_MINIMUM : count(extra.confirmedMoves.count, '건')}</p>
        <p className={styles.kpiNote}>같은 손님이 같은 날 연달아 방문 처리된 두 가게</p>
      </article>
      <article className={styles.kpi}>
        <h2 className={styles.kpiLabel}>쿠폰 현황</h2>
        <p className={styles.kpiValue}>{storeCoupons.belowMinimum ? BELOW_MINIMUM : `${count(storeCoupons.downloads, '장')} 받음`}</p>
        <p className={styles.kpiNote}>
          {storeCoupons.belowMinimum
            ? '가게 쿠폰'
            : `가게 쿠폰 사용 완료 ${count(storeCoupons.used, '장')} · 적용률 ${storeCoupons.applyRate == null ? '—' : formatRate(storeCoupons.applyRate)}`}
          {associationCoupons &&
            ` · 상인회 쿠폰 ${associationCoupons.belowMinimum ? BELOW_MINIMUM : `${count(associationCoupons.downloads, '장')} 받음 · 사용 ${count(associationCoupons.used, '장')}`}`}
        </p>
      </article>
    </section>
  );
}

/** 두 가게 사이 선 하나(두 방향을 합친 확인된 연계 방문 수로 굵기). 5명 미만 연결은 숫자를 모르므로 가장 얇은 점선 */
function pairLines(links, positions) {
  const pairs = new Map();
  for (const link of links) {
    const group = link.moves;
    if (!group.belowMinimum && !group.count) continue;
    const key = [link.fromStoreId, link.toStoreId].sort().join('|');
    const prev = pairs.get(key) ?? { a: link.fromStoreId, b: link.toStoreId, count: 0, hidden: false };
    pairs.set(key, { ...prev, count: prev.count + (group.count ?? 0), hidden: prev.hidden || group.belowMinimum });
  }
  const list = [...pairs.values()].filter((pair) => positions.has(pair.a) && positions.has(pair.b));
  const max = Math.max(1, ...list.map((pair) => pair.count));
  return list.map((pair) => ({ ...pair, width: pair.count ? 1.6 + (3.4 * pair.count) / max : 1.2 }));
}

/** 15곳 연계 방문 흐름(C20 links, 선 굵기 = 확인된 연계 방문 수)과 인기 연결 TOP 3(C20 top) */
function FlowPanel({ stores, flows }) {
  const positions = new Map(
    stores
      .map((store) => [store.id, neighborhoodPosition(store)])
      .filter(([, position]) => position)
      .map(([id, [u, v]]) => [id, [u * MAP_W, v * MAP_H]]),
  );
  const lines = pairLines(flows.links ?? [], positions);
  const storeName = (id) => stores.find((store) => store.id === id)?.name ?? '가게';
  const top = flows.top ?? [];

  return (
    <section className={styles.panel} aria-labelledby="desk-flow">
      <h2 id="desk-flow" className={styles.panelTitle}>
        {stores.length}곳 연계 방문 흐름
      </h2>
      <div className={flow.map}>
        <img src={neighborhoodPhoto} alt={`${stores.length}개 가게 확인된 연계 방문 지도`} className={flow.mapImage} />
        <div className={flow.mapVeil} aria-hidden="true" />
        <svg className={flow.mapLines} viewBox={`0 0 ${MAP_W} ${MAP_H}`} preserveAspectRatio="none" aria-hidden="true">
          {lines.map((pair) => {
            const [x1, y1] = positions.get(pair.a);
            const [x2, y2] = positions.get(pair.b);
            return <line key={`${pair.a}|${pair.b}`} x1={x1} y1={y1} x2={x2} y2={y2} strokeWidth={pair.width} className={pair.count ? flow.flowLine : flow.hiddenLine} />;
          })}
        </svg>
        {stores.map((store) => {
          const [x, y] = positions.get(store.id) ?? [];
          if (x === undefined) return null;
          const style = { left: `${(x / MAP_W) * 100}%`, top: `${(y / MAP_H) * 100}%` };
          return (
            <span key={store.id}>
              <span className={flow.dot} style={style} aria-hidden="true" />
              <span className={flow.label} style={style}>
                {store.name}
              </span>
            </span>
          );
        })}
      </div>
      <p className={styles.note}>선 굵기 = 확인된 연계 방문 수(두 방향 합). 5명 미만 연결은 가장 얇은 점선으로만 보여요.</p>

      <h3 className={styles.subTitle}>인기 연결 TOP 3</h3>
      {top.length === 0 ? (
        <p className={styles.note}>아직 5명 이상이 이어서 방문한 연결이 없어요.</p>
      ) : (
        <ol className={styles.topList} aria-label="인기 연결(이동 많은 순)">
          {top.map((link) => (
            <li key={`${link.fromStoreId}-${link.toStoreId}`}>
              <span>
                {storeName(link.fromStoreId)} → {storeName(link.toStoreId)}
              </span>
              <strong>{count(link.moves.count, '회')}</strong>
            </li>
          ))}
        </ol>
      )}
    </section>
  );
}

/** 15곳 가게 성과 표(C19): 예약 · 보낸 손님 · 받은 손님 · 낸 소개 수수료. 칸마다 5명 미만은 '5명 미만' */
function PerformanceTable({ performance }) {
  return (
    <section className={styles.panel} aria-labelledby="desk-performance">
      <h2 id="desk-performance" className={styles.panelTitle}>
        가게 성과
      </h2>
      <div className={styles.tableWrap}>
        <table className={styles.table}>
          <caption className={styles.note}>전체 기간 · 가게 이름 순. 상대 가게는 보이지 않아요.</caption>
          <thead>
            <tr>
              <th scope="col">가게</th>
              <th scope="col">예약</th>
              <th scope="col">보낸 손님</th>
              <th scope="col">받은 손님</th>
              <th scope="col">낸 소개 수수료</th>
            </tr>
          </thead>
          <tbody>
            {performance.stores.map((store) => (
              <tr key={store.storeId}>
                <th scope="row">{store.storeName}</th>
                <td>{store.reservations.belowMinimum ? BELOW_MINIMUM : count(store.reservations.total, '건')}</td>
                <td>{store.referral.sent.belowMinimum ? BELOW_MINIMUM : count(store.referral.sent.count, '명')}</td>
                <td>{store.referral.received.belowMinimum ? BELOW_MINIMUM : count(store.referral.received.count, '명')}</td>
                <td>{store.referral.received.belowMinimum ? BELOW_MINIMUM : formatWon(store.referral.received.feePaid)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <Link to="/association/stores">가게 성과 비교 자세히 ›</Link>
    </section>
  );
}

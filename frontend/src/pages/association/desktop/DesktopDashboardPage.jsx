import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { getSuccessMetrics, getVisitFlows } from '@/api/analytics.js';
import { getAssociationExtraMetrics } from '@/api/extraMetrics.js';
import { getStorePerformance } from '@/api/storePerformance.js';
import Button from '@/components/Button/Button.jsx';
import { useStores } from '@/map/useStores.js';
import FlowMap from '@/pages/association/flow/FlowMap.jsx';
import { TOP_LINES } from '@/pages/association/flow/flowLinks.js';
import { Panel, TopLinks } from '@/pages/association/dashboard/DashboardPage.jsx';
import dash from '@/pages/association/dashboard/Dashboard.module.css';
import shared from '@/pages/association/coupons/AssociationCoupons.module.css';
import { formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from './DesktopDashboardPage.module.css';
import ArrowLink from '@/components/ArrowLink/ArrowLink.jsx';

const BELOW_MINIMUM = '5명 미만';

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
  const state = result.key === reloadCount || (result.key != null && result.status === 'ready') ? result : { status: 'loading', data: null, error: null };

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
    <div className={`${styles.page} ${dash.page}`}>
      <header className={styles.header}>
        <div className={shared.intro}>
          <h1 className={shared.title}>골목 한눈에 보기</h1>
          <p className={shared.lead}>상인회 주요 지표를 넓은 화면 한 장에 모았어요. 5명 미만 묶음은 숫자를 숨겨요.</p>
        </div>
        <nav className={styles.nav} aria-label="데스크톱 대시보드 바로가기">
          <ArrowLink to="/association/flow">방문 흐름 자세히</ArrowLink>
          <ArrowLink to="/association/settlement">공동 기금 · 월 정산</ArrowLink>
          <ArrowLink to="/association">대시보드(앱 화면)</ArrowLink>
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
            <div className={styles.flowColumn}>
              <FlowPanel stores={stores} flows={state.data.flows} />
              <div className={styles.topRow}>
                <TopLinks state={{ status: 'ready', data: state.data.flows }} />
              </div>
            </div>
            <PerformanceTable performance={state.data.performance} />
          </div>
        </>
      )}
    </div>
  );
}

/**
 * 지표 띠: 네 숫자를 성격대로 다르게 보여 준다(같은 원 게이지를 반복하지 않는다).
 *  - 확인된 연계 방문: 이 화면의 주인공 숫자(크게, 짙은 바탕)
 *  - 재방문율: '10명 중 몇 명'으로 사람 점 10개
 *  - 코스 제안 수락률: 제안 전체 막대 위에 확정만큼 채운 한 줄 막대(양 끝에 건수)
 *  - 쿠폰: 받음 → 예약 적용 → 사용 완료로 줄어드는 계단
 * 숨긴(5명 미만) · 없는 값은 그림 없이 글로만.
 */
function Kpis({ success, extra }) {
  const { acceptance, revisit } = success;
  const region = revisit.region;
  const regionShown = !region.belowMinimum && region.rate != null;
  const moves = extra.confirmedMoves;
  const coupons = extra.storeCoupons;
  const association = extra.associationCoupons;
  return (
    <section className={styles.band} aria-label="주요 지표">
      <article className={styles.hero}>
        <h2 className={styles.statLabel}>확인된 연계 방문</h2>
        <p className={styles.heroValue}>{moves.belowMinimum ? BELOW_MINIMUM : count(moves.count, '')}<small>{moves.belowMinimum ? '' : '건'}</small></p>
        <p className={styles.heroNote}>같은 손님이 같은 날 연달아 두 가게에서 방문 처리된 횟수예요.</p>
      </article>

      <article className={styles.stat}>
        <h2 className={styles.statLabel}>재방문율 · {revisit.revisitDays}일 · 골목 전체</h2>
        {regionShown ? (
          <>
            <p className={styles.statValue}>{formatRate(region.rate)}</p>
            <People rate={region.rate} />
            <p className={styles.statNote}>
              10명 중 약 {Math.round(region.rate * 10)}명이 다시 왔어요 · {count(region.revisitedCustomers, '')} / {count(region.customers, '명')}
            </p>
          </>
        ) : (
          <p className={styles.statEmpty}>{region.belowMinimum ? `방문 손님이 ${BELOW_MINIMUM}이라 숨겼어요` : '아직 방문 손님이 없어요'}</p>
        )}
      </article>

      <article className={styles.stat}>
        <h2 className={styles.statLabel}>코스 제안 수락률</h2>
        {acceptance.rate == null ? (
          <p className={styles.statEmpty}>아직 표시된 정식 코스 제안이 없어요</p>
        ) : (
          <>
            <p className={styles.statValue}>{formatRate(acceptance.rate)}</p>
            <div className={styles.meter} role="img" aria-label={`표시된 제안 ${acceptance.shownProposals}건 중 소개 확정 ${acceptance.acceptedProposals}건`}>
              <span style={{ width: `${Math.max(1, acceptance.rate * 100)}%` }} />
            </div>
            <p className={styles.meterLegend}>
              <span>확정 {count(acceptance.acceptedProposals, '건')}</span>
              <span>표시된 제안 {count(acceptance.shownProposals, '건')}</span>
            </p>
          </>
        )}
      </article>

      <article className={styles.stat}>
        <h2 className={styles.statLabel}>가게 쿠폰</h2>
        {coupons.belowMinimum || coupons.downloads === 0 ? (
          <p className={styles.statEmpty}>{coupons.belowMinimum ? `받은 손님이 ${BELOW_MINIMUM}이라 숨겼어요` : '아직 받아 간 쿠폰이 없어요'}</p>
        ) : (
          <ol className={styles.steps} aria-label="가게 쿠폰 단계">
            {[
              ['받음', coupons.downloads],
              ['예약 적용', coupons.applied],
              ['사용 완료', coupons.used],
            ].map(([label, value]) => (
              <li key={label} style={{ '--share': (value ?? 0) / coupons.downloads }}>
                <span className={styles.stepLabel}>{label}</span>
                <span className={styles.stepBar} aria-hidden="true" />
                <strong>{count(value ?? 0, '장')}</strong>
              </li>
            ))}
          </ol>
        )}
        {association && (
          <p className={styles.statNote}>
            상인회 쿠폰 {association.belowMinimum ? BELOW_MINIMUM : `${count(association.downloads, '장')} 받음 · ${count(association.used, '장')} 사용`}
          </p>
        )}
      </article>
    </section>
  );
}

/** 사람 점 10개: 비율만큼 채운다(반올림). 숫자가 늘 옆에 있어 점은 보조 */
function People({ rate }) {
  const filled = Math.round(rate * 10);
  return (
    <span className={styles.people} aria-hidden="true">
      {Array.from({ length: 10 }, (_, index) => (
        <span key={index} className={index < filled ? styles.personOn : styles.person} />
      ))}
    </span>
  );
}

/** 15곳 연계 방문 흐름(C20 links, 선 굵기 = 확인된 연계 방문 수). 인기 연결 TOP 3는 대시보드와 같은 순위 카드(TopLinks) */
function FlowPanel({ stores, flows }) {
  const [focus, setFocus] = useState(null); // 지도에서 고른 가게 ID
  const storeName = (id) => stores.find((store) => store.id === id)?.name ?? '가게';
  return (
    <Panel
      id="desk-flow"
      kind="grid"
      title={`${stores.length}곳 연계 방문 흐름`}
      sub="선 굵기 · 숫자 = 확인된 연계 방문 수(두 방향 합)"
      link={<ArrowLink to="/association/flow">방문 흐름 자세히</ArrowLink>}
    >
      <FlowMap stores={stores} links={flows.links ?? []} label={`${stores.length}개 가게 확인된 연계 방문 지도`} focus={focus} onFocus={setFocus} />
      <p className={styles.note}>
        {focus ? `${storeName(focus)}의 연결만 보는 중이에요(이름을 다시 누르면 많은 연결 보기).` : `많은 연결 ${TOP_LINES}개만 그렸어요. 가게 이름을 누르면 그 가게의 연결이 모두 보여요.`}
      </p>
    </Panel>
  );
}

/** 보낸 · 받은 손님 한 칸: 가운데 축에서 왼쪽 = 보낸(올리브), 오른쪽 = 받은(버건디). 숨긴 쪽은 막대 없이 '5명 미만' */
function Balance({ sent, received, scale }) {
  const side = (part, tone) =>
    part.belowMinimum ? (
      <span className={styles.balanceHidden}>{BELOW_MINIMUM}</span>
    ) : (
      <>
        <span className={`${styles.balanceBar} ${tone}`} style={{ '--share': scale > 0 ? (part.count ?? 0) / scale : 0 }} />
        <span className={styles.balanceNum}>{count(part.count ?? 0, '')}</span>
      </>
    );
  return (
    <div className={styles.balance}>
      <div className={styles.balanceSent}>{side(sent, styles.toneSent)}</div>
      <div className={styles.balanceReceived}>{side(received, styles.toneReceived)}</div>
    </div>
  );
}

/**
 * 15곳 가게 성과(C19). 그림은 하나만: 가게마다 '보낸 손님 ↔ 받은 손님' 균형(가운데 축 기준 좌우 막대, 같은 눈금).
 * 예약 · 낸 소개 수수료는 숫자로만 둔다. 예약 많은 순. 칸마다 5명 미만은 '5명 미만'.
 */
function PerformanceTable({ performance }) {
  const stores = [...performance.stores].sort((a, b) => (b.reservations.total ?? -1) - (a.reservations.total ?? -1));
  const shownCounts = stores.flatMap((store) => [store.referral.sent, store.referral.received]).filter((part) => !part.belowMinimum).map((part) => part.count ?? 0);
  const scale = Math.max(1, ...shownCounts);
  return (
    <Panel
      id="desk-performance"
      kind="rank"
      title="가게 성과 · 손님 주고받기"
      sub="전체 기간 · 예약 많은 순. 가운데 선에서 왼쪽은 다른 가게로 보낸 손님, 오른쪽은 받은 손님이에요. 상대 가게는 보이지 않아요."
      link={<ArrowLink to="/association/stores">가게 성과 비교 자세히</ArrowLink>}
    >
      <div className={styles.tableWrap}>
        <table className={styles.table}>
          <thead>
            <tr>
              <th scope="col">가게</th>
              <th scope="col">예약</th>
              <th scope="col" className={styles.balanceHead}>
                <span>
                  <i className={styles.toneSent} aria-hidden="true" />
                  보낸 손님
                </span>
                <span>
                  받은 손님
                  <i className={styles.toneReceived} aria-hidden="true" />
                </span>
              </th>
              <th scope="col">낸 소개 수수료</th>
            </tr>
          </thead>
          <tbody>
            {stores.map((store) => {
              const { sent, received } = store.referral;
              const tip = `${store.storeName}: 보낸 ${sent.belowMinimum ? BELOW_MINIMUM : `${sent.count}명`} · 받은 ${received.belowMinimum ? BELOW_MINIMUM : `${received.count}명`}`;
              return (
                <tr key={store.storeId} title={tip}>
                  <th scope="row">{store.storeName}</th>
                  <td className={store.reservations.belowMinimum ? styles.muted : undefined}>
                    {store.reservations.belowMinimum ? BELOW_MINIMUM : count(store.reservations.total, '건')}
                  </td>
                  <td className={styles.balanceCell} aria-label={tip}>
                    <Balance sent={sent} received={received} scale={scale} />
                  </td>
                  <td className={received.belowMinimum ? styles.muted : undefined}>{received.belowMinimum ? BELOW_MINIMUM : formatWon(received.feePaid)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </Panel>
  );
}

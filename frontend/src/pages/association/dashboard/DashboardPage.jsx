import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { getSuccessMetrics, getVisitFlows } from '@/api/analytics.js';
import { getAssociationExtraMetrics } from '@/api/extraMetrics.js';
import { STORE_CATEGORY_LABELS } from '@/api/stores.js';
import { CANCEL_RATE_REASON_LABELS } from '@/api/storePerformance.js';
import Button from '@/components/Button/Button.jsx';
import { useStores } from '@/map/useStores.js';
import { addMonths, formatMonth, formatRate, formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import dash from './Dashboard.module.css';
import Kpi from './Kpi.jsx';

const BELOW_MINIMUM = '5명 미만';
const CANCEL_REASONS = Object.entries(CANCEL_RATE_REASON_LABELS); // [키, 손님 취소 · 가게 측 취소 · 자동 취소]
const DAY_LABELS = ['', '월', '화', '수', '목', '금', '토', '일'];
const TOP_SLOTS = 5;

const formatCount = (value) => Number(value).toLocaleString('ko-KR');
const categoryLabel = (value) => STORE_CATEGORY_LABELS[value] ?? value;

// 불러오기 키 → 요청. 키에 '#다시 불러온 횟수'를 붙여 같은 요청도 다시 보낸다
const loadSuccess = (key) => {
  const month = key.split('#')[0];
  return getSuccessMetrics(month === 'now' ? undefined : month);
};
const loadFlows = () => getVisitFlows();
const loadExtras = () => getAssociationExtraMetrics();

/** key가 바뀔 때마다 load(key)를 불러 { status, data, error }. 새로 부르는 동안에는 이전 data를 그대로 둔다 */
function useLoad(key, load) {
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  useEffect(() => {
    let active = true;
    load(key)
      .then((data) => {
        if (active) setResult({ key, status: 'ready', data, error: null });
      })
      .catch((error) => {
        if (active) setResult({ key, status: 'error', data: null, error });
      });
    return () => {
      active = false;
    };
  }, [key, load]);
  return result.key === key ? result : { status: 'loading', data: result.data, error: null };
}

/**
 * A-01 대시보드(B16 · B22). 기준: 07-screens A-01, FR-ANL-03 · 05 · 06 · 07 · 08 · 09, CONTRACTS_API.md C18 · C20 · C21.
 * 권역 단위 묶음 숫자만 보여 주고 손님 단위 값은 없다. 방문 손님이 1 ~ 4명인 묶음은 '5명 미만'으로 숨긴다(FR-ANL-05).
 * '수락'(코스 제안 → 소개 확정)과 '이동'(같은 날 연달아 방문)은 다른 기준이라 따로 보여 준다. 취소는 다른 지표와 섞지 않는다(FR-ANL-07).
 * 배치: 맨 위 핵심 숫자 타일 → 패널(넓은 화면 3단, 목록은 한 색 막대 + 숫자) → 맨 아래 접힌 '지표 기준'(계산 기준 설명).
 */
export default function DashboardPage() {
  const [month, setMonth] = useState(null); // 소개 수수료 달. null = 서버 기준 이번 달
  const [reloads, setReloads] = useState({ success: 0, flows: 0, extras: 0 });
  const reload = (part) => setReloads((value) => ({ ...value, [part]: value[part] + 1 }));
  const success = useLoad(`${month ?? 'now'}#${reloads.success}`, loadSuccess);
  const flows = useLoad(`flows#${reloads.flows}`, loadFlows);
  const extras = useLoad(`extras#${reloads.extras}`, loadExtras);

  const metrics = success.data;
  const extra = extras.data;
  return (
    <main className={`${styles.page} ${dash.page}`}>
      <header className={dash.header}>
        <div className={styles.intro}>
          <h1 className={styles.title}>대시보드</h1>
          <p className={styles.lead}>우리 골목 전체의 묶음 숫자예요(전체 기간, 수수료만 월별). 5명 미만 묶음은 숫자를 숨겨요.</p>
        </div>
        {/* A-06 데스크톱 대시보드(B23) 진입 */}
        <Link to="/association/desktop" className={dash.headerLink}>
          넓은 화면으로 한눈에 보기 ›
        </Link>
      </header>

      <LoadError state={success} what="성공 지표" onRetry={() => reload('success')} />
      <LoadError state={extras} what="추가 지표" onRetry={() => reload('extras')} />

      <ul className={dash.kpis} aria-label="핵심 지표">
        {metrics ? (
          <SuccessTiles metrics={metrics} loading={success.status === 'loading'} onMonth={(delta) => setMonth(addMonths(metrics.referralFee.month, delta))} />
        ) : (
          success.status === 'loading' && <li className={dash.kpiLoading}>성공 지표를 불러오고 있어요.</li>
        )}
        {extra && <ExtraTiles extra={extra} />}
      </ul>

      <div className={dash.board}>
        {metrics && <StoreRevisit revisit={metrics.revisit} />}
        <TopLinks state={flows} onRetry={() => reload('flows')} />
        {extra && <CategoryMoves moves={extra.categoryMoves} />}
        {metrics?.cancellation && <CancelReasons group={metrics.cancellation} />}
        {extra && <Hourly cells={extra.hourlyReservations} />}
        {extra && <Activity funnel={extra.funnel} />}
        {extra && <Coupons store={extra.storeCoupons} association={extra.associationCoupons} />}
      </div>

      <Criteria revisitDays={metrics?.revisit.revisitDays} />
    </main>
  );
}

function LoadError({ state, what, onRetry }) {
  if (state.status !== 'error') return null;
  return (
    <section className={styles.card} role="alert">
      <p>
        {what}를 불러오지 못했어요. {state.error?.message}
      </p>
      <Button variant="secondary" onClick={onRetry}>
        다시 불러오기
      </Button>
    </section>
  );
}

/** C18 핵심 숫자: 수락률 · 재방문율(골목 전체) · 그 달 소개 수수료 · 취소율 */
function SuccessTiles({ metrics, loading, onMonth }) {
  const { acceptance, revisit, referralFee, cancellation } = metrics;
  const region = revisit.region;
  const regionShown = !region.belowMinimum && region.rate != null;
  const cancelShown = cancellation && !cancellation.belowMinimum && cancellation.cancelRate != null;
  return (
    <>
      <Kpi
        label="코스 제안 수락률"
        value={acceptance.rate == null ? null : formatRate(acceptance.rate)}
        empty="아직 없음"
        note={acceptance.rate == null ? '표시된 제안이 없어요' : `확정 ${formatCount(acceptance.acceptedProposals)} / 제안 ${formatCount(acceptance.shownProposals)}건`}
      />
      <Kpi
        label={`재방문율(${revisit.revisitDays}일)`}
        value={regionShown ? formatRate(region.rate) : null}
        empty={region.belowMinimum ? BELOW_MINIMUM : '아직 없음'}
        note={regionShown ? `다시 온 손님 ${formatCount(region.revisitedCustomers)} / ${formatCount(region.customers)}명` : '골목 전체 기준'}
      />
      <Kpi
        label="소개 수수료"
        head={
          <span className={dash.month}>
            <button type="button" className={dash.monthButton} onClick={() => onMonth(-1)} disabled={loading} aria-label="이전 달">
              ‹
            </button>
            <button type="button" className={dash.monthButton} onClick={() => onMonth(1)} disabled={loading} aria-label="다음 달">
              ›
            </button>
          </span>
        }
        value={formatWon(referralFee.amount)}
        note={
          <>
            {formatMonth(referralFee.month)} · <Link to="/association/settlement">월 정산 ›</Link>
          </>
        }
      />
      {cancellation && (
        <Kpi
          label="취소율"
          value={cancelShown ? formatRate(cancellation.cancelRate) : null}
          empty={cancellation.belowMinimum ? BELOW_MINIMUM : '아직 없음'}
          note={cancelShown ? `${formatCount(cancellation.canceled)} / ${formatCount((cancellation.visited ?? 0) + (cancellation.canceled ?? 0))}건 취소` : '끝난 예약 기준'}
        />
      )}
    </>
  );
}

/** C21 핵심 숫자: 확인된 연계 방문 · 추천 후 예약 전환율 */
function ExtraTiles({ extra }) {
  const { confirmedMoves, recommendationConversion: conversion } = extra;
  return (
    <>
      <Kpi
        label="확인된 연계 방문"
        value={confirmedMoves.belowMinimum ? null : `${formatCount(confirmedMoves.count)}건`}
        empty={BELOW_MINIMUM}
        note="같은 날 연달아 방문 처리"
      />
      <Kpi
        label="추천 후 예약 전환율"
        value={conversion.rate == null ? null : formatRate(conversion.rate)}
        empty="아직 없음"
        note={conversion.rate == null ? '추천 노출이 없어요' : `${formatCount(conversion.convertedPairs)} / ${formatCount(conversion.exposedPairs)}`}
      />
    </>
  );
}

/** 패널: 카드 안에 작은 제목 · 한 줄 설명 · 본문 · 아래 링크 */
function Panel({ id, title, sub, link, children }) {
  return (
    <section className={dash.panel} aria-labelledby={id}>
      <div className={dash.panelHead}>
        <h2 id={id} className={dash.panelTitle}>
          {title}
        </h2>
        {sub && <p className={dash.panelSub}>{sub}</p>}
      </div>
      {children}
      {link}
    </section>
  );
}

/**
 * 한 색 가로 막대 목록. items: { key, label, share(0 ~ 1, 막대 길이), text, sub, hidden }.
 * 숨긴 값(hidden)은 막대 없이 글자만 흐리게. 막대 옆에 숫자를 같이 두어 색만으로 읽지 않게 한다.
 */
function Bars({ label, items }) {
  return (
    <ul className={dash.bars} aria-label={label}>
      {items.map((item, index) => (
        <li key={item.key} className={dash.bar}>
          <span className={dash.barName}>{item.label}</span>
          <span className={dash.barTrack} aria-hidden="true">
            {!item.hidden && <span className={dash.barFill} style={{ '--share': item.share, '--order': index }} />}
          </span>
          <span className={item.hidden ? `${dash.barValue} ${dash.hidden}` : dash.barValue}>
            {item.text}
            {item.sub && <small> {item.sub}</small>}
          </span>
        </li>
      ))}
    </ul>
  );
}

/** 막대 전체 길이: 가장 큰 값을 step 단위로 올린 값(0이면 step) */
const scaleOf = (values, step) => Math.max(step, Math.ceil(Math.max(0, ...values) / step) * step);

/** 가게별 재방문율(C18 revisit.stores): 높은 순, 숨긴 · 방문 없는 가게는 끝에 */
function StoreRevisit({ revisit }) {
  const shown = (store) => !store.revisit.belowMinimum && store.revisit.rate != null;
  const stores = [...revisit.stores].sort((a, b) => (shown(b) ? b.revisit.rate : -1) - (shown(a) ? a.revisit.rate : -1));
  const scale = scaleOf(stores.filter(shown).map((store) => store.revisit.rate), 0.1);
  return (
    <Panel id="dash-revisit" title={`가게별 재방문율(${revisit.revisitDays}일)`} sub={`높은 순 · 막대 끝 = ${formatRate(scale)}`}>
      {stores.length === 0 ? (
        <p className={dash.empty}>아직 참여 가게가 없어요.</p>
      ) : (
        <Bars
          label="가게별 재방문율(높은 순)"
          items={stores.map((store) => ({
            key: store.storeId,
            label: store.storeName,
            share: shown(store) ? store.revisit.rate / scale : 0,
            text: shown(store) ? formatRate(store.revisit.rate) : store.revisit.belowMinimum ? BELOW_MINIMUM : '방문 없음',
            sub: shown(store) ? `${store.revisit.revisitedCustomers}/${store.revisit.customers}명` : null,
            hidden: !shown(store),
          }))}
        />
      )}
    </Panel>
  );
}

/** 인기 연결 TOP 3(C20 top): 숨기지 않은 연결 중 같은 날 연달아 방문한 횟수가 많은 순 */
function TopLinks({ state, onRetry }) {
  const { stores } = useStores();
  const storeName = (id) => stores.find((store) => store.id === id)?.name ?? '가게';
  const top = state.data?.top ?? [];
  return (
    <Panel id="dash-top" title="인기 연결 TOP 3" sub="같은 날 연달아 방문한 횟수" link={<Link to="/association/flow">방문 흐름 보기 ›</Link>}>
      {state.status === 'error' ? (
        <div role="alert" className={dash.empty}>
          <p>인기 연결을 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={onRetry}>
            다시 불러오기
          </Button>
        </div>
      ) : !state.data ? (
        <p role="status" className={dash.empty}>
          인기 연결을 불러오고 있어요.
        </p>
      ) : top.length === 0 ? (
        <p className={dash.empty}>아직 5명 이상이 이어서 방문한 연결이 없어요.</p>
      ) : (
        <ol className={dash.rank} aria-label="인기 연결(이동 많은 순)">
          {top.map((link) => (
            <li key={`${link.fromStoreId}-${link.toStoreId}`}>
              <span>
                {storeName(link.fromStoreId)} → {storeName(link.toStoreId)}
              </span>
              <span className={dash.rankCount}>{formatCount(link.moves.count)}회</span>
            </li>
          ))}
        </ol>
      )}
    </Panel>
  );
}

/** 업종별 이동 비율(C21 categoryMoves): 숨기지 않은 연결 중 많은 순 위에서 5개 */
function CategoryMoves({ moves }) {
  const shown = moves.filter((move) => !move.belowMinimum).sort((a, b) => b.moves - a.moves);
  const top = shown.slice(0, TOP_SLOTS);
  const rest = moves.length - top.length;
  const scale = scaleOf(top.map((move) => move.ratio), 0.1);
  return (
    <Panel id="dash-category" title="업종별 이동" sub={`연계 방문 중 비율 · 막대 끝 = ${formatRate(scale)}`}>
      {moves.length === 0 ? (
        <p className={dash.empty}>아직 업종 사이 이동이 없어요.</p>
      ) : top.length === 0 ? (
        <p className={dash.empty}>업종별 이동은 모두 {BELOW_MINIMUM}이라 숫자를 숨겼어요.</p>
      ) : (
        <>
          <Bars
            label="업종별 이동 비율(많은 순)"
            items={top.map((move) => ({
              key: `${move.fromCategory}-${move.toCategory}`,
              label: `${categoryLabel(move.fromCategory)} → ${categoryLabel(move.toCategory)}`,
              share: move.ratio / scale,
              text: formatRate(move.ratio),
              sub: `${formatCount(move.moves)}건`,
            }))}
          />
          {rest > 0 && <p className={dash.footnote}>그 밖의 연결 {rest}개는 적거나 {BELOW_MINIMUM}이라 줄였어요.</p>}
        </>
      )}
    </Panel>
  );
}

/** 취소 사유별(C18 cancellation): 비율의 분모는 끝난 예약(방문 + 취소) */
function CancelReasons({ group }) {
  const rates = CANCEL_REASONS.map(([key]) => group.cancelRateByReason?.[key] ?? 0);
  const scale = scaleOf(rates, 0.05);
  return (
    <Panel id="dash-cancel" title="취소 사유별" sub={`끝난 예약 중 비율 · 막대 끝 = ${formatRate(scale)}`} link={<Link to="/association/stores">가게별 취소율 보기 ›</Link>}>
      {group.belowMinimum ? (
        <p className={dash.empty}>예약한 손님이 {BELOW_MINIMUM}이라 숫자를 숨겼어요.</p>
      ) : group.cancelRate == null ? (
        <p className={dash.empty}>아직 끝난 예약(방문 · 취소)이 없어요.</p>
      ) : (
        <Bars
          label="취소 사유별 비율"
          items={CANCEL_REASONS.map(([key, label], index) => ({
            key,
            label,
            share: rates[index] / scale,
            text: formatRate(rates[index]),
            sub: `${formatCount(group.canceledByReason?.[key] ?? 0)}건`,
          }))}
        />
      )}
    </Panel>
  );
}

/** 예약 많은 시간대(C21 hourlyReservations, 취소 제외): 숨기지 않은 칸 중 많은 순 위에서 5개 */
function Hourly({ cells }) {
  const shown = cells.filter((cell) => !cell.belowMinimum).sort((a, b) => b.reservations - a.reservations || a.dayOfWeek - b.dayOfWeek || a.hour - b.hour);
  const top = shown.slice(0, TOP_SLOTS);
  const hidden = cells.length - shown.length;
  const max = Math.max(1, ...top.map((cell) => cell.reservations));
  return (
    <Panel id="dash-hourly" title="예약 많은 시간대" sub="요일 · 시작 시각, 취소 제외">
      {top.length === 0 ? (
        <p className={dash.empty}>{hidden > 0 ? `모든 칸이 ${BELOW_MINIMUM}이라 숫자를 숨겼어요.` : '아직 예약이 없어요.'}</p>
      ) : (
        <>
          <Bars
            label="예약이 많은 시간대"
            items={top.map((cell) => ({
              key: `${cell.dayOfWeek}-${cell.hour}`,
              label: `${DAY_LABELS[cell.dayOfWeek]}요일 ${cell.hour}시`,
              share: cell.reservations / max,
              text: `${formatCount(cell.reservations)}건`,
            }))}
          />
          {hidden > 0 && <p className={dash.footnote}>{BELOW_MINIMUM}인 칸 {hidden}개는 숨겼어요.</p>}
        </>
      )}
    </Panel>
  );
}

/** 활동 수(C21 funnel): 서로 다른 기록에서 따로 센 숫자라 한 단계로 잇지 않는다 */
function Activity({ funnel }) {
  const items = [
    ['가게 클릭', `${formatCount(funnel.clicks)}회`],
    ['추천 노출', `${formatCount(funnel.exposures)}회`],
    ['예약', `${formatCount(funnel.reservations)}건`],
    ['방문', `${formatCount(funnel.visits)}건`],
  ];
  return (
    <Panel id="dash-activity" title="활동 수" sub="서로 다른 기록이라 단계로 이어지지 않아요">
      <MiniStats items={items} />
    </Panel>
  );
}

/** 쿠폰(C21 storeCoupons · associationCoupons): 받은 장수 기준 */
function Coupons({ store, association }) {
  return (
    <Panel id="dash-coupons" title="쿠폰" sub="받은 장수 기준 · 가게 사이 이동을 대신하지 않아요">
      <CouponBlock title="가게 쿠폰(골목 전체)" metrics={store} />
      {association && <CouponBlock title="상인회 쿠폰" metrics={association} />}
    </Panel>
  );
}

function CouponBlock({ title, metrics }) {
  return (
    <div className={dash.block}>
      <h3 className={dash.blockTitle}>{title}</h3>
      {metrics.belowMinimum ? (
        <p className={dash.empty}>쿠폰을 받은 손님이 {BELOW_MINIMUM}이라 숫자를 숨겼어요.</p>
      ) : metrics.downloads === 0 ? (
        <p className={dash.empty}>아직 받아 간 쿠폰이 없어요.</p>
      ) : (
        <MiniStats
          items={[
            ['받은 쿠폰', `${formatCount(metrics.downloads)}장`],
            ['사용 완료', `${formatCount(metrics.used)}장`],
            ['예약 적용률', formatRate(metrics.applyRate), `${formatCount(metrics.applied)}장`],
            ['적용 예약 방문 완료율', formatRate(metrics.visitCompletionRate), `${formatCount(metrics.appliedVisited)}건`],
            ['만료율', formatRate(metrics.expireRate), `${formatCount(metrics.expired)}장`],
          ]}
        />
      )}
    </div>
  );
}

/** 작은 숫자 칸 묶음: [이름, 값, 보조] */
function MiniStats({ items }) {
  return (
    <dl className={dash.mini}>
      {items.map(([label, value, sub]) => (
        <div key={label}>
          <dt>{label}</dt>
          <dd>
            {value}
            {sub && <small> {sub}</small>}
          </dd>
        </div>
      ))}
    </dl>
  );
}

/** 계산 기준(전에는 카드마다 길게 붙어 있던 설명). 기본은 접어 둔다 */
function Criteria({ revisitDays }) {
  return (
    <details className={dash.criteria}>
      <summary>지표 기준 보기</summary>
      <ul>
        <li>코스 제안 수락률: 예약 뒤 보여 준 '다음 코스' 제안 중 그 코스 예약이 방문 처리돼 소개가 확정된 비율이에요. 지도 추천 · 오늘의 코스는 세지 않아요.</li>
        <li>
          재방문율: 방문 처리된 손님 중 {revisitDays ?? 60}일 안에 다른 날 다시 방문한 손님의 비율이에요. 골목 전체는 어느 가게든, 가게별은 그 가게만 세요.
        </li>
        <li>소개 수수료: 그 달 방문 처리된 소개의 수수료 합계예요(금액 정정 포함, 월 정산과 같은 기준). 확정 여부와 관계없어요.</li>
        <li>취소율 = 취소 ÷ (방문 + 취소)라서 아직 신청 · 확정 중인 예약은 넣지 않아요. 취소는 다른 지표에 들지 않아요.</li>
        <li>연계 방문 · 인기 연결: 같은 손님이 같은 날 두 가게를 연달아 방문 처리된 횟수예요. 코스 제안 수락과는 다른 기준이에요.</li>
        <li>활동 수: 클릭 · 노출 · 예약 · 방문은 서로 다른 기록에서 따로 센 숫자라 한 줄로 이어지는 단계가 아니에요.</li>
        <li>추천 후 예약 전환율: 추천 카드를 본 사람 중 추천받은 가게에 예약을 신청한 비율이에요.</li>
        <li>쿠폰: 받은 장수로 세서 여러 번 눌러도 늘지 않고, 가게 사이 이동을 대신 보여 주는 숫자가 아니에요.</li>
        <li>수수료를 뺀 모든 숫자는 전체 기간이에요. 손님이 1 ~ 4명인 묶음은 '{BELOW_MINIMUM}'으로 숨겨요.</li>
      </ul>
    </details>
  );
}

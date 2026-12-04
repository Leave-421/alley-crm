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
import Kpi, { KpiMeter, KpiPeople } from './Kpi.jsx';
import Chevron from '@/components/Chevron/Chevron.jsx';
import ArrowLink from '@/components/ArrowLink/ArrowLink.jsx';

const BELOW_MINIMUM = '5명 미만';
const CANCEL_REASONS = Object.entries(CANCEL_RATE_REASON_LABELS); // [키, 손님 취소 · 가게 측 취소 · 자동 취소]
const DAY_LABELS = ['', '월', '화', '수', '목', '금', '토', '일'];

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
  const [result, setResult] = useState({
    key: null,
    status: 'ready',
    data: null,
    error: null,
  });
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
        <ArrowLink to="/association/desktop">넓은 화면으로 한눈에 보기</ArrowLink>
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
        {/* 큼직한 그래프(시간대 히트맵 · 취소 도넛 · 업종 이동 표 · 쿠폰 · 활동 막대)를 위로, 순위 목록은 아래로. 폰도 이 순서 */}
        {extra && <Hourly cells={extra.hourlyReservations} />}
        {metrics?.cancellation && <CancelReasons group={metrics.cancellation} />}
        {extra && <CategoryMoves moves={extra.categoryMoves} />}
        {extra && <Coupons store={extra.storeCoupons} association={extra.associationCoupons} />}
        {extra && <Activity funnel={extra.funnel} />}
        {metrics && <StoreRevisit revisit={metrics.revisit} />}
        <TopLinks state={flows} onRetry={() => reload('flows')} />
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
        visual={acceptance.rate != null && <KpiMeter rate={acceptance.rate} label={`제안 ${acceptance.shownProposals}건 중 확정 ${acceptance.acceptedProposals}건`} />}
        note={acceptance.rate == null ? '표시된 제안이 없어요' : `확정 ${formatCount(acceptance.acceptedProposals)} / 제안 ${formatCount(acceptance.shownProposals)}건`}
      />
      <Kpi
        label={`재방문율(${revisit.revisitDays}일)`}
        value={regionShown ? formatRate(region.rate) : null}
        empty={region.belowMinimum ? BELOW_MINIMUM : '아직 없음'}
        visual={regionShown && <KpiPeople rate={region.rate} />}
        note={regionShown ? `다시 온 손님 ${formatCount(region.revisitedCustomers)} / ${formatCount(region.customers)}명` : '골목 전체 기준'}
      />
      <Kpi
        label="소개 수수료"
        accent="hero"
        head={
          <span className={dash.month}>
            <button type="button" className={dash.monthButton} onClick={() => onMonth(-1)} disabled={loading} aria-label="이전 달">
              <Chevron direction="left" />
            </button>
            <button type="button" className={dash.monthButton} onClick={() => onMonth(1)} disabled={loading} aria-label="다음 달">
              <Chevron direction="right" />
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
          accent="alert"
          empty={cancellation.belowMinimum ? BELOW_MINIMUM : '아직 없음'}
          note={
            cancelShown
              ? `100건 중 약 ${Math.round(cancellation.cancelRate * 100)}건 취소`
              : '끝난 예약 기준'
          }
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
      <Kpi label="확인된 연계 방문" accent="count" value={confirmedMoves.belowMinimum ? null : `${formatCount(confirmedMoves.count)}건`} empty={BELOW_MINIMUM} note="같은 날 연달아 방문 처리" />
      <Kpi
        label="추천 후 예약 전환율"
        value={conversion.rate == null ? null : formatRate(conversion.rate)}
        empty="아직 없음"
        note={
          conversion.rate == null
            ? '추천 노출이 없어요'
            : conversion.rate > 0
              ? `추천 약 ${Math.round(1 / conversion.rate)}번에 1번 예약`
              : `아직 예약으로 이어진 추천이 없어요 · 노출 ${formatCount(conversion.exposedPairs)}`
        }
      />
    </>
  );
}

/** 패널: 카드 안에 작은 제목 · 한 줄 설명 · 본문 · 아래 링크. kind는 패널 성격(순위 · 표 · 비율 · 수)으로 머리 왼쪽 색 띠와 표시가 달라진다 */
const PANEL_KINDS = Object.freeze({
  rank: '순위',
  grid: '분포',
  share: '비율',
  count: '수',
});
export function Panel({ id, kind = 'rank', area, title, sub, link, children }) {
  return (
    <section className={`${dash.panel} ${dash[`panel_${kind}`] ?? ''} ${dash[`area_${area}`] ?? ''}`} aria-labelledby={id}>
      <div className={dash.panelHead}>
        <span className={dash.panelKind}>{PANEL_KINDS[kind]}</span>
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
          <span className={dash.barRank}>{item.hidden ? '' : index + 1}</span>
          <span className={dash.barName}>{item.label}</span>
          <span className={dash.barTrack} aria-hidden="true">
            {!item.hidden && <span className={item.muted ? `${dash.barFill} ${dash.barFillMuted}` : dash.barFill} style={{ '--share': item.share, '--order': index }} />}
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
  const scale = scaleOf(
    stores.filter(shown).map((store) => store.revisit.rate),
    0.1,
  );
  const [open, setOpen] = useState(false); // 폰에서만 위 5곳 뒤를 접는다(CSS)
  return (
    <Panel id="dash-revisit" kind="rank" area="revisit" title={`가게별 재방문율(${revisit.revisitDays}일)`} sub={`높은 순 · 위 3곳 강조 · 막대 끝 = ${formatRate(scale)}`}>
      {stores.length === 0 ? (
        <p className={dash.empty}>아직 참여 가게가 없어요.</p>
      ) : (
        <div className={open ? dash.fold : `${dash.fold} ${dash.folded}`}>
          <Bars
            label="가게별 재방문율(높은 순)"
            items={stores.map((store, index) => ({
              key: store.storeId,
              label: store.storeName,
              share: shown(store) ? store.revisit.rate / scale : 0,
              text: shown(store) ? formatRate(store.revisit.rate) : store.revisit.belowMinimum ? BELOW_MINIMUM : '방문 없음',
              sub: shown(store) ? `(${store.revisit.revisitedCustomers}/${store.revisit.customers}명)` : null,
              hidden: !shown(store),
              muted: index >= 3, // 위 3곳을 강조하고 나머지는 옅게(높은 순 정렬이라 순서 = 순위)
            }))}
          />
          {stores.length > 5 && (
            <button type="button" className={dash.foldToggle} aria-expanded={open} onClick={() => setOpen((value) => !value)}>
              {open ? '위 5곳만 보기' : `전체 ${stores.length}곳 보기`}
            </button>
          )}
        </div>
      )}
    </Panel>
  );
}

/** 인기 연결 TOP 3(C20 top): 순위 카드 — 큰 순위 숫자, 출발 → 도착 가게, 1위 대비 횟수 막대 */
export function TopLinks({ state, onRetry }) {
  const { stores } = useStores();
  const storeName = (id) => stores.find((store) => store.id === id)?.name ?? '가게';
  const top = state.data?.top ?? [];
  const max = Math.max(1, ...top.map((link) => link.moves.count));
  return (
    <Panel id="dash-top" kind="rank" area="top" title="인기 연결 TOP 3" sub="같은 날 연달아 방문한 횟수" link={<ArrowLink to="/association/flow">방문 흐름 보기</ArrowLink>}>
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
        <ol className={dash.podium} aria-label="인기 연결(이동 많은 순)">
          {top.map((link, index) => (
            <li key={`${link.fromStoreId}-${link.toStoreId}`} className={index === 0 ? `${dash.podiumItem} ${dash.podiumFirst}` : dash.podiumItem}>
              <span className={dash.podiumRank}>{index + 1}</span>
              <span className={dash.podiumRoute}>
                <span className={dash.podiumStore}>{storeName(link.fromStoreId)}</span>
                <span className={dash.podiumArrow} aria-label="에서">
                  →
                </span>
                <span className={dash.podiumStore}>{storeName(link.toStoreId)}</span>
              </span>
              <span className={dash.podiumCount}>{formatCount(link.moves.count)}회</span>
              <span className={dash.podiumBar} aria-hidden="true">
                <span style={{ width: `${(link.moves.count / max) * 100}%` }} />
              </span>
            </li>
          ))}
        </ol>
      )}
    </Panel>
  );
}

/** 업종별 이동(C21 categoryMoves): 출발 업종(행) × 도착 업종(열) 표. 칸 진하기 = 연계 방문 중 비율(한 색, 진할수록 많음), 칸에 숫자도 적는다. 5명 미만 칸은 빗금 */
function CategoryMoves({ moves }) {
  const froms = [...new Set(moves.map((move) => move.fromCategory))];
  const tos = [...new Set(moves.map((move) => move.toCategory))];
  const cell = (from, to) => moves.find((move) => move.fromCategory === from && move.toCategory === to);
  const max = Math.max(0.01, ...moves.filter((move) => !move.belowMinimum).map((move) => move.ratio));
  const shownCount = moves.filter((move) => !move.belowMinimum).length;
  return (
    <Panel id="dash-category" kind="grid" area="category" title="업종별 이동" sub="왼쪽 업종에서 위쪽 업종으로 간 비율(연계 방문 중) · 진할수록 많아요">
      {moves.length === 0 ? (
        <p className={dash.empty}>아직 업종 사이 이동이 없어요.</p>
      ) : shownCount === 0 ? (
        <p className={dash.empty}>업종별 이동은 모두 {BELOW_MINIMUM}이라 숫자를 숨겼어요.</p>
      ) : (
        <div className={dash.matrixWrap}>
          <table className={dash.matrix}>
            <thead>
              <tr>
                <th scope="col" className={dash.matrixCorner}>
                  <span>출발 → 도착</span>
                </th>
                {tos.map((to) => (
                  <th key={to} scope="col">
                    {categoryLabel(to)}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {froms.map((from) => (
                <tr key={from}>
                  <th scope="row">{categoryLabel(from)}</th>
                  {tos.map((to) => {
                    const move = cell(from, to);
                    if (!move) return <td key={to} className={dash.matrixNone} aria-label="이동 없음" />;
                    if (move.belowMinimum)
                      return (
                        <td key={to} className={dash.matrixHidden} title={`${categoryLabel(from)} → ${categoryLabel(to)}: ${BELOW_MINIMUM}`}>
                          <span>{BELOW_MINIMUM}</span>
                        </td>
                      );
                    const level = move.ratio / max;
                    return (
                      <td
                        key={to}
                        className={level > 0.55 ? `${dash.matrixCell} ${dash.matrixCellDark}` : dash.matrixCell}
                        style={{ '--level': level }}
                        title={`${categoryLabel(from)} → ${categoryLabel(to)}: ${formatRate(move.ratio)} (${formatCount(move.moves)}건)`}
                      >
                        <strong>{formatRate(move.ratio)}</strong>
                        <small>({formatCount(move.moves)}건)</small>
                      </td>
                    );
                  })}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Panel>
  );
}

/** 취소 사유별(C18 cancellation): 전체 취소율(큰 숫자) + 취소 건을 사유로 나눈 한 줄 분할 막대 + 범례(비율 · 건수). 색만으로 읽지 않게 범례에 이름 · 숫자 */
const REASON_TONES = ['toneA', 'toneB', 'toneC']; // 검사 통과 색(버건디 · 올리브 · 장미), 사유 순서 고정
function CancelReasons({ group }) {
  const counts = CANCEL_REASONS.map(([key]) => group.canceledByReason?.[key] ?? 0);
  const total = counts.reduce((sum, value) => sum + value, 0);
  return (
    <Panel id="dash-cancel" kind="share" area="cancel" title="취소 사유별" sub="끝난 예약(방문 + 취소) 중 취소, 사유로 나눠 보기" link={<ArrowLink to="/association/stores">가게별 취소율 보기</ArrowLink>}>
      {group.belowMinimum ? (
        <p className={dash.empty}>예약한 손님이 {BELOW_MINIMUM}이라 숫자를 숨겼어요.</p>
      ) : group.cancelRate == null ? (
        <p className={dash.empty}>아직 끝난 예약(방문 · 취소)이 없어요.</p>
      ) : (
        <div className={dash.donutRow}>
          <Donut
            parts={counts.map((value, index) => ({
              key: CANCEL_REASONS[index][0],
              value,
              tone: REASON_TONES[index],
            }))}
            total={total}
          >
            <strong>{formatRate(group.cancelRate)}</strong>
            <span>취소 {formatCount(total)}건</span>
          </Donut>
          <ul className={dash.legend} aria-label="취소 사유별 비율">
            {CANCEL_REASONS.map(([key, label], index) => (
              <li key={key}>
                <span className={`${dash.swatch} ${dash[REASON_TONES[index]]}`} aria-hidden="true" />
                <span className={dash.legendName}>{label}</span>
                <span className={dash.legendValue}>
                  {formatRate(group.cancelRateByReason?.[key] ?? 0)}
                  <small> ({formatCount(counts[index])}건)</small>
                </span>
              </li>
            ))}
          </ul>
        </div>
      )}
    </Panel>
  );
}

/**
 * 도넛: 전체를 나눈 몫(parts의 value 합 = total). 조각 사이 2px 틈(둘레 100 기준 1.2), 가운데에 children(큰 숫자).
 * 이름 · 숫자는 옆 범례에 있어 도넛은 aria-hidden.
 */
function Donut({ parts, total, children }) {
  let start = 0;
  const gap = parts.filter((part) => part.value > 0).length > 1 ? 1.2 : 0;
  return (
    <div className={dash.donut}>
      <svg viewBox="0 0 42 42" aria-hidden="true">
        <circle className={dash.donutTrack} cx="21" cy="21" r="15.915" />
        {total > 0 &&
          parts.map((part) => {
            const length = (part.value / total) * 100;
            const offset = start;
            start += length;
            if (part.value === 0) return null;
            return (
              <circle
                key={part.key}
                className={`${dash.donutPart} ${dash[part.tone]}`}
                cx="21"
                cy="21"
                r="15.915"
                strokeDasharray={`${Math.max(0.5, length - gap)} ${100 - Math.max(0.5, length - gap)}`}
                strokeDashoffset={25 - offset}
              />
            );
          })}
      </svg>
      <p className={dash.donutCenter}>{children}</p>
    </div>
  );
}

/** 링 게이지: 0 ~ 1 비율 하나(가운데 숫자). tone은 링 색 */
export function Ring({ rate, tone, label, sub }) {
  const length = Math.min(1, Math.max(0, rate ?? 0)) * 100;
  return (
    <li className={dash.ring}>
      <div className={dash.ringChart}>
        <svg viewBox="0 0 42 42" aria-hidden="true">
          <circle className={dash.donutTrack} cx="21" cy="21" r="15.915" />
          {rate != null && rate > 0 && <circle className={`${dash.donutPart} ${dash[tone]}`} cx="21" cy="21" r="15.915" strokeDasharray={`${length} ${100 - length}`} strokeDashoffset="25" />}
        </svg>
        <strong>{rate == null ? '—' : formatRate(rate)}</strong>
      </div>
      <span className={dash.ringLabel}>{label}</span>
      <small className={dash.ringSub}>{sub}</small>
    </li>
  );
}

/** 예약 많은 시간대(C21 hourlyReservations, 취소 제외): 요일(행) × 시작 시각(열) 히트맵. 진할수록 많고 칸에 건수를 적는다. 5명 미만 칸은 빗금, 예약 없는 칸은 비움 */
function Hourly({ cells }) {
  const hours = [...new Set(cells.map((cell) => cell.hour))].sort((a, b) => a - b);
  const days = [1, 2, 3, 4, 5, 6, 7];
  const at = (day, hour) => cells.find((cell) => cell.dayOfWeek === day && cell.hour === hour);
  const max = Math.max(1, ...cells.filter((cell) => !cell.belowMinimum).map((cell) => cell.reservations));
  const best = cells.filter((cell) => !cell.belowMinimum).sort((a, b) => b.reservations - a.reservations)[0];
  return (
    <Panel
      id="dash-hourly"
      kind="grid"
      area="hourly"
      title="예약 많은 시간대"
      sub={best ? `가장 많은 때: ${DAY_LABELS[best.dayOfWeek]}요일 ${best.hour}시 · 취소 제외` : '요일 · 시작 시각, 취소 제외'}
    >
      {cells.length === 0 ? (
        <p className={dash.empty}>아직 예약이 없어요.</p>
      ) : (
        <div className={dash.heatWrap}>
          <table className={dash.heat}>
            <thead>
              <tr>
                <th scope="col" aria-label="요일" />
                {hours.map((hour) => (
                  <th key={hour} scope="col">
                    {hour}시
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {days.map((day) => (
                <tr key={day}>
                  <th scope="row">{DAY_LABELS[day]}</th>
                  {hours.map((hour) => {
                    const cell = at(day, hour);
                    if (!cell) return <td key={hour} className={dash.heatNone} aria-label="예약 없음" />;
                    if (cell.belowMinimum) return <td key={hour} className={dash.heatHidden} title={`${DAY_LABELS[day]}요일 ${hour}시: ${BELOW_MINIMUM}`} aria-label={BELOW_MINIMUM} />;
                    const level = cell.reservations / max;
                    return (
                      <td
                        key={hour}
                        className={level > 0.55 ? `${dash.heatCell} ${dash.heatCellDark}` : dash.heatCell}
                        style={{ '--level': level }}
                        title={`${DAY_LABELS[day]}요일 ${hour}시: ${formatCount(cell.reservations)}건`}
                      >
                        {formatCount(cell.reservations)}
                      </td>
                    );
                  })}
                </tr>
              ))}
            </tbody>
          </table>
          <p className={dash.heatKey}>
            <span>적음</span>
            <span className={dash.heatRamp} aria-hidden="true" />
            <span>많음</span>
            <span className={dash.heatKeyHidden} aria-hidden="true" />
            <span>{BELOW_MINIMUM}</span>
          </p>
        </div>
      )}
    </Panel>
  );
}

/** 활동 수(C21 funnel): 서로 다른 기록에서 따로 센 숫자라 한 단계로 잇지 않는다. 세로 막대(같은 0 기준) + 막대 위 숫자 */
function Activity({ funnel }) {
  const items = [
    ['가게 클릭', funnel.clicks, '회'],
    ['추천 노출', funnel.exposures, '회'],
    ['예약', funnel.reservations, '건'],
    ['방문', funnel.visits, '건'],
  ];
  const max = Math.max(1, ...items.map(([, value]) => value));
  return (
    <Panel id="dash-activity" kind="count" area="activity" title="활동 수" sub="서로 다른 기록이라 단계로 이어지지 않아요">
      <ul className={dash.columns} aria-label="활동 수">
        {items.map(([label, value, unit], index) => (
          <li key={label}>
            <span className={dash.columnValue}>
              {formatCount(value)}
              <small>{unit}</small>
            </span>
            <span className={dash.columnTrack} aria-hidden="true">
              <span
                style={{
                  height: `${Math.max(3, (value / max) * 100)}%`,
                  '--order': index,
                }}
              />
            </span>
            <span className={dash.columnLabel}>{label}</span>
          </li>
        ))}
      </ul>
    </Panel>
  );
}

/** 쿠폰(C21 storeCoupons · associationCoupons): 받은 장수 기준 */
function Coupons({ store, association }) {
  return (
    <Panel id="dash-coupons" kind="share" area="coupons" title="쿠폰" sub="받은 장수 기준 · 가게 사이 이동을 대신하지 않아요">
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
        <>
          <ol className={dash.steps} aria-label={`${title} 단계`}>
            {[
              ['받음', metrics.downloads],
              ['예약 적용', metrics.applied],
              ['사용 완료', metrics.used],
            ].map(([label, value]) => (
              <li key={label}>
                <span className={dash.stepLabel}>{label}</span>
                <span className={dash.stepTrack} aria-hidden="true">
                  <span style={{ width: `${((value ?? 0) / metrics.downloads) * 100}%` }} />
                </span>
                <strong>{formatCount(value ?? 0)}장</strong>
              </li>
            ))}
          </ol>
          <p className={dash.stepNote}>
            적용 예약 방문 완료 {metrics.visitCompletionRate == null ? '—' : formatRate(metrics.visitCompletionRate)} · 만료 {formatCount(metrics.expired ?? 0)}장
            {metrics.expireRate != null && `(${formatRate(metrics.expireRate)})`}
          </p>
        </>
      )}
    </div>
  );
}

/** 계산 기준(전에는 카드마다 길게 붙어 있던 설명). 기본은 접어 둔다 */
function Criteria({ revisitDays }) {
  return (
    <details className={dash.criteria}>
      <summary>지표 기준 보기</summary>
      <ul>
        <li>코스 제안 수락률: 예약 뒤 보여 준 '다음 코스' 제안 중 그 코스 예약이 방문 처리돼 소개가 확정된 비율이에요. 지도 추천 · 오늘의 코스는 세지 않아요.</li>
        <li>재방문율: 방문 처리된 손님 중 {revisitDays ?? 60}일 안에 다른 날 다시 방문한 손님의 비율이에요. 골목 전체는 어느 가게든, 가게별은 그 가게만 세요.</li>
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

import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { CANCEL_RATE_REASON_LABELS, getStorePerformance } from '@/api/storePerformance.js';
import Button from '@/components/Button/Button.jsx';
import { formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import perf from './StorePerformance.module.css';
import { RankBlocks, RankColumns, RankScatter, RankTiers } from './RankViews.jsx';
import ArrowLink from '@/components/ArrowLink/ArrowLink.jsx';

const BELOW_MINIMUM = '5명 미만';
const REASONS = Object.keys(CANCEL_RATE_REASON_LABELS);

/** 0.2 → '20%' */
const formatRate = (rate) => `${Math.round(rate * 1000) / 10}%`;
const count = (value, unit) => `${value.toLocaleString('ko-KR')}${unit}`;

/**
 * 순위 막대로 볼 지표. value(store)는 숫자 또는 null(숨김 · 값 없음), empty(store)는 그때 적을 말.
 * alert: 높을수록 나쁜 지표(취소율)라 막대를 다른 색으로.
 */
const METRICS = Object.freeze([
  {
    key: 'reservations',
    label: '예약 수',
    value: (store) => (store.reservations.belowMinimum ? null : store.reservations.total),
    text: (value) => count(value, '건'),
    empty: () => BELOW_MINIMUM,
  },
  {
    key: 'cancel',
    view: RankColumns,
    label: '취소율',
    alert: true,
    isRate: true,
    value: (store) => (store.reservations.belowMinimum ? null : store.reservations.cancelRate),
    text: formatRate,
    empty: (store) => (store.reservations.belowMinimum ? BELOW_MINIMUM : '끝난 예약 없음'),
  },
  {
    key: 'revisit',
    view: RankScatter,
    label: '재방문율',
    isRate: true,
    value: (store) => (store.revisit.belowMinimum ? null : store.revisit.rate),
    text: formatRate,
    empty: (store) => (store.revisit.belowMinimum ? BELOW_MINIMUM : '방문 없음'),
  },
  {
    key: 'acceptance',
    view: RankTiers,
    tiers: ['수락이 많은 가게', '수락이 보통인 가게', '수락이 적은 가게'],
    label: '코스 제안 수락률',
    isRate: true,
    value: (store) => store.acceptance.rate,
    text: formatRate,
    empty: () => '제안 없음',
  },
  {
    key: 'received',
    view: RankBlocks,
    label: '받은 손님',
    value: (store) => (store.referral.received.belowMinimum ? null : store.referral.received.count),
    text: (value) => count(value, '명'),
    empty: () => BELOW_MINIMUM,
  },
]);

/**
 * A-02 가게 성과 비교(B17). 기준: 07-screens A-02, FR-ANL-04 · 05 · 07, CONTRACTS_API.md C19.
 * 가게별 예약 · 방문 수와 취소율(전체 · 사유별), 소개 실적(보낸 · 받은 손님, 낸 수수료), 재방문율, 수락률. 전체 기간.
 * 칸마다 고유 손님이 1 ~ 4명이면 '5명 미만'으로 숨긴다(FR-ANL-05). 취소는 다른 지표와 섞지 않고 따로 보여 준다(FR-ANL-07).
 * 상대 가게는 응답에 없다. 가게 관리(A-05)는 이 탭 안에서 들어간다(07-screens A-02 이동).
 */
export default function StorePerformancePage() {
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  const state = result.key === reloadCount || (result.key != null && result.status === 'ready') ? result : { status: 'loading', data: null, error: null };

  useEffect(() => {
    let active = true;
    getStorePerformance()
      .then((data) => {
        if (active) setResult({ key: reloadCount, status: 'ready', data, error: null });
      })
      .catch((error) => {
        if (active) setResult({ key: reloadCount, status: 'error', data: null, error });
      });
    return () => {
      active = false;
    };
  }, [reloadCount]);

  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>가게 성과 비교</h1>
        <p className={styles.lead}>참여 가게의 예약 · 취소, 소개 실적, 재방문율, 코스 제안 수락률을 가게별로 봐요(전체 기간). 5명 미만 묶음은 숫자를 숨겨요.</p>
      </header>
      <nav aria-label="가게 성과 바로가기">
        <ArrowLink to="/association/stores/manage">가게 관리</ArrowLink>
      </nav>

      {state.status === 'loading' && <p role="status">가게 성과를 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>가게 성과를 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}
      {state.status === 'ready' &&
        (state.data.stores.length === 0 ? (
          <p className={styles.hint}>아직 참여 가게가 없어요.</p>
        ) : (
          <>
            <p className={styles.hint}>
              취소율은 결과가 정해진 예약(방문 + 취소) 중 취소 비율이에요. 재방문율은 {state.data.revisitDays}일 안에 다른 날 다시 온 손님 비율, 수락률은 이 가게 예약에 보여 준 다음 코스 제안 중 소개가 확정된 비율이에요.
            </p>
            <MetricRank stores={state.data.stores} />
            <StoreTable stores={state.data.stores} />
            <section className={`${perf.rowsCard} ${perf.phoneOnly}`} aria-labelledby="perf-rows">
              <h2 id="perf-rows" className={perf.sectionTitle}>
                가게별 자세히
              </h2>
              <p className={perf.rowsHint}>가게를 누르면 예약 · 취소, 소개 실적, 재방문 · 수락을 펼쳐 봐요.</p>
              <ul className={perf.rows} aria-label="가게별 성과(이름 순)">
                {state.data.stores.map((store) => (
                  <li key={store.storeId}>
                    <StoreRow store={store} />
                  </li>
                ))}
              </ul>
            </section>
          </>
        ))}
    </main>
  );
}

/**
 * 지표 하나를 골라 가게 15곳을 보여 준다. 기본은 높은 순 막대(예약 수)이고, 지표마다 view가 있으면 그 시각화로 바꾼다(RankViews.jsx).
 * 막대는 한 가지 색의 두 단계(평균 이상 진하게 · 평균 미만 옅게)이고
 * 세로 점선(위에 알약 표시)이 가게 평균이다. 값은 막대 끝에 바로 적어 눈이 멀리 오가지 않게 한다. 값이 없거나 숨긴 가게는 끝에 흐리게.
 */
function MetricRank({ stores }) {
  const [metricKey, setMetricKey] = useState(METRICS[0].key);
  const metric = METRICS.find((item) => item.key === metricKey);
  const View = metric.view;
  const rows = stores
    .map((store) => ({ store, value: metric.value(store) }))
    .sort((a, b) => (b.value ?? -1) - (a.value ?? -1));
  const valued = rows.filter((row) => row.value != null);
  const max = Math.max(0.0001, ...valued.map((row) => row.value));
  const average = valued.length === 0 ? 0 : valued.reduce((sum, row) => sum + row.value, 0) / valued.length;
  const averageText = metric.text(metric.isRate ? average : Math.round(average));
  const percentOfMax = (value) => `${(value / max) * 100}%`;
  return (
    <section className={metric.alert ? `${perf.rankCard} ${perf.rankAlert}` : perf.rankCard} aria-labelledby="perf-rank">
      <div className={perf.rankHead}>
        <h2 id="perf-rank" className={perf.sectionTitle}>
          {metric.label} 순위
        </h2>
        <div className={perf.metricTabs} aria-label="볼 지표">
          {METRICS.map((item) => (
            <button key={item.key} type="button" className={item.key === metricKey ? `${perf.metricTab} ${perf.metricTabOn}` : perf.metricTab} aria-pressed={item.key === metricKey} onClick={() => setMetricKey(item.key)}>
              {item.label}
            </button>
          ))}
        </div>
      </div>
      {View ? (
        <View rows={rows} metric={metric} />
      ) : (
        <>
          {valued.length > 0 && (
            <p className={perf.rankLegend}>
              <span>
                <i className={perf.keyOn} aria-hidden="true" />
                평균 이상
              </span>
              <span>
                <i className={perf.keyOff} aria-hidden="true" />
                평균 미만
              </span>
              <span className={perf.srOnly}>가게 평균 {averageText}</span>
            </p>
          )}
          <ol className={perf.rankList} aria-label={`${metric.label}(높은 순)`}>
            {rows.map(({ store, value }, index) => (
              <li key={store.storeId} className={perf.rankRow} title={value == null ? `${store.storeName}: ${metric.empty(store)}` : `${store.storeName}: ${metric.text(value)}`}>
                <span className={perf.rankNo}>{value == null ? '' : index + 1}</span>
                <span className={perf.rankName}>{store.storeName}</span>
                <span className={perf.rankPlot}>
                  {value == null ? (
                    <span className={`${perf.rankValue} ${perf.hidden}`}>{metric.empty(store)}</span>
                  ) : (
                    <>
                      <span className={value >= average ? perf.rankFill : `${perf.rankFill} ${perf.rankFillLow}`} style={{ width: `max(3px, ${percentOfMax(value)})` }} aria-hidden="true" />
                      <span className={perf.rankValue} style={{ left: `calc(max(3px, ${percentOfMax(value)}) + 8px)` }}>
                        {metric.text(value)}
                      </span>
                    </>
                  )}
                  {valued.length > 0 && (
                    <span className={perf.rankAvg} style={{ left: percentOfMax(average) }} aria-hidden="true">
                      {index === 0 && <b>평균 {averageText}</b>}
                    </span>
                  )}
                </span>
              </li>
            ))}
          </ol>
        </>
      )}
    </section>
  );
}

/** 넓은 화면: 가게 15곳을 한 표로(행 = 가게, 묶음 = 예약 · 취소 / 소개 실적 / 재방문 · 수락). 폰에서는 숨기고 카드로 본다 */
function StoreTable({ stores }) {
  const hidden = <span className={perf.hidden}>{BELOW_MINIMUM}</span>;
  return (
    <div className={perf.tableCard}>
      <table className={perf.table} aria-label="가게별 성과(이름 순, 전체 기간)">
        <thead>
          <tr>
            <th rowSpan={2} scope="col" className={perf.storeCol}>
              가게
            </th>
            <th colSpan={6} scope="colgroup" className={perf.groupStart}>
              예약 · 취소
            </th>
            <th colSpan={3} scope="colgroup" className={perf.groupStart}>
              소개 실적
            </th>
            <th colSpan={2} scope="colgroup" className={perf.groupStart}>
              재방문 · 수락
            </th>
          </tr>
          <tr>
            <th scope="col" className={perf.groupStart}>
              예약
            </th>
            <th scope="col">방문</th>
            <th scope="col">취소율</th>
            {REASONS.map((reason) => (
              <th key={reason} scope="col">
                {CANCEL_RATE_REASON_LABELS[reason]}
              </th>
            ))}
            <th scope="col" className={perf.groupStart}>
              보낸 손님
            </th>
            <th scope="col">받은 손님</th>
            <th scope="col">낸 수수료</th>
            <th scope="col" className={perf.groupStart}>
              재방문율
            </th>
            <th scope="col">코스 제안 수락률</th>
          </tr>
        </thead>
        <tbody>
          {stores.map(({ storeId, storeName, reservations, referral, revisit, acceptance }) => (
            <tr key={storeId}>
              <th scope="row" className={perf.storeCol}>{storeName}</th>
              {reservations.belowMinimum ? (
                <td colSpan={6} className={perf.groupStart}>
                  {hidden}
                </td>
              ) : (
                <>
                  <td className={perf.groupStart}>{count(reservations.total, '건')}</td>
                  <td>{count(reservations.visited, '건')}</td>
                  <td>
                    {reservations.cancelRate == null ? '—' : formatRate(reservations.cancelRate)}
                    <span className={perf.sub}>({count(reservations.canceled, '건')})</span>
                  </td>
                  {REASONS.map((reason) => (
                    <td key={reason}>{reservations.cancelRateByReason ? formatRate(reservations.cancelRateByReason[reason] ?? 0) : '—'}</td>
                  ))}
                </>
              )}
              <td className={perf.groupStart}>{referral.sent.belowMinimum ? hidden : count(referral.sent.count, '명')}</td>
              <td>{referral.received.belowMinimum ? hidden : count(referral.received.count, '명')}</td>
              <td>{referral.received.belowMinimum ? hidden : formatWon(referral.received.feePaid)}</td>
              <td className={perf.groupStart}>
                {revisit.belowMinimum ? (
                  hidden
                ) : revisit.rate == null ? (
                  <span className={perf.hidden}>방문 없음</span>
                ) : (
                  <>
                    {formatRate(revisit.rate)}
                    <span className={perf.sub}>
                      ({revisit.revisitedCustomers}/{revisit.customers}명)
                    </span>
                  </>
                )}
              </td>
              <td>
                {acceptance.rate == null ? (
                  <span className={perf.hidden}>제안 없음</span>
                ) : (
                  <>
                    {formatRate(acceptance.rate)}
                    <span className={perf.sub}>
                      ({acceptance.acceptedProposals}/{acceptance.shownProposals}건)
                    </span>
                  </>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** 가게 한 곳(폰): 한 줄 요약(예약 · 취소율 · 재방문율)을 누르면 예약 · 취소 / 소개 실적 / 재방문 · 수락이 펼쳐진다 */
function StoreRow({ store }) {
  const { reservations, revisit } = store;
  const summary = [
    reservations.belowMinimum ? BELOW_MINIMUM : count(reservations.total, '건'),
    reservations.belowMinimum || reservations.cancelRate == null ? null : `취소 ${formatRate(reservations.cancelRate)}`,
    revisit.belowMinimum || revisit.rate == null ? null : `재방문 ${formatRate(revisit.rate)}`,
  ].filter(Boolean);
  return (
    <details className={perf.row}>
      <summary>
        <span className={perf.rowName}>{store.storeName}</span>
        <span className={perf.rowSummary}>{summary.join(' · ')}</span>
      </summary>
      <StoreFacts store={store} />
    </details>
  );
}

/** 가게 한 곳의 자세한 숫자: 예약 · 취소 / 소개 실적 / 재방문율 · 수락률 */
function StoreFacts({ store }) {
  const { reservations, referral, revisit, acceptance } = store;
  return (
    <div className={perf.facts}>

      <h4 className={perf.group}>예약 · 취소</h4>
      {reservations.belowMinimum ? (
        <p className={styles.muted}>{BELOW_MINIMUM}</p>
      ) : (
        <dl className={styles.facts}>
          <div>
            <dt>예약</dt>
            <dd>{count(reservations.total, '건')}</dd>
          </div>
          <div>
            <dt>방문</dt>
            <dd>{count(reservations.visited, '건')}</dd>
          </div>
          <div>
            <dt>취소</dt>
            <dd>
              {count(reservations.canceled, '건')}
              {reservations.cancelRate != null && ` · 취소율 ${formatRate(reservations.cancelRate)}`}
            </dd>
          </div>
          {reservations.cancelRateByReason &&
            REASONS.map((reason) => (
              <div key={reason}>
                <dt>{CANCEL_RATE_REASON_LABELS[reason]}</dt>
                <dd>{formatRate(reservations.cancelRateByReason[reason] ?? 0)}</dd>
              </div>
            ))}
        </dl>
      )}

      <h4 className={perf.group}>소개 실적</h4>
      <dl className={styles.facts}>
        <div>
          <dt>보낸 손님</dt>
          <dd>{referral.sent.belowMinimum ? BELOW_MINIMUM : count(referral.sent.count, '명')}</dd>
        </div>
        <div>
          <dt>받은 손님</dt>
          <dd>{referral.received.belowMinimum ? BELOW_MINIMUM : count(referral.received.count, '명')}</dd>
        </div>
        <div>
          <dt>낸 수수료</dt>
          <dd>{referral.received.belowMinimum ? BELOW_MINIMUM : formatWon(referral.received.feePaid)}</dd>
        </div>
      </dl>

      <h4 className={perf.group}>재방문 · 수락</h4>
      <dl className={styles.facts}>
        <div>
          <dt>재방문율</dt>
          <dd>{describeRevisit(revisit)}</dd>
        </div>
        <div>
          <dt>코스 제안 수락률</dt>
          <dd>
            {acceptance.rate == null
              ? '보여 준 제안 없음'
              : `${formatRate(acceptance.rate)} (${acceptance.acceptedProposals}/${acceptance.shownProposals}건)`}
          </dd>
        </div>
      </dl>
    </div>
  );
}

function describeRevisit(group) {
  if (group.belowMinimum) return BELOW_MINIMUM;
  if (group.rate == null) return '방문한 손님 없음';
  return `${formatRate(group.rate)} (${group.revisitedCustomers}/${group.customers}명)`;
}

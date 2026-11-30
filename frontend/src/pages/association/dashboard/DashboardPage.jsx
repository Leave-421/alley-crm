import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { getSuccessMetrics, getVisitFlows } from '@/api/analytics.js';
import { CANCEL_RATE_REASON_LABELS } from '@/api/storePerformance.js';
import Button from '@/components/Button/Button.jsx';
import ExtraMetricsPanel from '@/pages/analytics/ExtraMetricsPanel.jsx';
import metrics from '@/pages/analytics/metrics.module.css';
import { useStores } from '@/map/useStores.js';
import { addMonths, formatMonth, formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';

const BELOW_MINIMUM = '5명 미만';
const CANCEL_REASONS = Object.entries(CANCEL_RATE_REASON_LABELS); // [키, 손님 취소 · 가게 거절 · 자동 취소]

/** 0.3333 → '33.3%' */
const formatRate = (rate) => `${Math.round(rate * 1000) / 10}%`;

/**
 * A-01 대시보드(B16). 기준: 07-screens A-01, FR-ANL-03 · 05 · 06, CONTRACTS_API.md C18 · C20.
 * 권역 단위 묶음 숫자만 보여 주고 손님 단위 값은 없다. 방문 손님이 1 ~ 4명인 묶음은 '5명 미만'으로 숨긴다(FR-ANL-05).
 * '수락'(코스 제안 → 소개 확정)과 '이동'(같은 날 연달아 방문)은 다른 기준이라 따로 보여 준다(07-screens A-01).
 * 취소율(FR-ANL-07, 여유)은 C18 cancellation(#394)으로 권역 전체 · 사유별을 따로 보여 주고, 가게별은 A-02 가게 성과 비교에 있다.
 */
export default function DashboardPage() {
  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>대시보드</h1>
        <p className={styles.lead}>우리 골목의 코스 제안 수락률 · 재방문율 · 소개 수수료와 인기 연결을 봐요. 5명 미만 묶음은 숫자를 숨겨요.</p>
        {/* A-06 데스크톱 대시보드(B23) 진입 */}
        <Link to="/association/desktop">넓은 화면으로 한눈에 보기(데스크톱) ›</Link>
      </header>
      <SuccessMetrics />
      <TopLinks />
      {/* A-01 여유: 추가 지표(FR-ANL-08) · 쿠폰 지표(FR-ANL-09)(B22) */}
      <ExtraMetricsPanel scope="association" parts={['activity', 'moves', 'hourly', 'coupons']} />
    </main>
  );
}

/** 성공 지표(C18): 코스 제안 수락률 · 재방문율(권역 · 가게) · 그 달 소개 수수료 총액 */
function SuccessMetrics() {
  const [month, setMonth] = useState(null); // null = 서버 기준 이번 달
  const [reloadCount, setReloadCount] = useState(0);
  const key = `${month ?? 'now'}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  const state = result.key === key ? result : { status: 'loading', data: result.data, error: null };

  useEffect(() => {
    let active = true;
    const selected = key.split('#')[0];
    getSuccessMetrics(selected === 'now' ? undefined : selected)
      .then((data) => {
        if (active) setResult({ key, status: 'ready', data, error: null });
      })
      .catch((error) => {
        if (active) setResult({ key, status: 'error', data: null, error });
      });
    return () => {
      active = false;
    };
  }, [key]);

  if (state.status === 'error') {
    return (
      <section className={styles.card} role="alert">
        <p>성공 지표를 불러오지 못했어요. {state.error?.message}</p>
        <Button variant="secondary" onClick={() => setReloadCount((count) => count + 1)}>
          다시 불러오기
        </Button>
      </section>
    );
  }
  const data = state.data;
  if (!data) return <p role="status">성공 지표를 불러오고 있어요.</p>;

  const { acceptance, revisit, referralFee } = data;
  const feeMonth = referralFee.month;
  return (
    <>
      <section className={styles.section} aria-labelledby="dash-acceptance">
        <h2 id="dash-acceptance" className={styles.sectionTitle}>
          코스 제안 수락률
        </h2>
        <article className={styles.card}>
          {acceptance.rate == null ? (
            <p className={styles.hint}>아직 표시된 정식 코스 제안이 없어 수락률을 보여 주지 않아요.</p>
          ) : (
            <dl className={`${styles.facts} ${metrics.wide}`}>
              <div>
                <dt>수락률</dt>
                <dd>{formatRate(acceptance.rate)}</dd>
              </div>
              <div>
                <dt>소개가 확정된 제안</dt>
                <dd>{acceptance.acceptedProposals.toLocaleString('ko-KR')}건</dd>
              </div>
              <div>
                <dt>표시된 정식 코스 제안</dt>
                <dd>{acceptance.shownProposals.toLocaleString('ko-KR')}건</dd>
              </div>
            </dl>
          )}
          <p className={styles.hint}>예약 뒤 보여 준 '다음 코스' 제안 중 그 코스 예약이 방문 처리돼 소개가 확정된 비율이에요. 전체 기간 기준이고, 지도 추천 · 오늘의 코스는 세지 않아요.</p>
        </article>
      </section>

      <section className={styles.section} aria-labelledby="dash-revisit">
        <h2 id="dash-revisit" className={styles.sectionTitle}>
          재방문율({revisit.revisitDays}일)
        </h2>
        <article className={styles.card}>
          <dl className={styles.facts}>
            <div>
              <dt>골목 전체</dt>
              <dd>{describeRevisit(revisit.region)}</dd>
            </div>
          </dl>
          <p className={styles.hint}>방문 처리된 손님 중 {revisit.revisitDays}일 안에 다른 날 다시 방문한 손님의 비율이에요. 골목 전체는 어느 가게든, 가게별은 그 가게만 세요(전체 기간).</p>
        </article>
        {revisit.stores.length > 0 && (
          <article className={styles.card}>
            <h3 className={styles.cardTitle}>가게별</h3>
            <dl className={styles.facts}>
              {revisit.stores.map((store) => (
                <div key={store.storeId}>
                  <dt>{store.storeName}</dt>
                  <dd>{describeRevisit(store.revisit)}</dd>
                </div>
              ))}
            </dl>
          </article>
        )}
      </section>

      <section className={styles.section} aria-labelledby="dash-fee">
        <h2 id="dash-fee" className={styles.sectionTitle}>
          소개 수수료 총액
        </h2>
        <article className={styles.card}>
          <div className={styles.toolbar}>
            <Button variant="secondary" onClick={() => setMonth(addMonths(feeMonth, -1))} disabled={state.status === 'loading'} aria-label="이전 달">
              ‹
            </Button>
            <span>{formatMonth(feeMonth)}</span>
            <Button variant="secondary" onClick={() => setMonth(addMonths(feeMonth, 1))} disabled={state.status === 'loading'} aria-label="다음 달">
              ›
            </Button>
          </div>
          <dl className={`${styles.facts} ${metrics.wide}`}>
            <div>
              <dt>{formatMonth(feeMonth)} 소개 수수료</dt>
              <dd>{formatWon(referralFee.amount)}</dd>
            </div>
          </dl>
          <p className={styles.hint}>그 달 방문 처리된 소개의 수수료 합계예요(금액 정정 포함, 월 정산과 같은 기준). 확정 여부와 관계없어요.</p>
          <Link to="/association/settlement">월 정산 보기 ›</Link>
        </article>
      </section>

      {data.cancellation && <Cancellation group={data.cancellation} />}
    </>
  );
}

/**
 * 권역 취소율(C18 cancellation, #394 · FR-ANL-07, 여유). 전체 기간, 취소 ÷ (방문 + 취소). 다른 지표와 섞지 않고 따로 보여 준다.
 * 예약한 손님이 1 ~ 4명이면 숫자를 모두 숨긴다(FR-ANL-05). 가게별 취소율은 A-02 가게 성과 비교에 있다.
 */
function Cancellation({ group }) {
  const decided = (group.visited ?? 0) + (group.canceled ?? 0);
  return (
    <section className={styles.section} aria-labelledby="dash-cancel">
      <h2 id="dash-cancel" className={styles.sectionTitle}>
        취소율(골목 전체)
      </h2>
      <article className={styles.card}>
        {group.belowMinimum ? (
          <p className={styles.hint}>예약한 손님이 {BELOW_MINIMUM}이라 숫자를 숨겼어요.</p>
        ) : group.cancelRate == null ? (
          <p className={styles.hint}>아직 끝난 예약(방문 · 취소)이 없어요.</p>
        ) : (
          <dl className={`${styles.facts} ${metrics.wide}`}>
            <div>
              <dt>전체</dt>
              <dd>
                {formatRate(group.cancelRate)} ({group.canceled.toLocaleString('ko-KR')} / {decided.toLocaleString('ko-KR')}건)
              </dd>
            </div>
            {CANCEL_REASONS.map(([key, label]) => (
              <div key={key}>
                <dt>{label}</dt>
                <dd>
                  {formatRate(group.cancelRateByReason?.[key] ?? 0)} ({(group.canceledByReason?.[key] ?? 0).toLocaleString('ko-KR')}건)
                </dd>
              </div>
            ))}
          </dl>
        )}
        <p className={styles.hint}>
          전체 기간이에요. 취소율 = 취소 ÷ (방문 + 취소)라서 아직 신청 · 확정 중인 예약은 넣지 않아요. 취소는 수락률 · 재방문율 같은 다른 지표에 들지 않아요.
        </p>
        <Link to="/association/stores">가게별 취소율은 가게 성과 비교 ›</Link>
      </article>
    </section>
  );
}

/** 재방문 묶음 { customers, revisitedCustomers, rate, belowMinimum } 한 줄 */
function describeRevisit(group) {
  if (group.belowMinimum) return BELOW_MINIMUM;
  if (group.rate == null) return '방문한 손님 없음';
  return `${formatRate(group.rate)} (${group.revisitedCustomers}/${group.customers}명)`;
}

/** 인기 연결 TOP 3(C20 top): 숨기지 않은 연결 중 같은 날 연달아 방문한 횟수가 많은 순 */
function TopLinks() {
  const { stores } = useStores();
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', top: [], error: null });
  const state = result.key === reloadCount ? result : { status: 'loading', top: [], error: null };
  const storeName = (id) => stores.find((store) => store.id === id)?.name ?? '가게';

  useEffect(() => {
    let active = true;
    getVisitFlows()
      .then((data) => {
        if (active) setResult({ key: reloadCount, status: 'ready', top: data.top ?? [], error: null });
      })
      .catch((error) => {
        if (active) setResult({ key: reloadCount, status: 'error', top: [], error });
      });
    return () => {
      active = false;
    };
  }, [reloadCount]);

  return (
    <section className={styles.section} aria-labelledby="dash-top">
      <h2 id="dash-top" className={styles.sectionTitle}>
        인기 연결 TOP 3
      </h2>
      <article className={styles.card}>
        {state.status === 'loading' && <p role="status">인기 연결을 불러오고 있어요.</p>}
        {state.status === 'error' && (
          <div role="alert">
            <p>인기 연결을 불러오지 못했어요. {state.error?.message}</p>
            <Button variant="secondary" onClick={() => setReloadCount((count) => count + 1)}>
              다시 불러오기
            </Button>
          </div>
        )}
        {state.status === 'ready' &&
          (state.top.length === 0 ? (
            <p className={styles.hint}>아직 5명 이상이 이어서 방문한 연결이 없어요.</p>
          ) : (
            <ol aria-label="인기 연결(이동 많은 순)">
              {state.top.map((link) => (
                <li key={`${link.fromStoreId}-${link.toStoreId}`}>
                  {storeName(link.fromStoreId)} → {storeName(link.toStoreId)} · 이동 {link.moves.count.toLocaleString('ko-KR')}회
                </li>
              ))}
            </ol>
          ))}
        <p className={styles.hint}>같은 손님이 같은 날 두 가게를 연달아 방문한 횟수예요. 코스 제안 수락과는 다른 기준이에요.</p>
        <Link to="/association/flow">방문 흐름 보기 ›</Link>
      </article>
    </section>
  );
}

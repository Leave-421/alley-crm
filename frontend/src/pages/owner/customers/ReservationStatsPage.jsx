import { useEffect, useState } from 'react';
import { getReservationStats, STATS_PERIODS } from '@/api/reservationStats.js';
import { CANCEL_RATE_REASON_LABELS } from '@/api/storePerformance.js';
import Button from '@/components/Button/Button.jsx';
import metrics from '@/pages/analytics/metrics.module.css';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import CustomerTabs from './CustomerTabs.jsx';

const BELOW_MINIMUM = '5명 미만';
const REASONS = Object.keys(CANCEL_RATE_REASON_LABELS);
const WEEKDAY = new Intl.DateTimeFormat('ko-KR', { timeZone: 'UTC', weekday: 'short' });

/** 0.2 → '20%', null → '—' */
const formatRate = (rate) => (rate == null ? '—' : `${Math.round(rate * 1000) / 10}%`);
const count = (value, unit) => `${Number(value).toLocaleString('ko-KR')}${unit}`;

/** 'YYYY-MM-DD'(포함 날짜) → '11월 24일' / withWeekday면 '11월 24일(월)' */
function formatDate(dateKey, withWeekday = false) {
  const [, m, d] = dateKey.split('-').map(Number);
  const text = `${m}월 ${d}일`;
  return withWeekday ? `${text}(${WEEKDAY.format(new Date(`${dateKey}T00:00:00Z`))})` : text;
}

/**
 * O-14 예약 · 취소 분석(B25, 여유). 기준: 07-screens O-14, FR-ANL-06 · 07, FR-RSV-02, CONTRACTS_API.md 사장님 예약 · 취소 분석(#394).
 * 이번 주 · 이번 달 전환, 예약 수 · 방문 완료 수 · 취소율(전체)과 취소 사유별(손님 취소 · 가게 거절 · 자동 취소) 건수 · 비율, 60일 재방문율(가게 단위).
 * 취소는 다른 지표와 섞지 않는다(FR-ANL-07). 노쇼 상태는 없다(FR-RSV-02). 재방문율은 기간과 관계없는 전체 기간 값이다.
 * 고객 목록(O-04) · 세그먼트 분석(O-06)과 같은 화면의 탭이다(하단 탭 '고객', 07-screens O-14 이동).
 */
export default function ReservationStatsPage() {
  const [period, setPeriod] = useState('week');
  const [reloadCount, setReloadCount] = useState(0);
  const key = `${period}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  const state = result.key === key ? result : { status: 'loading', data: null, error: null };

  useEffect(() => {
    let active = true;
    getReservationStats(key.split('#')[0])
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

  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>예약 · 취소 분석</h1>
        <p className={styles.lead}>우리 가게 예약이 얼마나 방문으로 이어지고, 어떤 이유로 취소됐는지 봐요.</p>
      </header>
      <CustomerTabs />

      <div className={styles.choices} role="group" aria-label="기간">
        {STATS_PERIODS.map((item) => (
          <label key={item.value} className={styles.choice}>
            <input type="radio" name="stats-period" checked={period === item.value} onChange={() => setPeriod(item.value)} />
            {item.label}
          </label>
        ))}
      </div>

      {state.status === 'loading' && <p role="status">예약 · 취소 숫자를 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>예약 · 취소 숫자를 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}
      {state.status === 'ready' && <Stats data={state.data} />}
    </main>
  );
}

function Stats({ data }) {
  const { reservations, revisit } = data;
  const decided = reservations.visited + reservations.canceled;
  return (
    <>
      <section className={styles.section} aria-labelledby="stats-summary">
        <h2 id="stats-summary" className={styles.sectionTitle}>
          {formatDate(data.from, true)} ~ {formatDate(data.to)}
        </h2>
        <article className={styles.card}>
          <dl className={`${styles.facts} ${metrics.wide}`}>
            <div>
              <dt>예약</dt>
              <dd>{count(reservations.total, '건')}</dd>
            </div>
            <div>
              <dt>방문 완료</dt>
              <dd>{count(reservations.visited, '건')}</dd>
            </div>
            <div>
              <dt>취소</dt>
              <dd>{count(reservations.canceled, '건')}</dd>
            </div>
            <div>
              <dt>취소율</dt>
              <dd>{reservations.cancelRate == null ? '아직 끝난 예약이 없어요' : `${formatRate(reservations.cancelRate)} (${count(reservations.canceled, '')} / ${count(decided, '건')})`}</dd>
            </div>
          </dl>
          <p className={styles.hint}>
            예약은 이 기간에 예약 시각이 있는 모든 예약이에요(앞으로 올 예약 포함). 취소율 = 취소 ÷ (방문 완료 + 취소)라서, 아직 신청 · 확정 중인 예약은 넣지 않아요.
          </p>
        </article>
      </section>

      <section className={styles.section} aria-labelledby="stats-reasons">
        <h2 id="stats-reasons" className={styles.sectionTitle}>
          취소 사유별
        </h2>
        <article className={styles.card}>
          {reservations.canceled === 0 ? (
            <p className={styles.hint}>이 기간에 취소된 예약이 없어요.</p>
          ) : (
            <dl className={`${styles.facts} ${metrics.wide}`}>
              {REASONS.map((reason) => (
                <div key={reason}>
                  <dt>{CANCEL_RATE_REASON_LABELS[reason]}</dt>
                  <dd>
                    {count(reservations.canceledByReason?.[reason] ?? 0, '건')} ({formatRate(reservations.cancelRateByReason?.[reason] ?? null)})
                  </dd>
                </div>
              ))}
            </dl>
          )}
          <ul className={styles.hint}>
            <li>가게 거절에는 예약 시각까지 승인하지 않아 자동 거절된 신청도 들어가요.</li>
            <li>자동 취소는 확정된 예약이 예약 시각이 지나도 방문 처리 · 취소 없이 남아 있으면 예약일 다음 날 취소된 거예요. 노쇼 상태는 따로 없어요.</li>
            <li>비율은 위 취소율과 같은 분모(방문 완료 + 취소)로 계산해요.</li>
          </ul>
        </article>
      </section>

      <section className={styles.section} aria-labelledby="stats-revisit">
        <h2 id="stats-revisit" className={styles.sectionTitle}>
          재방문율({data.revisitDays}일)
        </h2>
        <article className={styles.card}>
          <p className={styles.cardTitle}>
            {revisit.belowMinimum ? BELOW_MINIMUM : revisit.rate == null ? '아직 방문한 손님이 없어요' : `${formatRate(revisit.rate)} (${count(revisit.revisitedCustomers, '')} / ${count(revisit.customers, '명')})`}
          </p>
          <p className={styles.hint}>
            우리 가게에 방문 처리된 손님 중 {data.revisitDays}일 안에 다른 날 다시 방문한 비율이에요. 위 기간과 관계없이 전체 기간 값이에요.
          </p>
        </article>
      </section>
    </>
  );
}

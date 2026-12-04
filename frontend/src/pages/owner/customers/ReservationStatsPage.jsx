import { useEffect, useState } from 'react';
import { getReservationStats, STATS_PERIODS } from '@/api/reservationStats.js';
import { CANCEL_RATE_REASON_LABELS } from '@/api/storePerformance.js';
import Button from '@/components/Button/Button.jsx';
import StatusMix from '@/components/StatusMix/StatusMix.jsx';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import dash from '@/pages/association/dashboard/Dashboard.module.css';
import Kpi from '@/pages/association/dashboard/Kpi.jsx';
import CustomerTabs from './CustomerTabs.jsx';

const BELOW_MINIMUM = '5명 미만';
const REASONS = Object.keys(CANCEL_RATE_REASON_LABELS);
const REASON_COLORS = ['#5a2150', '#7c8a3a', '#9b7bd0']; // 상인회 대시보드 취소 사유와 같은 색(버건디 · 올리브 · 장미), 사유 순서 고정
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
 * 이번 주 · 이번 달 전환, 예약 수 · 방문 완료 수 · 취소율(전체)과 취소 사유별(손님 취소 · 가게 측 취소 · 자동 취소) 건수 · 비율, 60일 재방문율(가게 단위).
 * 취소는 다른 지표와 섞지 않는다(FR-ANL-07). 노쇼 상태는 없다(FR-RSV-02). 재방문율은 기간과 관계없는 전체 기간 값이다.
 * 고객 목록(O-04) · 세그먼트 분석(O-06)과 같은 화면의 탭이다(하단 탭 '고객', 07-screens O-14 이동).
 */
export default function ReservationStatsPage() {
  const [period, setPeriod] = useState('week');
  const [reloadCount, setReloadCount] = useState(0);
  const key = `${period}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  const state = result.key === key || (result.status === 'ready' && String(result.key).split('#')[0] === String(key).split('#')[0]) ? result : { status: 'loading', data: null, error: null };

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
  const revisitShown = !revisit.belowMinimum && revisit.rate != null;
  return (
    <>
      {/* 핵심 숫자 타일(상인회 대시보드와 같은 모양): 기간 숫자 3개 + 전체 기간 재방문율 */}
      <section className={styles.section} aria-labelledby="stats-summary">
        <h2 id="stats-summary" className={styles.sectionTitle}>
          {formatDate(data.from, true)} ~ {formatDate(data.to)}
        </h2>
        <ul className={dash.kpis} aria-label="예약 · 취소 핵심 숫자">
          <Kpi label="예약" value={count(reservations.total, '건')} note="앞으로 올 예약 포함" />
          <Kpi label="방문 완료" value={count(reservations.visited, '건')} note="방문 처리된 예약" />
          <Kpi
            label="취소율"
            value={reservations.cancelRate == null ? null : formatRate(reservations.cancelRate)}
            empty="아직 없음"
            note={reservations.cancelRate == null ? '아직 끝난 예약이 없어요.' : `취소 ${count(reservations.canceled, '')} / 끝난 예약 ${count(decided, '건')}`}
          />
          <Kpi
            label={`재방문율(${data.revisitDays}일)`}
            value={revisitShown ? formatRate(revisit.rate) : null}
            empty={revisit.belowMinimum ? BELOW_MINIMUM : '아직 없음'}
            note={`${revisitShown ? `다시 온 손님 ${count(revisit.revisitedCustomers, '')} / ${count(revisit.customers, '명')} · ` : ''}기간과 관계없이 전체 기간`}
          />
        </ul>
        <p className={styles.hint}>
          예약은 이 기간에 예약 시각이 있는 모든 예약이에요. 취소율 = 취소 ÷ (방문 완료 + 취소)라서, 아직 신청 · 확정 중인 예약은 넣지 않아요. 재방문율은 우리 가게에 방문
          처리된 손님 중 {data.revisitDays}일 안에 다른 날 다시 방문한 비율이에요.
        </p>
      </section>

      {reservations.canceled === 0 ? (
        <section className={styles.section} aria-labelledby="stats-reasons">
          <h2 id="stats-reasons" className={styles.sectionTitle}>
            취소 사유별
          </h2>
          <p className={styles.hint}>이 기간에 취소된 예약이 없어요.</p>
        </section>
      ) : (
        // 도넛 = 취소 건을 사유로 나눈 몫, 옆 비율 = 위 취소율과 같은 분모(방문 완료 + 취소)
        <StatusMix
          id="stats-reasons"
          variant="donut"
          title="취소 사유별"
          totalLabel="취소"
          unit="건"
          total={reservations.canceled}
          parts={REASONS.map((reason, index) => ({
            key: reason,
            label: CANCEL_RATE_REASON_LABELS[reason],
            value: reservations.canceledByReason?.[reason] ?? 0,
            color: REASON_COLORS[index],
            shareText: formatRate(reservations.cancelRateByReason?.[reason] ?? null),
          }))}
        >
          <ul className={styles.hint}>
            <li>가게 측 취소에는 사장님이 거절 · 취소한 예약, 승인하지 않아 자동 거절된 신청, 휴업 중이라 자동 취소된 예약이 들어가요.</li>
            <li>자동 취소는 확정된 예약이 예약 시각이 지나도 방문 처리 · 취소 없이 남아 있으면 예약일 다음 날 취소된 거예요. 노쇼 상태는 따로 없어요.</li>
            <li>옆 비율은 위 취소율과 같은 분모(방문 완료 + 취소)로 계산해요.</li>
          </ul>
        </StatusMix>
      )}
    </>
  );
}

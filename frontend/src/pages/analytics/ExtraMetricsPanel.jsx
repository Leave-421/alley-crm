import { useEffect, useState } from 'react';
import { getAssociationExtraMetrics, getOwnerExtraMetrics } from '@/api/extraMetrics.js';
import { STORE_CATEGORY_LABELS } from '@/api/stores.js';
import Button from '@/components/Button/Button.jsx';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import dash from '@/pages/association/dashboard/Dashboard.module.css';
import { Ring } from '@/pages/association/dashboard/DashboardPage.jsx';
import own from './metrics.module.css';

const BELOW_MINIMUM = '5명 미만';
const DAY_LABELS = ['', '월', '화', '수', '목', '금', '토', '일'];
const TOP_SLOTS = 5;

/** 0.0857 → '8.6%', null → '—' */
const formatRate = (rate) => (rate == null ? '—' : `${Math.round(rate * 1000) / 10}%`);
const count = (value, unit) => `${Number(value).toLocaleString('ko-KR')}${unit}`;
const categoryLabel = (value) => STORE_CATEGORY_LABELS[value] ?? value;

/**
 * 추가 지표 · 쿠폰 지표(B22). 기준: FR-ANL-08 · 09, CONTRACTS_API.md C21. 전체 기간, 묶음 숫자만.
 * scope: 'owner'(내 가게) | 'association'(권역). parts로 화면마다 보여 줄 묶음을 고른다.
 * - activity: 가게 클릭 · 추천 노출 · 예약 · 방문(서로 다른 기록, 한 단계로 잇지 않음) · 추천 후 예약 전환율
 * - moves: 확인된 연계 방문 · 업종별 이동 비율
 * - hourly: 시간대별 예약(취소 제외) — 많은 칸 위에서 5개
 * - coupons: 가게 쿠폰(상인회는 권역 가게 쿠폰) · 상인회 쿠폰 행사(상인회만)
 * 숨긴 묶음(belowMinimum)은 '5명 미만'으로 보여 준다(FR-ANL-05). 쿠폰 지표는 가게 간 이동의 대체 지표가 아니다(FR-ANL-09).
 */
export default function ExtraMetricsPanel({ scope, parts }) {
  const [reloadCount, setReloadCount] = useState(0);
  const key = `${scope}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  const state = result.key === key || (result.status === 'ready' && String(result.key).split('#')[0] === String(key).split('#')[0]) ? result : { status: 'loading', data: null, error: null };

  useEffect(() => {
    let active = true;
    const load = key.startsWith('association#') ? getAssociationExtraMetrics : getOwnerExtraMetrics;
    load()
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

  if (state.status === 'loading') return <p role="status">지표를 불러오고 있어요.</p>;
  if (state.status === 'error') {
    return (
      <section className={styles.card} role="alert">
        <p>지표를 불러오지 못했어요. {state.error?.message}</p>
        <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
          다시 불러오기
        </Button>
      </section>
    );
  }
  const data = state.data;
  return (
    <>
      {parts.includes('activity') && <Activity funnel={data.funnel} conversion={data.recommendationConversion} owner={scope === 'owner'} />}
      {parts.includes('moves') && <Moves confirmedMoves={data.confirmedMoves} categoryMoves={data.categoryMoves} scope={scope} />}
      {parts.includes('hourly') && <Hourly cells={data.hourlyReservations} />}
      {parts.includes('coupons') && (
        <>
          <CouponMetrics title={scope === 'association' ? '가게 쿠폰 지표(골목 전체)' : '쿠폰 지표'} metrics={data.storeCoupons} />
          {data.associationCoupons && <CouponMetrics title="상인회 쿠폰 지표" metrics={data.associationCoupons} />}
        </>
      )}
    </>
  );
}

/** 단계별 건수(서로 다른 기록에서 따로 센 숫자) · 추천 후 예약 전환율 */
function Activity({ funnel, conversion, owner }) {
  return (
    <section className={styles.section} aria-labelledby="extra-activity">
      <h2 id="extra-activity" className={styles.sectionTitle}>
        추가 지표
      </h2>
      <article className={`${styles.card} ${own.card}`}>
        <dl className={`${styles.facts} ${own.wide}`}>
          <div>
            <dt>가게 클릭</dt>
            <dd>{count(funnel.clicks, '회')}</dd>
          </div>
          <div>
            <dt>추천 노출</dt>
            <dd>{count(funnel.exposures, '회')}</dd>
          </div>
          <div>
            <dt>예약</dt>
            <dd>{count(funnel.reservations, '건')}</dd>
          </div>
          <div>
            <dt>방문</dt>
            <dd>{count(funnel.visits, '건')}</dd>
          </div>
          <div>
            <dt>추천 후 예약 전환율</dt>
            <dd>
              {conversion.rate == null ? '아직 추천 노출이 없어요' : `${formatRate(conversion.rate)} (${count(conversion.convertedPairs, '')} / ${count(conversion.exposedPairs, '')})`}
            </dd>
          </div>
        </dl>
        <p className={styles.hint}>
          클릭 · 노출 · 예약 · 방문은 서로 다른 기록에서 따로 센 숫자라 한 줄로 이어지는 단계가 아니에요.{' '}
          {owner ? '전환율은 우리 가게가 추천 카드에 보인 사람 중 우리 가게에 예약을 신청한 비율이에요' : '전환율은 추천 카드를 본 사람 중 추천받은 가게에 예약을 신청한 비율이에요'}(전체 기간).
        </p>
      </article>
    </section>
  );
}

/** 확인된 연계 방문(같은 날 연달아 방문 처리) · 업종별 이동 비율 */
function Moves({ confirmedMoves, categoryMoves, scope }) {
  const shown = categoryMoves.filter((move) => !move.belowMinimum).sort((a, b) => b.moves - a.moves);
  const rest = categoryMoves.length - Math.min(shown.length, TOP_SLOTS);
  return (
    <section className={styles.section} aria-labelledby="extra-moves">
      <h2 id="extra-moves" className={styles.sectionTitle}>
        연계 방문
      </h2>
      <article className={`${styles.card} ${own.card}`}>
        <dl className={`${styles.facts} ${own.wide}`}>
          <div>
            <dt>확인된 연계 방문</dt>
            <dd>{confirmedMoves.belowMinimum ? BELOW_MINIMUM : count(confirmedMoves.count, '건')}</dd>
          </div>
        </dl>
        {categoryMoves.length === 0 ? (
          <p className={styles.hint}>아직 업종 사이 이동이 없어요.</p>
        ) : shown.length === 0 ? (
          <p className={styles.hint}>업종별 이동은 모두 {BELOW_MINIMUM}이라 숫자를 숨겼어요.</p>
        ) : (
          <>
            <p className={styles.muted}>업종별 이동 비율(많은 순)</p>
            <ol className={own.list} aria-label="업종별 이동 비율(많은 순)">
              {shown.slice(0, TOP_SLOTS).map((move) => (
                <li key={`${move.fromCategory}-${move.toCategory}`}>
                  {categoryLabel(move.fromCategory)} → {categoryLabel(move.toCategory)}: {count(move.moves, '건')} ({formatRate(move.ratio)})
                </li>
              ))}
            </ol>
            {rest > 0 && <p className={styles.hint}>그 밖의 업종 연결 {rest}개는 적거나 {BELOW_MINIMUM}이라 줄였어요.</p>}
          </>
        )}
        <p className={styles.hint}>
          같은 손님이 같은 날 연달아 방문 처리된 두 가게예요{scope === 'owner' ? '(우리 가게가 출발이나 도착인 이동)' : ''}. 코스 제안 수락과는 다른 기준이에요.
        </p>
      </article>
    </section>
  );
}

/** 시간대별 예약(예약 시작 시각, 취소 제외): 숨기지 않은 칸 중 많은 순 위에서 5개 */
function Hourly({ cells }) {
  const shown = cells.filter((cell) => !cell.belowMinimum).sort((a, b) => b.reservations - a.reservations || a.dayOfWeek - b.dayOfWeek || a.hour - b.hour);
  const hidden = cells.length - shown.length;
  return (
    <section className={styles.section} aria-labelledby="extra-hourly">
      <h2 id="extra-hourly" className={styles.sectionTitle}>
        시간대별 예약
      </h2>
      <article className={`${styles.card} ${own.card}`}>
        {shown.length === 0 ? (
          <p className={styles.hint}>{hidden > 0 ? `모든 칸이 ${BELOW_MINIMUM}이라 숫자를 숨겼어요.` : '아직 예약이 없어요.'}</p>
        ) : (
          <ol className={own.list} aria-label="예약이 많은 시간대">
            {shown.slice(0, TOP_SLOTS).map((cell) => (
              <li key={`${cell.dayOfWeek}-${cell.hour}`}>
                {DAY_LABELS[cell.dayOfWeek]}요일 {cell.hour}시: {count(cell.reservations, '건')}
              </li>
            ))}
          </ol>
        )}
        <p className={styles.hint}>
          예약이 많은 요일 · 시간대 위에서 {TOP_SLOTS}개예요. 취소된 예약은 넣지 않아요.{hidden > 0 && shown.length > 0 ? ` ${BELOW_MINIMUM}인 칸 ${hidden}개는 숨겼어요.` : ''}
        </p>
      </article>
    </section>
  );
}

/** 쿠폰 지표: 다운로드 · 예약 적용률 · 만료율 · 적용 예약의 방문 완료율 · 사용 완료 */
function CouponMetrics({ title, metrics }) {
  return (
    <section className={styles.section} aria-label={title}>
      <h2 className={styles.sectionTitle}>{title}</h2>
      <article className={`${styles.card} ${own.card}`}>
        {metrics.belowMinimum ? (
          <p className={styles.hint}>쿠폰을 받은 손님이 {BELOW_MINIMUM}이라 숫자를 숨겼어요.</p>
        ) : metrics.downloads === 0 ? (
          <p className={styles.hint}>아직 받아 간 쿠폰이 없어요.</p>
        ) : (
          <>
            {/* 받은 · 사용 장수(큰 숫자) + 비율 링 셋(대시보드 쿠폰 칸과 같은 모양) */}
            <dl className={dash.mini}>
              <div>
                <dt>다운로드</dt>
                <dd>{count(metrics.downloads, '장')}</dd>
              </div>
              <div>
                <dt>사용 완료</dt>
                <dd>{count(metrics.used, '장')}</dd>
              </div>
            </dl>
            <ul className={dash.rings} aria-label={`${title} 비율`}>
              <Ring label="예약 적용률" rate={metrics.applyRate} tone="toneB" sub={count(metrics.applied, '장')} />
              <Ring label="적용 예약의 방문 완료율" rate={metrics.visitCompletionRate} tone="toneA" sub={count(metrics.appliedVisited, '건')} />
              <Ring label="만료율" rate={metrics.expireRate} tone="toneC" sub={count(metrics.expired, '장')} />
            </ul>
          </>
        )}
        <p className={styles.hint}>전체 기간이에요. 받은 장수로 세서 여러 번 눌러도 늘지 않고, 가게 사이 이동을 대신 보여 주는 숫자가 아니에요.</p>
      </article>
    </section>
  );
}

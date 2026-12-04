import { useEffect, useState } from 'react';
import { getAssociationExtraMetrics, getOwnerExtraMetrics } from '@/api/extraMetrics.js';
import { STORE_CATEGORY_LABELS } from '@/api/stores.js';
import Button from '@/components/Button/Button.jsx';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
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
 * - hourly: 시간대별 예약(취소 제외) — 요일을 합친 하루 곡선 + 요일별 합계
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

/**
 * 추가 지표: 단위별로 묶은 숫자 띠(추천 · 클릭 = 회, 예약 · 방문 = 건) + 추천 후 예약 전환 문장 한 줄과 가로 막대.
 * 단위와 기록이 서로 달라 숫자끼리 막대로 비교하지 않는다. 막대는 '추천 카드를 본 번수 중 예약한 번수' 한 가지만 그린다.
 */
function Activity({ funnel, conversion, owner }) {
  const groups = [
    { label: '추천 · 클릭', unit: '회', items: [['추천 노출', funnel.exposures], ['가게 클릭', funnel.clicks]] },
    { label: '예약 · 방문', unit: '건', items: [['예약', funnel.reservations], ['방문', funnel.visits]] },
  ];
  const hasRate = conversion.rate != null;
  return (
    <section className={styles.section} aria-labelledby="extra-activity">
      <h2 id="extra-activity" className={styles.sectionTitle}>
        추가 지표
      </h2>
      <article className={`${styles.card} ${own.card} ${own.tones}`}>
        <div className={own.strip}>
          {groups.map((group) => (
            <dl key={group.label} className={own.stripGroup} aria-label={group.label}>
              <p className={own.bracket}>{group.label}</p>
              <div className={own.stripNumbers}>
                {group.items.map(([label, value]) => (
                  <div key={label}>
                    <dd>
                      {count(value, '')}
                      <small>{group.unit}</small>
                    </dd>
                    <dt>{label}</dt>
                  </div>
                ))}
              </div>
            </dl>
          ))}
        </div>

        <div className={own.conversion}>
          <h3 className={own.conversionTitle}>추천 후 예약 전환율</h3>
          {hasRate ? (
            <>
              <p className={own.conversionLine}>
                <strong>{formatRate(conversion.rate)}</strong> ({count(conversion.convertedPairs, '')} / {count(conversion.exposedPairs, '')}){' '}
                <span>
                  {conversion.rate > 0 ? `추천 약 ${Math.round(1 / conversion.rate)}번에 1번 예약으로 이어졌어요.` : '아직 예약으로 이어진 추천이 없어요.'}
                </span>
              </p>
              <div className={own.conversionBar} role="img" aria-label={`추천 ${conversion.exposedPairs}번 중 ${conversion.convertedPairs}번 예약`}>
                <span style={{ width: `${Math.max(0.8, conversion.rate * 100)}%` }} />
              </div>
            </>
          ) : (
            <p className={own.conversionLine}>
              <span>아직 추천 노출이 없어요.</span>
            </p>
          )}
        </div>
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

/** 곡선 한 점의 x 위치(0~100%). 첫 시각이 왼쪽 끝, 마지막 시각이 오른쪽 끝 */
const curveX = (index, last) => (last === 0 ? 50 : (index / last) * 100);

/** 시간대별 예약(예약 시작 시각, 취소 제외): 요일을 합친 하루 곡선 + 요일별 합계. 5명 미만 칸은 빼고 센다 */
function Hourly({ cells }) {
  const shown = cells.filter((cell) => !cell.belowMinimum);
  const hidden = cells.length - shown.length;
  const firstHour = Math.min(...shown.map((cell) => cell.hour));
  const lastHour = Math.max(...shown.map((cell) => cell.hour));
  const hours = shown.length === 0 ? [] : Array.from({ length: lastHour - firstHour + 1 }, (_, i) => firstHour + i);
  const byHour = hours.map((hour) => shown.filter((cell) => cell.hour === hour).reduce((sum, cell) => sum + cell.reservations, 0));
  const byDay = DAY_LABELS.map((_, day) => shown.filter((cell) => cell.dayOfWeek === day).reduce((sum, cell) => sum + cell.reservations, 0));
  const peakIndex = byHour.indexOf(Math.max(...byHour));
  const bestDay = byDay.indexOf(Math.max(...byDay));
  const maxDay = Math.max(1, ...byDay);
  // 점 사이를 부드럽게 잇되 점 사이에서 값을 넘지 않는 곡선(단조 3차 보간)
  const last = hours.length - 1;
  const peak = Math.max(1, ...byHour);
  const point = (value, index) => [curveX(index, last), 100 - (value / peak) * 100];
  const ys = byHour.map((value, index) => point(value, index)[1]);
  const slope = (i) => {
    if (i === 0 || i === last) return 0;
    const before = ys[i] - ys[i - 1];
    const after = ys[i + 1] - ys[i];
    return before * after <= 0 ? 0 : (2 * before * after) / (before + after);
  };
  const line = ys.reduce((path, y, i) => {
    const x = curveX(i, last);
    if (i === 0) return `M ${x} ${y}`;
    const px = curveX(i - 1, last);
    return `${path} C ${px + (x - px) / 3} ${ys[i - 1] + slope(i - 1) / 3}, ${x - (x - px) / 3} ${y - slope(i) / 3}, ${x} ${y}`;
  }, '');
  return (
    <section className={styles.section} aria-labelledby="extra-hourly">
      <h2 id="extra-hourly" className={styles.sectionTitle}>
        시간대별 예약
      </h2>
      <article className={`${styles.card} ${own.card} ${own.tones}`}>
        {shown.length === 0 ? (
          <p className={styles.hint}>{hidden > 0 ? `모든 칸이 ${BELOW_MINIMUM}이라 숫자를 숨겼어요.` : '아직 예약이 없어요.'}</p>
        ) : (
          <>
            <p className={own.lead}>
              예약은 <strong>{hours[peakIndex]}시</strong>({count(byHour[peakIndex], '건')})에 가장 몰리고, 요일은 <strong>{DAY_LABELS[bestDay]}요일</strong>({count(byDay[bestDay], '건')})이 가장 많아요.
            </p>
            <div className={own.curve} role="img" aria-label={`${hours[0]}시부터 ${hours[last]}시까지 시간대별 예약 건수, 가장 많은 시각은 ${hours[peakIndex]}시`}>
              <svg viewBox="0 0 100 100" preserveAspectRatio="none" className={own.curveSvg} aria-hidden="true">
                <path d={`${line} L 100 100 L 0 100 Z`} className={own.curveArea} />
                <path d={line} className={own.curveLine} vectorEffect="non-scaling-stroke" />
              </svg>
              <span className={own.curvePeak} style={{ left: `${curveX(peakIndex, last)}%` }}>
                <i style={{ top: `${point(byHour[peakIndex], peakIndex)[1]}%` }} />
                <b style={{ top: `${point(byHour[peakIndex], peakIndex)[1]}%` }}>{count(byHour[peakIndex], '건')}</b>
              </span>
              {hours.map((hour, index) =>
                hour % 2 === 0 ? (
                  <span key={hour} className={own.curveTick} style={{ left: `${curveX(index, last)}%` }}>
                    {hour}시
                  </span>
                ) : null,
              )}
            </div>
            <ol className={own.days} aria-label="요일별 예약 합계">
              {DAY_LABELS.slice(1).map((label, index) => (
                <li key={label} className={index + 1 === bestDay ? `${own.dayChip} ${own.dayBest}` : own.dayChip}>
                  <span className={own.dayName}>{label}</span>
                  <span className={own.dayTotal}>{count(byDay[index + 1], '건')}</span>
                  <span className={own.dayBar} aria-hidden="true">
                    <span style={{ width: `${(byDay[index + 1] / maxDay) * 100}%` }} />
                  </span>
                </li>
              ))}
            </ol>
          </>
        )}
        <p className={styles.hint}>
          모든 요일의 예약을 시작 시각별로 더한 값이에요. 취소된 예약은 넣지 않아요.{hidden > 0 && shown.length > 0 ? ` ${BELOW_MINIMUM}인 칸 ${hidden}개는 뺐어요.` : ''}
        </p>
      </article>
    </section>
  );
}

/** 쿠폰 지표: 다운로드 · 예약 적용률 · 만료율 · 적용 예약의 방문 완료율 · 사용 완료 */
/** 비율 한 줄: 이름 · 큰 비율(건수는 괄호) · 얇은 막대 · 무엇의 비율인지 설명 */
function RateRow({ label, rate, amount, note, tone }) {
  return (
    <li className={`${own.rate} ${own[tone]}`}>
      <div className={own.rateHead}>
        <span className={own.rateLabel}>{label}</span>
        <span className={own.rateValue}>
          <strong>{formatRate(rate)}</strong>
          {rate != null && <small>({amount})</small>}
        </span>
      </div>
      <div className={own.rateTrack} role="img" aria-label={`${label} ${formatRate(rate)}`}>
        <span style={{ width: `${rate == null ? 0 : Math.max(rate > 0 ? 1.5 : 0, rate * 100)}%` }} />
      </div>
      <p className={own.rateNote}>{note}</p>
    </li>
  );
}

function CouponMetrics({ title, metrics }) {
  return (
    <section className={styles.section} aria-label={title}>
      <h2 className={styles.sectionTitle}>{title}</h2>
      <article className={`${styles.card} ${own.card} ${own.tones}`}>
        {metrics.belowMinimum ? (
          <p className={styles.hint}>쿠폰을 받은 손님이 {BELOW_MINIMUM}이라 숫자를 숨겼어요.</p>
        ) : metrics.downloads === 0 ? (
          <p className={styles.hint}>아직 받아 간 쿠폰이 없어요.</p>
        ) : (
          <>
            {/* 받은 · 사용 장수는 가운데가 뜯기는 쿠폰 모양 티켓에, 비율은 문장 + 막대 세 줄로 */}
            <dl className={own.ticket}>
              <div>
                <dd>
                  {count(metrics.downloads, '')}
                  <small>장</small>
                </dd>
                <dt>다운로드</dt>
              </div>
              <div>
                <dd>
                  {count(metrics.used, '')}
                  <small>장</small>
                </dd>
                <dt>사용 완료</dt>
              </div>
            </dl>
            <ul className={own.rates} aria-label={`${title} 비율`}>
              <RateRow label="예약 적용률" rate={metrics.applyRate} amount={count(metrics.applied, '장')} note="받은 쿠폰 중 예약에 적용된 비율이에요." tone="toneB" />
              <RateRow label="방문 완료율" rate={metrics.visitCompletionRate} amount={count(metrics.appliedVisited, '건')} note="적용된 예약 중 방문까지 이어진 비율이에요." tone="toneA" />
              <RateRow label="만료율" rate={metrics.expireRate} amount={count(metrics.expired, '장')} note="받은 쿠폰 중 기한이 지나 사라진 비율이에요." tone="toneC" />
            </ul>
          </>
        )}
        <p className={styles.hint}>전체 기간이에요. 받은 장수로 세서 여러 번 눌러도 늘지 않고, 가게 사이 이동을 대신 보여 주는 숫자가 아니에요.</p>
      </article>
    </section>
  );
}

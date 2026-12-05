import { motion } from 'motion/react';
import { RESERVATION_STATUS_LABELS } from '@/api/ownerReservations.js';
import AnimatedNumber from '@/components/Motion/AnimatedNumber.jsx';
import { formatTime } from './reservationFormat.js';
import styles from './DayTimeline.module.css';

const STATUSES = ['confirmed', 'visited', 'canceled']; // 숫자 칸 순서. D28(#460)부터 신청(requested) 단계가 없다
const STACK_FROM_TOP = ['canceled', 'confirmed', 'visited']; // 막대 위부터 그리는 순서 — 진한 방문이 바닥에 깔린다
const MIN_SPAN_HOURS = 6; // 예약이 몰려 있어도 축은 이만큼은 보여 준다

/** '17:30' → 1050(분) */
const minutesOf = (instant) => {
  const [h, m] = formatTime(instant).split(':').map(Number);
  return h * 60 + m;
};

const hourLabel = (minutes) => `${String(Math.floor(minutes / 60)).padStart(2, '0')}시`;

/**
 * O-01 하루 흐름(CRM 요약): 상태별 건수 큰 숫자 칸 + 시간대별 막대(한 시간 칸, 상태별로 쌓음).
 * 예약이 한 시간에 몰려도 막대 높이만 달라져 카드 밖으로 넘치지 않는다. 가장 많은 시간 칸이 막대 높이 끝이다.
 * 막대 조각은 상태마다 모양도 달라(짙은 채움 · 옅은 채움 · 점선 빈 칸) 색만으로 읽지 않는다(NFR-11).
 * 시간 축은 그날 예약의 처음 ~ 끝 시각(최소 6시간). 이미 받은 그날 예약 목록(items)만 쓰고 새 요청은 하지 않는다.
 */
export default function DayTimeline({ items, nowMs, isToday }) {
  if (items.length === 0) return null;
  const counts = Object.fromEntries(STATUSES.map((status) => [status, items.filter((item) => item.status === status).length]));
  const times = items.map((item) => minutesOf(item.startAt));
  let start = Math.floor(Math.min(...times) / 60) * 60;
  let end = Math.ceil((Math.max(...times) + 1) / 60) * 60;
  if (end - start < MIN_SPAN_HOURS * 60) {
    const pad = (MIN_SPAN_HOURS * 60 - (end - start)) / 2;
    start = Math.max(0, Math.floor((start - pad) / 60) * 60);
    end = Math.min(24 * 60, start + MIN_SPAN_HOURS * 60);
  }
  const now = isToday ? minutesOf(nowMs) : null;

  // 한 시간 칸마다 상태별로 묶는다. first: 막대를 누르면 갈 그 시간 첫 예약
  const sorted = [...items].sort((a, b) => Date.parse(a.startAt) - Date.parse(b.startAt));
  const buckets = [];
  for (let m = start; m < end; m += 60) {
    const inHour = sorted.filter((item) => {
      const t = minutesOf(item.startAt);
      return t >= m && t < m + 60;
    });
    const byStatus = Object.fromEntries(STATUSES.map((status) => [status, inHour.filter((item) => item.status === status).length]));
    buckets.push({ minutes: m, total: inHour.length, byStatus, first: inHour[0] ?? null });
  }
  // 막대 높이 끝: 가장 많은 시간 칸. 예약이 몇 건뿐인 날 1건이 꽉 찬 막대로 보이지 않게 최소 4건 기준
  const peak = Math.max(4, ...buckets.map((bucket) => bucket.total));

  return (
    <section className={styles.card} aria-labelledby="day-flow">
      <div className={styles.head}>
        <h2 id="day-flow" className={styles.title}>
          하루 흐름
        </h2>
      </div>

      {/* 상태별 건수: 큰 숫자 칸(칸의 점 모양이 아래 막대 조각과 같다) */}
      <ul className={styles.counts} aria-label="상태별 예약 수">
        {STATUSES.map((status, i) => (
          <motion.li
            key={status}
            className={styles[`tile_${status}`]}
            initial={{ opacity: 0, y: 14 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.45, delay: i * 0.06, ease: [0.22, 1, 0.36, 1] }}
          >
            <span className={styles.tileLabel}>
              <span className={`${styles.dot} ${styles[status]}`} aria-hidden="true" />
              {RESERVATION_STATUS_LABELS[status]}
            </span>
            <strong className={styles.tileCount}>
              <AnimatedNumber value={counts[status]} />
              <small>건</small>
            </strong>
          </motion.li>
        ))}
      </ul>

      {/* 시간대별 막대: 누르면 그 시간 첫 예약 카드로 */}
      <div className={styles.chart}>
        <div className={styles.bars} style={{ gridTemplateColumns: `repeat(${buckets.length}, minmax(0, 1fr))` }}>
          {buckets.map((bucket, i) => {
            const summary = STATUSES.filter((status) => bucket.byStatus[status] > 0)
              .map((status) => `${RESERVATION_STATUS_LABELS[status]} ${bucket.byStatus[status]}`)
              .join(' · ');
            const label = `${hourLabel(bucket.minutes)} ${bucket.total}건${summary ? ` (${summary})` : ''}`;
            const stack = (
              <>
                {bucket.total > 0 && <span className={styles.columnCount}>{bucket.total}</span>}
                <motion.span
                  className={styles.columnStack}
                  style={{ height: `${(bucket.total / peak) * 100}%`, originY: 1 }}
                  initial={{ scaleY: 0 }}
                  animate={{ scaleY: 1 }}
                  transition={{ duration: 0.5, delay: 0.15 + i * 0.03, ease: [0.22, 1, 0.36, 1] }}
                >
                  {STACK_FROM_TOP.map(
                    (status) =>
                      bucket.byStatus[status] > 0 && (
                        <span key={status} className={`${styles.seg} ${styles[`seg_${status}`]}`} style={{ flexGrow: bucket.byStatus[status] }} />
                      ),
                  )}
                </motion.span>
              </>
            );
            return (
              <div key={bucket.minutes} className={styles.slot}>
                {bucket.first ? (
                  <a className={styles.column} href={`#reservation-${bucket.first.id}`} aria-label={label} title={label}>
                    {stack}
                  </a>
                ) : (
                  <div className={styles.column} title={label}>
                    {stack}
                  </div>
                )}
                <span className={styles.hour} aria-hidden="true">
                  {hourLabel(bucket.minutes)}
                </span>
              </div>
            );
          })}
        </div>
        {now != null && now >= start && now <= end && (
          <motion.span
            className={styles.now}
            style={{ left: `${((now - start) / (end - start)) * 100}%`, originY: 0 }}
            initial={{ scaleY: 0 }}
            animate={{ scaleY: 1 }}
            transition={{ duration: 0.5, delay: 0.2, ease: 'easeOut' }}
            aria-label={`지금 ${formatTime(nowMs)}`}
          />
        )}
      </div>
    </section>
  );
}

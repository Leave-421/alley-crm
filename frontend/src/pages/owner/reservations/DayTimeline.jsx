import { motion } from 'motion/react';
import { RESERVATION_STATUS_LABELS } from '@/api/ownerReservations.js';
import AnimatedNumber from '@/components/Motion/AnimatedNumber.jsx';
import { formatTime } from './reservationFormat.js';
import styles from './DayTimeline.module.css';

const STATUSES = ['confirmed', 'visited', 'canceled']; // 막대 · 범례 순서. D28(#460)부터 신청(requested) 단계가 없다
const MIN_SPAN_HOURS = 6; // 예약이 몰려 있어도 축은 이만큼은 보여 준다

/** '17:30' → 1050(분) */
const minutesOf = (instant) => {
  const [h, m] = formatTime(instant).split(':').map(Number);
  return h * 60 + m;
};

/**
 * O-01 하루 흐름(CRM 요약): 상태별 건수 큰 숫자 칸 + 시간 축 위 예약 점.
 * 점은 상태마다 모양도 달라(채움 · 테두리 · 빈 원) 색만으로 읽지 않는다(NFR-11). 시간 축은 그날 예약의 처음 ~ 끝 시각(최소 6시간).
 * 이미 받은 그날 예약 목록(items)만 쓰고 새 요청은 하지 않는다.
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
  const at = (minutes) => `${((minutes - start) / (end - start)) * 100}%`;
  const hours = [];
  for (let m = start; m <= end; m += 60) hours.push(m);
  const now = isToday ? minutesOf(nowMs) : null;
  // 같은 시각 예약은 위아래로 비껴 놓는다
  const seen = new Map();
  const dots = [...items]
    .sort((a, b) => Date.parse(a.startAt) - Date.parse(b.startAt))
    .map((item) => {
      const minutes = minutesOf(item.startAt);
      const lane = seen.get(minutes) ?? 0;
      seen.set(minutes, lane + 1);
      return { item, minutes, lane };
    });

  return (
    <section className={styles.card} aria-labelledby="day-flow">
      <div className={styles.head}>
        <h2 id="day-flow" className={styles.title}>
          하루 흐름
        </h2>
      </div>

      {/* 상태별 건수: 큰 숫자 칸(칸 바탕 · 점 모양이 아래 시간 축의 점과 같다) */}
      <ul className={styles.counts} aria-label="상태별 예약 수">
        {STATUSES.map((status, i) => (
          <motion.li
            key={status}
            className={styles[`tile_${status}`]}
            initial={{ opacity: 0, y: 14 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{
              duration: 0.45,
              delay: i * 0.06,
              ease: [0.22, 1, 0.36, 1],
            }}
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

      {/* 시간 축: 시각 눈금 · 지금 선 · 예약 점(누르면 그 예약 카드로) */}
      <div className={styles.axis}>
        {hours.map((m) => (
          <span key={m} className={styles.tick} style={{ left: at(m) }}>
            <span>{String(Math.floor(m / 60)).padStart(2, '0')}시</span>
          </span>
        ))}
        {now != null && now >= start && now <= end && (
          <motion.span
            className={styles.now}
            style={{ left: at(now), originY: 0 }}
            initial={{ scaleY: 0 }}
            animate={{ scaleY: 1 }}
            transition={{ duration: 0.5, delay: 0.2, ease: 'easeOut' }}
            aria-label={`지금 ${formatTime(nowMs)}`}
          />
        )}
        {dots.map(({ item, minutes, lane }) => (
          <motion.a
            key={item.id}
            initial={{ scale: 0, opacity: 0 }}
            animate={{ scale: 1, opacity: 1 }}
            whileHover={{ scale: 1.3 }}
            whileFocus={{ scale: 1.3 }}
            transition={{
              type: 'spring',
              stiffness: 420,
              damping: 22,
              delay: 0.25 + ((minutes - start) / (end - start)) * 0.5,
            }}
            href={`#reservation-${item.id}`}
            className={`${styles.dot} ${styles.pin} ${styles[item.status]}`}
            style={{ left: at(minutes), top: `${18 + lane * 14}px` }}
            aria-label={`${formatTime(item.startAt)} ${item.maskedName ?? '손님'} ${item.partySize}명 · ${RESERVATION_STATUS_LABELS[item.status] ?? item.status}`}
            title={`${formatTime(item.startAt)} · ${item.partySize}명 · ${RESERVATION_STATUS_LABELS[item.status] ?? item.status}`}
          />
        ))}
      </div>
    </section>
  );
}

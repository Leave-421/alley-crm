import { useEffect, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { getClock } from '@/api/demoClock.js';
import { getOwnerReservations } from '@/api/ownerReservations.js';
import Button from '@/components/Button/Button.jsx';
import DayTimeline from './DayTimeline.jsx';
import ReservationCard from './ReservationCard.jsx';
import { RESERVATION_RELOAD_TYPES, STREAM_STATUS, useOwnerNotificationStream } from './useOwnerNotificationStream.js';
import { addDays, formatDayLabel, formatTime, isDateKey, toDateKey } from './reservationFormat.js';
import styles from './OwnerReservations.module.css';
import Chevron from '@/components/Chevron/Chevron.jsx';
import { AnimatePresence, MotionConfig, motion } from 'motion/react';
import AnimatedNumber from '@/components/Motion/AnimatedNumber.jsx';
import ArrowLink from '@/components/ArrowLink/ArrowLink.jsx';

/** 실시간 알림 종류별 안내(C15 RESERVATION_RELOAD_TYPES). D28(#460)부터 새 예약 · 변경은 바로 확정된 뒤 알림이 온다 */
const REALTIME_NOTICES = {
  reservation_booked: '새 예약이 들어왔어요(바로 확정). 목록을 새로 불러왔어요.',
  reservation_changed: '손님이 예약을 바꿨어요. 목록을 새로 불러왔어요.',
  reservation_canceled: '예약이 취소됐어요. 목록을 새로 불러왔어요.',
  delay_reported: '손님이 늦는다고 알려 왔어요. 목록을 새로 불러왔어요.',
};

/** 실시간 연결 상태 글자(색만으로 나누지 않음, NFR-11) */
const STREAM_LABELS = {
  [STREAM_STATUS.CONNECTING]: '실시간 연결 중…',
  [STREAM_STATUS.OPEN]: '● 새 예약을 실시간으로 받고 있어요',
  [STREAM_STATUS.RECONNECTING]: '○ 실시간 연결이 끊겨 다시 연결하는 중이에요. 새로 고침하면 최신 목록을 볼 수 있어요.',
  [STREAM_STATUS.CLOSED]: '○ 실시간으로 받지 못하고 있어요. 새로 고침하면 최신 목록을 볼 수 있어요.',
};

const AUTO_RULES = '확정 예약은 예약일 다음 날까지 방문 처리나 취소가 없으면 자동 취소돼요(환불 없음).';

/**
 * 서버 기준 '지금'. 시연 도구가 켜진 서버는 시각을 앞당길 수 있어서(D18) 서버 시각을 먼저 묻고,
 * 시연 도구가 꺼져 있으면(404) 기기 시각을 쓴다.
 */
function useServerNow() {
  const [nowMs, setNowMs] = useState(null);
  useEffect(() => {
    let active = true;
    getClock()
      .then((clock) => Date.parse(clock.now))
      .catch(() => Date.now())
      .then((ms) => {
        if (active) setNowMs(Number.isNaN(ms) ? Date.now() : ms);
      });
    return () => {
      active = false;
    };
  }, []);
  return nowMs;
}

/**
 * O-01 예약 관리(B6): 날짜별 예약 목록과 상태(확정 · 방문 · 취소 + 사유), '추천으로 왔어요' 여부.
 * 기준: 07-screens O-01, FR-RSV-02 · 03 · 04, FR-CUS-05, CONTRACTS_API.md 「사장님 예약 (D3 · D4)」.
 * D28(#460): 새 예약 · 변경은 바로 확정돼 승인 · 거절이 없다. 카드에서 방문 처리 · 쿠폰 사용 확인(B8)과,
 * 예약 시각 전 확정 예약의 사장님 취소(사유 필수, 가게 측 취소)를 한다. 실시간 반영 · 지연 표시는 B9.
 */
export default function OwnerReservationsPage() {
  const nowMs = useServerNow();
  const [searchParams, setSearchParams] = useSearchParams();
  const todayKey = nowMs === null ? null : toDateKey(nowMs);
  const requested = searchParams.get('date');
  const dateKey = isDateKey(requested) ? requested : todayKey;

  const [reloadCount, setReloadCount] = useState(0);
  // 응답은 어느 요청(날짜 + 다시 불러오기 횟수)의 결과인지와 같이 둔다. 지금 요청의 결과가 아니면 불러오는 중이다.
  const requestKey = dateKey ? `${dateKey}#${reloadCount}` : null;
  const [result, setResult] = useState({ key: null, status: 'ready', items: [], referralFeeRate: null, error: null });
  // 새 응답이 오기 전에는 직전 결과를 그대로 둔다(화면이 비었다 다시 차는 깜빡임 방지)
  const stale = result.key !== requestKey;
  const state = !stale || (result.key && result.status === 'ready') ? result : { status: 'loading', items: [], referralFeeRate: null, error: null };
  const shownDateKey = result.key ? result.key.split('#')[0] : dateKey;
  // 날짜를 넘기는 중에만 앞 날짜 카드를 흐리게 · 누를 수 없게. 같은 날 다시 불러오기(실시간 알림)는 입력 중인 카드를 건드리지 않는다
  const dateChanging = stale && shownDateKey !== dateKey;

  useEffect(() => {
    if (!requestKey) return undefined;
    let active = true; // 날짜를 빨리 넘기면 늦게 온 앞 날짜 응답을 버린다
    getOwnerReservations(requestKey.split('#')[0])
      .then((response) => {
        if (active) setResult({ key: requestKey, status: 'ready', items: response.items, referralFeeRate: response.referralFeeRate ?? null, error: null });
      })
      .catch((error) => {
        if (active) setResult({ key: requestKey, status: 'error', items: [], referralFeeRate: null, error });
      });
    return () => {
      active = false;
    };
  }, [requestKey]);

  const [notice, setNotice] = useState(null);

  // 새 예약 · 변경 완료 · 취소 · 지연 입력을 새로 고침 없이 받는다(B9, FR-NTF-01 · NFR-05, C15 SSE).
  // 알림이 오면 보고 있는 날짜의 목록을 다시 불러온다(계약 C15 '예약 목록을 다시 불러오면 된다').
  // 다시 연결되면 끊긴 동안 놓친 예약이 있을 수 있어 같은 목록을 한 번 다시 불러온다(F6 #589, 계약 C15 하트비트).
  const streamStatus = useOwnerNotificationStream(
    (notification) => {
      if (!RESERVATION_RELOAD_TYPES.includes(notification.type)) return;
      setNotice(REALTIME_NOTICES[notification.type]);
      setReloadCount((count) => count + 1);
    },
    () => setReloadCount((count) => count + 1),
  );

  function moveTo(nextKey) {
    setNotice(null);
    setSearchParams(nextKey === todayKey ? {} : { date: nextKey });
  }

  // 마지막으로 옮기라고 한 날짜. setSearchParams는 함수로 넘겨도 그린 때의 주소를 기준으로 해서,
  // 화면이 다시 그려지기 전에 여러 번 누르면 한 칸만 움직인다(#241). 화면 날짜가 바뀌면(뒤로 가기 포함) 맞춰 둔다.
  const requestedDateRef = useRef(dateKey);
  useEffect(() => {
    requestedDateRef.current = dateKey;
  }, [dateKey]);

  /** 날짜를 days만큼 옮긴다. 빠르게 여러 번 눌러도 누른 만큼 움직인다. */
  function moveBy(days) {
    const nextKey = addDays(requestedDateRef.current ?? dateKey, days);
    requestedDateRef.current = nextKey;
    moveTo(nextKey);
  }

  /**
   * 사장님 취소(D28) · 방문 처리(B8) 결과를 목록에 반영한다. 응답 Reservation에는 손님 이름 · 회원 여부가 없어
   * 상태 · 취소 사유 · 방문 · 쿠폰 · 소개 확정 칸만 바꾼다(취소면 쿠폰은 적용 취소라 null, 쿠폰 사용 확인이면 쿠폰이 used). reservation 없이 부르면 안내만 한다.
   */
  function handleDecided(reservation, message) {
    setNotice(message);
    if (!reservation) return;
    // cancelDetail · refundAmount(D30 #540): 취소 표시 · 실제 환불액도 응답 그대로 반영한다
    const { id, status, cancelReason, cancelDetail = null, cancelNote = null, refundAmount = null, visitAmount = null, visitedAt = null, coupon = null, referralConfirmed = false, referralFee = null } = reservation;
    setResult((previous) => ({
      ...previous,
      items: previous.items.map((item) =>
        item.id === id ? { ...item, status, cancelReason, cancelDetail, cancelNote, refundAmount, visitAmount, visitedAt, coupon, referralConfirmed, referralFee } : item,
      ),
    }));
  }

  /** 이미 처리됐거나(409 · 404) 자동 취소된 예약: 안내하고 서버 기준으로 다시 읽는다. */
  function handleOutdated(message) {
    setNotice(message);
    setReloadCount((count) => count + 1);
  }

  if (!dateKey) {
    return (
      <main className={styles.page}>
        <p role="status">예약을 불러오고 있어요.</p>
      </main>
    );
  }

  const isToday = dateKey === todayKey;
  const items = state.status === 'ready' ? state.items : [];
  const active = items.filter((item) => item.status !== 'canceled');
  const visited = items.filter((item) => item.status === 'visited').length;
  const remaining = items.filter((item) => item.status === 'confirmed').length;

  return (
    <MotionConfig reducedMotion="user">
    <main className={styles.page}>
      <header className={styles.dayHead}>
        <div className={styles.dayNav}>
          <button type="button" className={styles.navButton} onClick={() => moveBy(-1)} aria-label="이전 날">
            <Chevron direction="left" />
          </button>
          <h1 className={styles.dayTitle}>
            {isToday && <span className={styles.todayChip}>오늘</span>}
            {formatDayLabel(dateKey)}
          </h1>
          <button type="button" className={styles.navButton} onClick={() => moveBy(1)} aria-label="다음 날">
            <Chevron direction="right" />
          </button>
        </div>
        {!isToday && (
          <Button variant="secondary" onClick={() => moveTo(todayKey)}>
            오늘로
          </Button>
        )}
      </header>

      {state.status === 'ready' && (
        <p className={styles.summary}>
          {isToday && `오늘 ${formatTime(nowMs)} 기준 · `}예약 {active.length}건
        </p>
      )}

      <p className={styles.realtime} role="status" aria-live="polite">
        {STREAM_LABELS[streamStatus]}
      </p>

      <p className={styles.rules}>
        {AUTO_RULES}
      </p>

      {/* O-01 → O-03 '예약 운영 설정'(B10) · O-12 '가게 정보'(B24)(07-screens O-01 이동) */}
      <nav className={styles.links} aria-label="예약 관리 바로가기">
        <ArrowLink to="/owner/settings">예약 운영 설정</ArrowLink>
        <ArrowLink to="/owner/store">가게 정보</ArrowLink>
        <ArrowLink to="/owner/reports">신고 확인</ArrowLink>
      </nav>

      {notice && (
        <p className={styles.notice} role="status">
          {notice}
        </p>
      )}

      {state.status === 'ready' && (
        <dl className={styles.kpis}>
          <div className={styles.kpi}>
            <dt>방문 완료</dt>
            <dd>
              <AnimatedNumber value={visited} />건
            </dd>
          </div>
          <div className={styles.kpi}>
            <dt>남은 예약</dt>
            <dd>
              <AnimatedNumber value={remaining} />건
            </dd>
          </div>
        </dl>
      )}

      {/* 하루 흐름: 상태별 건수 막대 + 시간 축 위 예약 점(점을 누르면 그 예약 카드로) */}
      {state.status === 'ready' && <DayTimeline items={items} nowMs={nowMs} isToday={isToday} />}

      {state.status === 'loading' && <p role="status">예약을 불러오고 있어요.</p>}

      {state.status === 'error' && (
        <section className={styles.message} role="alert">
          <p>예약을 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((count) => count + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}

      {state.status === 'ready' &&
        (items.length === 0 ? (
          <p className={styles.message}>이 날은 예약이 없어요.</p>
        ) : (
          <ol
            key={shownDateKey}
            className={styles.list}
            data-motion
            aria-label={`${formatDayLabel(dateKey)} 예약`}
            aria-busy={dateChanging}
            inert={dateChanging}
            style={{ position: 'relative', opacity: dateChanging ? 0.55 : 1, transition: 'opacity 150ms' }}
          >
            <AnimatePresence initial={true} mode="popLayout">
              {items.map((item, i) => (
                <motion.li
                  key={item.id}
                  id={`reservation-${item.id}`}
                  className={styles.anchorItem}
                  layout
                  initial={{ opacity: 0, y: 18 }}
                  animate={{ opacity: 1, y: 0 }}
                  exit={{ opacity: 0, scale: 0.97 }}
                  transition={{ duration: 0.4, delay: Math.min(i, 8) * 0.05, ease: [0.22, 1, 0.36, 1] }}
                >
                  <ReservationCard reservation={item} referralFeeRate={state.referralFeeRate} nowMs={nowMs} onDecided={handleDecided} onOutdated={handleOutdated} />
                </motion.li>
              ))}
            </AnimatePresence>
          </ol>
        ))}
    </main>
    </MotionConfig>
  );
}

import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { ApiError } from '@/api/client.js';
import { getGuestReservations, reportGuestDelay } from '@/api/guest.js';
import { getMyReservations, reportDelay } from '@/api/reservations.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { useServerNow } from '@/auth/useServerNow.js';
import { useStores } from '@/map/useStores.js';
import { formatDateKey, formatSlotTime, serviceDateKey } from '../reserve/reserveTime.js';
import reserveStyles from '../reserve/ReservePage.module.css';
import styles from './DelayPage.module.css';

const DELAY_CHOICES = Object.freeze([10, 20, 30]); // 목업 선택지(계약은 1 ~ 120분)
const LATE_LIMIT_MS = 2 * 60 * 60 * 1000; // 예약 시각 2시간 뒤까지(D14)
const arrivalAt = (startAt, minutes) => new Date(Date.parse(startAt) + minutes * 60 * 1000).toISOString();

/** 회원 · 비회원이 다른 것: 예약을 읽는 곳 · 지연 요청 · 돌아갈 화면(ChangeReservationPage와 같은 방식) */
const MODES = Object.freeze({
  member: {
    load: () => getMyReservations().then((data) => data.items.flatMap((group) => group.reservations)),
    submit: reportDelay,
    backTo: '/reservations',
    backLabel: '내 예약 보기',
    listName: '내 예약',
  },
  guest: {
    load: () => getGuestReservations().then((data) => data.items),
    submit: reportGuestDelay,
    backTo: '/guest-reservation',
    backLabel: '비회원 예약 조회로',
    listName: '비회원 예약 조회',
  },
});

function delayErrorMessage(error, mode) {
  switch (error instanceof ApiError ? error.code : null) {
    case 'conflict':
      return '지금은 알릴 수 없어요. 확정된 예약만, 예약 시각 2시간 뒤까지 알릴 수 있어요.';
    case 'not_found':
      return `예약을 찾을 수 없어요. ${mode.listName}에서 다시 들어와 주세요.`;
    case 'unauthorized':
    case 'forbidden_role':
      if (mode === MODES.guest) return '비회원 예약 조회로 다시 들어와 주세요.';
      return '가게에 알리지 못했어요. 잠시 뒤 다시 시도해 주세요.';
    default:
      return '가게에 알리지 못했어요. 잠시 뒤 다시 시도해 주세요.';
  }
}

/**
 * 늦을 것 같아요(G-07, FR-RSV-10). 내 예약(G-04)의 '도착 시간'이나 리마인드 알림에서 들어온다(D14).
 * 비회원(guest)은 비회원 예약 조회(G-13)의 '도착 시간' · 비회원 알림함의 리마인드에서 들어온다(#573). 제한 세션은 앱 세션에 '로그인 안 함'으로
 * 보여서, 비회원은 세션 대신 서버 응답(401 · 403)으로 들어왔는지 본다.
 * 10 · 20 · 30분 중 고르면 가게에 지연 여부와 예상 도착 시간이 전달되고, 예약 시각은 바뀌지 않는다. 다시 보내면 새 값으로 바뀐다.
 */
export default function DelayPage({ guest = false }) {
  const { reservationId } = useParams();
  const { status, role } = useSession();
  const mode = guest ? MODES.guest : MODES.member;
  const allowed = guest || (status === SESSION_STATUS.AUTHENTICATED && role === 'customer');
  const { stores } = useStores();
  const [loaded, setLoaded] = useState(null); // { reservation | null } | { error }
  const [minutes, setMinutes] = useState(DELAY_CHOICES[0]);
  const [sending, setSending] = useState(false);
  const [sent, setSent] = useState(null); // { minutes, expectedArrivalAt }
  const [error, setError] = useState(null);
  const nowMs = useServerNow(allowed); // 지연 입력 기한(예약 시각 2시간 뒤)은 서버(시연) 시각 기준

  useEffect(() => {
    if (!allowed) return undefined;
    let active = true;
    mode
      .load()
      .then((items) => active && setLoaded({ reservation: items.find((item) => item.id === reservationId) ?? null }))
      .catch((loadError) => active && setLoaded({ error: loadError }));
    return () => {
      active = false;
    };
  }, [allowed, mode, reservationId]);

  if ((!guest && status === SESSION_STATUS.LOADING) || (allowed && (!loaded || nowMs === null))) return <main className={reserveStyles.page} />;

  const found = loaded?.reservation;
  // 비회원 목록(C13)에는 가게 이름이 없어 가게 목록(GET /stores)에서 찾는다
  const reservation = found ? { ...found, storeName: found.storeName || stores.find((store) => store.id === found.storeId)?.name || '가게' } : null;
  const open = reservation?.status === 'confirmed' && nowMs <= Date.parse(reservation.startAt) + LATE_LIMIT_MS;
  if (!allowed || !open) {
    const loginExpired = loaded?.error instanceof ApiError && (loaded.error.status === 401 || loaded.error.status === 403);
    let message = '로그인하면 내 예약의 도착 시간을 알릴 수 있어요.';
    if (guest && loginExpired) message = '비회원 예약 조회로 다시 들어와 주세요.';
    else if (allowed && loaded?.error) message = '예약을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.';
    else if (allowed && !reservation) message = '예약을 찾을 수 없어요.';
    else if (allowed) message = '이 예약은 지금 알릴 수 없어요. 확정된 예약만, 예약 시각 2시간 뒤까지 알릴 수 있어요.';
    return (
      <main className={reserveStyles.page}>
        <section className={reserveStyles.card}>
          <p className={reserveStyles.notice}>{message}</p>
          <Link to={mode.backTo} className={`${buttonStyles.button} ${buttonStyles.secondary} ${reserveStyles.linkButton}`}>
            {mode.backLabel}
          </Link>
        </section>
      </main>
    );
  }

  async function submit() {
    if (sending) return;
    setSending(true);
    setError(null);
    try {
      const result = await mode.submit(reservation.id, minutes);
      setSent({ minutes, expectedArrivalAt: result.expectedArrivalAt });
    } catch (submitError) {
      setError(delayErrorMessage(submitError, mode));
    } finally {
      setSending(false);
    }
  }

  return (
    <main className={`${reserveStyles.page} ${styles.page}`}>
      <h1 className={reserveStyles.title}>늦을 것 같아요</h1>
      <p className={styles.sub}>
        {reservation.storeName} {formatDateKey(serviceDateKey(Date.parse(reservation.startAt)))} {formatSlotTime(reservation.startAt)} 예약 · {reservation.partySize}명
      </p>

      {sent ? (
        <>
          <div className={styles.sent} role="status">
            <div className={styles.sentIcon} aria-hidden="true">
              ✓
            </div>
            <div className={styles.sentTitle}>
              {reservation.storeName}에 {sent.minutes}분 늦는다고 알렸어요 · 예상 도착 {formatSlotTime(sent.expectedArrivalAt)}
            </div>
            <div className={styles.sentSub}>{reservation.storeName} 사장님이 확인할 수 있어요.</div>
          </div>
          <Link to={mode.backTo} className={`${buttonStyles.button} ${buttonStyles.primary} ${buttonStyles.block} ${reserveStyles.linkButton} ${styles.action}`}>
            {mode.backLabel}
          </Link>
        </>
      ) : (
        <>
          <div role="radiogroup" aria-label="늦는 시간">
            {DELAY_CHOICES.map((choice) => (
              <button
                key={choice}
                type="button"
                role="radio"
                aria-checked={minutes === choice}
                className={minutes === choice ? `${styles.option} ${styles.optionOn}` : styles.option}
                onClick={() => setMinutes(choice)}
              >
                <span className={reserveStyles.num}>
                  {choice}분 늦어요 · 예상 도착 {formatSlotTime(arrivalAt(reservation.startAt, choice))}
                </span>
                <span className={styles.radio} aria-hidden="true" />
              </button>
            ))}
          </div>
          <div className={reserveStyles.info}>가게에 지연 여부와 예상 도착 시간이 전달돼요. 예약 시간은 그대로예요. 시간 자체를 바꾸려면 {mode.listName}에서 예약을 변경해 주세요.</div>
          {reservation.expectedArrivalAt && (
            <p className={reserveStyles.cap}>이미 예상 도착 {formatSlotTime(reservation.expectedArrivalAt)}으로 알렸어요. 다시 보내면 새 시간으로 바뀌어요.</p>
          )}
          {error && (
            <p className={reserveStyles.cap} role="alert">
              {error}
            </p>
          )}
          <button type="button" className={`${buttonStyles.button} ${buttonStyles.primary} ${buttonStyles.block} ${styles.action}`} disabled={sending} onClick={submit}>
            {sending ? '알리는 중…' : '가게에 알리기'}
          </button>
          <Link to={mode.backTo} className={`${reserveStyles.lightButton} ${reserveStyles.linkButton}`}>
            취소하고 돌아가기
          </Link>
        </>
      )}
    </main>
  );
}

import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { ApiError } from '@/api/client.js';
import { getMyReservations, reportDelay } from '@/api/reservations.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { useServerNow } from '@/auth/useServerNow.js';
import { formatDateKey, formatSlotTime, serviceDateKey } from '../reserve/reserveTime.js';
import reserveStyles from '../reserve/ReservePage.module.css';
import styles from './DelayPage.module.css';

const DELAY_CHOICES = Object.freeze([10, 20, 30]); // 목업 선택지(계약은 1 ~ 120분)
const LATE_LIMIT_MS = 2 * 60 * 60 * 1000; // 예약 시각 2시간 뒤까지(D14)
const arrivalAt = (startAt, minutes) => new Date(Date.parse(startAt) + minutes * 60 * 1000).toISOString();

function delayErrorMessage(error) {
  switch (error instanceof ApiError ? error.code : null) {
    case 'conflict':
      return '지금은 알릴 수 없어요. 확정된 예약만, 예약 시각 2시간 뒤까지 알릴 수 있어요.';
    case 'not_found':
      return '예약을 찾을 수 없어요. 내 예약에서 다시 들어와 주세요.';
    default:
      return '가게에 알리지 못했어요. 잠시 뒤 다시 시도해 주세요.';
  }
}

/**
 * 늦을 것 같아요(G-07, FR-RSV-10). 내 예약(G-04)의 '도착 시간'이나 리마인드 알림에서 들어온다(회원만, 계약 D14).
 * 10 · 20 · 30분 중 고르면 가게에 지연 여부와 예상 도착 시간이 전달되고, 예약 시각은 바뀌지 않는다. 다시 보내면 새 값으로 바뀐다.
 */
export default function DelayPage() {
  const { reservationId } = useParams();
  const { status, role } = useSession();
  const isMember = status === SESSION_STATUS.AUTHENTICATED && role === 'customer';
  const [loaded, setLoaded] = useState(null); // { reservation | null } | { error }
  const [minutes, setMinutes] = useState(DELAY_CHOICES[0]);
  const [sending, setSending] = useState(false);
  const [sent, setSent] = useState(null); // { minutes, expectedArrivalAt }
  const [error, setError] = useState(null);
  const nowMs = useServerNow(isMember); // 지연 입력 기한(예약 시각 2시간 뒤)은 서버(시연) 시각 기준

  useEffect(() => {
    if (!isMember) return undefined;
    let active = true;
    getMyReservations()
      .then((data) => active && setLoaded({ reservation: data.items.flatMap((group) => group.reservations).find((item) => item.id === reservationId) ?? null }))
      .catch((loadError) => active && setLoaded({ error: loadError }));
    return () => {
      active = false;
    };
  }, [isMember, reservationId]);

  if (status === SESSION_STATUS.LOADING || (isMember && (!loaded || nowMs === null))) return <main className={reserveStyles.page} />;

  const reservation = loaded?.reservation;
  const open = reservation?.status === 'confirmed' && nowMs <= Date.parse(reservation.startAt) + LATE_LIMIT_MS;
  if (!isMember || !open) {
    let message = '로그인하면 내 예약의 도착 시간을 알릴 수 있어요.';
    if (isMember && loaded?.error) message = '예약을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.';
    else if (isMember && !reservation) message = '예약을 찾을 수 없어요.';
    else if (isMember) message = '이 예약은 지금 알릴 수 없어요. 확정된 예약만, 예약 시각 2시간 뒤까지 알릴 수 있어요.';
    return (
      <main className={reserveStyles.page}>
        <section className={reserveStyles.card}>
          <p className={reserveStyles.notice}>{message}</p>
          <Link to="/reservations" className={`${buttonStyles.button} ${buttonStyles.secondary} ${reserveStyles.linkButton}`}>
            내 예약 보기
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
      const result = await reportDelay(reservation.id, minutes);
      setSent({ minutes, expectedArrivalAt: result.expectedArrivalAt });
    } catch (submitError) {
      setError(delayErrorMessage(submitError));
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
          <Link to="/reservations" className={`${buttonStyles.button} ${buttonStyles.primary} ${buttonStyles.block} ${reserveStyles.linkButton} ${styles.action}`}>
            내 예약 보기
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
          <div className={reserveStyles.info}>가게에 지연 여부와 예상 도착 시간이 전달돼요. 예약 시간은 그대로예요. 시간 자체를 바꾸려면 내 예약에서 예약을 변경해 주세요.</div>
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
          <Link to="/reservations" className={`${reserveStyles.lightButton} ${reserveStyles.linkButton}`}>
            취소하고 돌아가기
          </Link>
        </>
      )}
    </main>
  );
}

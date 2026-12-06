import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { ApiError } from '@/api/client.js';
import { changeGuestReservation, getGuestReservations } from '@/api/guest.js';
import { changeReservation, getAvailableSlots, getMyReservations } from '@/api/reservations.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { useStores } from '@/map/useStores.js';
import { dayClosedText } from '@/components/ClosureNotice/closureNotice.js';
import { useDayAcceptance } from '@/components/ClosureNotice/useDayAcceptance.js';
import { formatDateKey, formatSlotTime, serviceDateKey, upcomingDays } from './reserveTime.js';
import styles from './ReservePage.module.css';
import SmoothHeight from '@/components/Motion/SmoothHeight.jsx';

const DATE_CHOICES = 7;
const PARTY_FALLBACK_MAX = 8;
const won = (amount) => `${amount.toLocaleString('ko-KR')}원`;
const whenText = (iso, party) => `${formatDateKey(serviceDateKey(Date.parse(iso)))} ${formatSlotTime(iso)} · ${party}명`;

function changeErrorMessage(error) {
  switch (error instanceof ApiError ? error.code : null) {
    case 'conflict':
      return '지금은 변경할 수 없어요. 확정된 예약만, 가게 취소 마감 전까지 바꿀 수 있어요.';
    case 'slot_unavailable':
      return '그 시간은 방금 다 찼거나 예약을 받을 수 없게 됐어요. 다른 시간을 골라 주세요.';
    case 'insufficient_balance':
      return '인원이 늘어 더 낼 예약금보다 가상 잔액이 적어요.';
    case 'invalid':
      return '바뀐 내용을 확인해 주세요.';
    default:
      return error?.message || '예약을 바꾸지 못했어요. 잠시 뒤 다시 시도해 주세요.';
  }
}

/** 회원 · 비회원이 다른 것: 예약을 읽는 곳 · 변경 요청 · 돌아갈 화면 */
const MODES = Object.freeze({
  member: {
    load: () => getMyReservations().then((data) => data.items.flatMap((group) => group.reservations)),
    submit: changeReservation,
    backTo: '/reservations',
    backLabel: '내 예약 보기',
  },
  guest: {
    load: () => getGuestReservations().then((data) => data.items),
    submit: changeGuestReservation,
    backTo: '/guest-reservation',
    backLabel: '비회원 예약 조회로',
  },
});

/**
 * 예약 변경(G-05). 회원은 내 예약(G-04), 비회원은 비회원 예약 조회(G-13, guest)의 '변경'에서 들어온다. 새 일시 · 인원을 고르면
 * 사장님 승인 없이 바로 반영되고 예약은 확정 그대로다(D28). 인원이 바뀌면 예약금 차액도 그때 바로 정산된다(회원 잔액 · 비회원 기록).
 * 비회원 제한 세션은 앱 세션에 '로그인 안 함'으로 보여서, 비회원은 세션 대신 서버 응답(401 · 403)으로 들어왔는지 본다.
 */
export default function ChangeReservationPage({ guest = false }) {
  const { reservationId } = useParams();
  const { status, role } = useSession();
  const mode = guest ? MODES.guest : MODES.member;
  const allowed = guest || (status === SESSION_STATUS.AUTHENTICATED && role === 'customer');
  const { stores } = useStores();
  const [loaded, setLoaded] = useState(null); // { reservation | null } | { error }

  useEffect(() => {
    if (!allowed) return undefined;
    let active = true;
    mode
      .load()
      .then((items) => active && setLoaded({ reservation: items.find((item) => item.id === reservationId) ?? null }))
      .catch((error) => active && setLoaded({ error }));
    return () => {
      active = false;
    };
  }, [allowed, mode, reservationId]);

  if ((!guest && status === SESSION_STATUS.LOADING) || (allowed && !loaded)) return <main className={styles.page} />;

  const found = loaded?.reservation;
  // 비회원 목록(C13)에는 가게 이름이 없어 가게 목록(GET /stores)에서 찾는다
  const reservation = found ? { ...found, storeName: found.storeName || stores.find((store) => store.id === found.storeId)?.name || '가게' } : null;
  // 변경은 확정 예약만, 가게 취소 마감 전까지(취소 가능 여부와 같은 기한), 이미 변경 대기 중이면 불가(D8)
  const changeable = reservation && reservation.status === 'confirmed' && reservation.cancelable && !reservation.pendingStartAt && !reservation.pendingPartySize;
  if (!allowed || !changeable) {
    const loginExpired = loaded?.error instanceof ApiError && (loaded.error.status === 401 || loaded.error.status === 403);
    let message = '로그인하면 내 예약을 변경할 수 있어요.';
    if (guest && loginExpired) message = '비회원 예약 조회로 다시 들어와 주세요.';
    else if (allowed && loaded?.error) message = '예약을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.';
    else if (allowed && !reservation) message = '예약을 찾을 수 없어요.';
    else if (allowed) message = '이 예약은 지금 변경할 수 없어요. 확정된 예약만, 가게 취소 마감 전까지 변경할 수 있어요.';
    return (
      <main className={styles.page}>
        <section className={styles.card}>
          <p className={styles.notice}>{message}</p>
          <Link to={mode.backTo} className={`${buttonStyles.button} ${buttonStyles.secondary} ${styles.linkButton}`}>
            {mode.backLabel}
          </Link>
        </section>
      </main>
    );
  }
  return <ChangeForm reservation={reservation} mode={mode} />;
}

function ChangeForm({ reservation, mode }) {
  const [days] = useState(() => upcomingDays(DATE_CHOICES));
  const [dateKey, setDateKey] = useState(() => {
    const original = serviceDateKey(Date.parse(reservation.startAt));
    return days.some((day) => day.key === original) ? original : days[0].key;
  });
  const [slotStartAt, setSlotStartAt] = useState(null); // null = 시각은 그대로
  // 휴업 · 운영 중단 날짜는 변경도 받지 않는다(D30). 휴업 일정이 있는 가게는 쉬는 날을 꺼 둔다(원래 날짜는 그대로 기본 선택)
  const { stores } = useStores();
  const store = stores.find((item) => item.id === reservation.storeId) ?? null;
  const { isOff } = useDayAcceptance(store, days.map((day) => day.key));
  const [party, setParty] = useState(reservation.partySize);
  const [availability, setAvailability] = useState(null);
  const [reloadCount, setReloadCount] = useState(0);
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState(null);
  const [result, setResult] = useState(null);

  useEffect(() => {
    let active = true;
    const key = `${dateKey}#${reloadCount}`;
    getAvailableSlots(reservation.storeId, dateKey)
      .then((data) => active && setAvailability({ key, data }))
      .catch((error) => active && setAvailability({ key, error }));
    return () => {
      active = false;
    };
  }, [reservation.storeId, dateKey, reloadCount]);

  if (result) {
    // D28: 응답 startAt · partySize가 바뀐 값이다(pending*은 늘 null). 옛 대기형 응답이 오면 pending* 값을 보여 준다
    const newStartAt = result.pendingStartAt ?? result.startAt ?? reservation.startAt;
    const newParty = result.pendingPartySize ?? result.partySize ?? reservation.partySize;
    return (
      <main className={styles.page}>
        <div className={styles.doneIcon} aria-hidden="true">
          ✓
        </div>
        <h1 className={`${styles.title} ${styles.doneTitle}`}>예약을 바꿨어요</h1>
        <section className={`${styles.card} ${styles.doneCard}`} aria-label="바뀐 예약">
          <div className={styles.doneStore}>{reservation.storeName}</div>
          <div className={styles.doneRow}>
            <span>방문 날짜</span>
            <b className={styles.num}>{formatDateKey(serviceDateKey(Date.parse(newStartAt)))}</b>
          </div>
          <div className={styles.doneRow}>
            <span>예약 시간</span>
            <b className={styles.num}>{formatSlotTime(newStartAt)}</b>
          </div>
          <div className={styles.doneRow}>
            <span>인원</span>
            <b className={styles.num}>{newParty}명</b>
          </div>
          {result.depositAmount != null && result.depositAmount !== reservation.depositAmount && (
            <div className={styles.doneRow}>
              <span>예약금</span>
              <b className={styles.num}>{won(result.depositAmount)}</b>
            </div>
          )}
          <span className={`${styles.badge} ${styles.statusBadge}`}>{result.status === 'requested' ? '가게 확인 대기' : '예약 확정'}</span>
        </section>
        <div className={styles.info}>바꾸기 전 예약은 {whenText(reservation.startAt, reservation.partySize)}이었어요. 가게에도 바뀐 내용이 전달돼요.</div>
        <Link to={mode.backTo} className={`${buttonStyles.button} ${buttonStyles.primary} ${buttonStyles.block} ${styles.linkButton}`}>
          {mode.backLabel}
        </Link>
      </main>
    );
  }

  // 날짜를 바꿔도 새 시간이 올 때까지 앞 날짜 시간을 흐리게 두고(누를 수 없게), 오면 새 칸으로 스며들게 바꾼다
  const fresh = availability?.key === `${dateKey}#${reloadCount}`;
  const current = fresh ? availability : availability && !availability.error ? availability : null;
  const staleSlots = Boolean(current) && !fresh;
  const slotsData = current?.data ?? null;
  const maxParty = slotsData?.maxPartySize ?? PARTY_FALLBACK_MAX;
  const perPerson = slotsData?.depositPerPerson ?? 0;
  const diff = perPerson * (party - reservation.partySize);
  const timeChanged = Boolean(slotStartAt) && slotStartAt !== reservation.startAt;
  const partyChanged = party !== reservation.partySize;

  let blockedReason = null;
  if (party > maxParty) blockedReason = `한 팀 최대 ${maxParty}명까지 예약할 수 있어요`;
  else if (!timeChanged && !partyChanged) blockedReason = '바꿀 날짜 · 시간이나 인원을 골라 주세요';

  async function submit() {
    if (blockedReason || submitting) return;
    setSubmitting(true);
    setSubmitError(null);
    try {
      setResult(await mode.submit(reservation.id, { startAt: timeChanged ? slotStartAt : null, partySize: partyChanged ? party : null }));
    } catch (error) {
      setSubmitError(error);
      if (error instanceof ApiError && error.code === 'slot_unavailable') {
        setSlotStartAt(null);
        setReloadCount((count) => count + 1);
      }
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <main className={styles.page}>
      <span className={styles.badge}>예약 변경</span>
      <h1 className={styles.title}>{reservation.storeName}</h1>
      <div className={styles.info}>현재 예약 · {whenText(reservation.startAt, reservation.partySize)}</div>

      <div className={styles.layout}>
        <div>
          <section className={styles.card} aria-labelledby="change-date">
            <h2 id="change-date" className={styles.label}>
              날짜 · {DATE_CHOICES}일 안에서 선택
            </h2>
            <div className={styles.dates}>
              {days.map((day, index) => (
                <button
                  key={day.key}
                  type="button"
                  className={[styles.date, day.key === dateKey && styles.dateOn, isOff(day.key) && styles.dateOff].filter(Boolean).join(' ')}
                  aria-pressed={day.key === dateKey}
                  aria-disabled={isOff(day.key)}
                  aria-label={`${index === 0 ? '오늘 ' : ''}${day.day}일 ${day.weekday}요일${isOff(day.key) ? ' 예약 불가' : ''}`}
                  onClick={() => {
                    if (isOff(day.key)) return;
                    setDateKey(day.key);
                    setSlotStartAt(null);
                  }}
                >
                  <span className={styles.dateWeekday}>{index === 0 ? '오늘' : day.weekday}</span>
                  <span className={styles.dateDay}>{day.day}</span>
                </button>
              ))}
            </div>
          </section>

          <section className={styles.card} aria-labelledby="change-time">
            <h2 id="change-time" className={styles.label}>
              시간 · 고르지 않으면 지금 시간 그대로
            </h2>
            <SmoothHeight>
            {!current && <p className={styles.notice}>예약 가능한 시간을 불러오는 중이에요…</p>}
            {current?.error && <p className={styles.notice}>예약 가능한 시간을 불러오지 못했어요.</p>}
            {slotsData && slotsData.acceptingReservations === false && <p className={styles.notice}>{dayClosedText(store)}</p>}
            {slotsData?.acceptingReservations !== false && slotsData?.slots.length === 0 && <p className={styles.notice}>이 날은 쉬는 날이에요.</p>}
            {slotsData?.slots.length > 0 && (
              <div key={current.key} className={`${styles.slots} ui-swap`} inert={staleSlots} aria-busy={staleSlots} style={{ opacity: staleSlots ? 0.45 : 1, transition: 'opacity 160ms' }}>
                {slotsData.slots.map((slot) => {
                  const isCurrent = slot.startAt === reservation.startAt;
                  const on = slot.startAt === slotStartAt;
                  const usable = slot.available && !isCurrent;
                  const classes = [styles.slot, on && styles.slotOn, !usable && styles.slotOff].filter(Boolean).join(' ');
                  return (
                    <button key={slot.startAt} type="button" className={classes} aria-pressed={on} disabled={!usable} onClick={() => setSlotStartAt(slot.startAt)}>
                      <b className={styles.num}>{formatSlotTime(slot.startAt)}</b>
                      <span className={styles.slotSub}>{isCurrent ? '지금 예약' : !slot.available ? '마감' : on ? '선택' : '예약 가능'}</span>
                    </button>
                  );
                })}
              </div>
            )}
            </SmoothHeight>
          </section>

          <section className={`${styles.card} ${styles.partyRow}`} aria-labelledby="change-party">
            <div>
              <h2 id="change-party" className={styles.label}>
                인원{slotsData?.maxPartySize ? ` · 한 팀 최대 ${slotsData.maxPartySize}명` : ''}
              </h2>
              <div className={`${styles.partyCount} ${styles.num}`} aria-live="polite">
                {party}명
              </div>
            </div>
            <div className={styles.partyButtons}>
              <button type="button" className={styles.partyButton} aria-label="인원 줄이기" disabled={party <= 1} onClick={() => setParty((n) => Math.max(1, n - 1))}>
                −
              </button>
              <button type="button" className={styles.partyButton} aria-label="인원 늘리기" disabled={party >= maxParty} onClick={() => setParty((n) => Math.min(maxParty, n + 1))}>
                +
              </button>
            </div>
          </section>
        </div>

        <div>
          <section className={styles.card} aria-label="변경 안내">
            <p className={styles.cap}>바꾸면 바로 반영되고 예약은 확정 그대로예요.</p>
            <p className={styles.cap}>가게 취소 마감 전까지만 변경할 수 있어요.</p>
            {diff !== 0 && (
              <p className={styles.cap} aria-live="polite">
                인원이 바뀌어 예약금 {won(Math.abs(diff))}을 바로 {diff > 0 ? '더 내요' : '돌려받아요'}.
              </p>
            )}
          </section>

          {submitError && (
            <div className={styles.error} role="alert">
              {changeErrorMessage(submitError)}
              {submitError instanceof ApiError && submitError.code === 'insufficient_balance' && (
                <Link to="/my" className={styles.errorLink}>
                  마이에서 충전하기
                </Link>
              )}
            </div>
          )}

          {blockedReason ? (
            <div className={styles.blocked} role="status">
              {blockedReason}
            </div>
          ) : (
            <button type="button" className={`${buttonStyles.button} ${buttonStyles.primary} ${buttonStyles.block} ${styles.submit}`} disabled={submitting} onClick={submit}>
              {submitting ? '바꾸는 중…' : '이대로 바꾸기'}
            </button>
          )}
        </div>
      </div>
    </main>
  );
}

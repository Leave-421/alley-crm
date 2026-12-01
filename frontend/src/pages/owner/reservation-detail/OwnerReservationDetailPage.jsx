import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { ApiError } from '@/api/client.js';
import { CANCEL_REASON_LABELS, RESERVATION_STATUS_LABELS, getOwnerReservation } from '@/api/ownerReservations.js';
import { getReservationSettings } from '@/api/reservationSettings.js';
import { formatTime, formatWon, toDateKey } from '@/pages/owner/reservations/reservationFormat.js';
import { describeAppliedCoupon } from '@/pages/owner/reservations/visitPreview.js';
import styles from './OwnerReservationDetailPage.module.css';

const LONG_DATE = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'long' });
const DATE_TIME = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const REGION_LATE_REFUND_RATE = 0.5; // 가게 비율이 비어 있으면 권역 설정값(CONTRACTS.md 「설정값」 late_cancel_refund_rate)

/** 진행 단계(목업): 신청 → 확정 → 방문 처리, 쿠폰 사용 확인은 방문 처리와 따로(FR-RSV-02 · 09, FR-CPN-08) */
function progressSteps(reservation) {
  const { status } = reservation;
  const confirmedOrLater = status === 'confirmed' || status === 'visited';
  return [
    { key: 'requested', title: '신청', done: true, sub: `${DATE_TIME.format(new Date(reservation.requestedAt))} · 손님이 공유 동의 후 신청` },
    { key: 'confirmed', title: '확정', done: confirmedOrLater, sub: confirmedOrLater ? '사장님 승인' : '예약 시각까지 승인하지 않으면 자동 거절돼요' },
    {
      key: 'visited',
      title: '방문 처리',
      done: status === 'visited',
      sub: status === 'visited' && reservation.visitedAt ? `${DATE_TIME.format(new Date(reservation.visitedAt))} · 방문 금액 ${formatWon(reservation.visitAmount ?? 0)}(쿠폰 할인 전)` : '예약 시각 이후 · 방문 금액(쿠폰 할인 전)을 입력해요',
    },
    // 쿠폰 사용 확인: coupon.status · usedAt(S-1 #390). used면 완료와 사용 확인 시각
    ...(reservation.coupon
      ? [
          reservation.coupon.status === 'used'
            ? { key: 'coupon', title: '쿠폰 사용 확인', done: true, separate: true, sub: reservation.coupon.usedAt ? `${DATE_TIME.format(new Date(reservation.coupon.usedAt))} · 사용 완료` : '사용 완료' }
            : { key: 'coupon', title: '쿠폰 사용 확인', done: false, separate: true, sub: '방문 처리와 따로 확인해요 · 미방문은 사용 완료가 되지 않아요' },
        ]
      : []),
  ];
}

/**
 * 사장님 예약 상세(O-13, A27 · FR-RSV-02 · 04 · 06 · 08 · 10, FR-CPN-07 · 08, FR-CUS-05). 확정 목업 OwnerReserveDetail:
 * 예약 요약(시각 · 가린 이름 · 상태 · 날짜 · 인원 · 회원 여부 · 추천 경유 · 쿠폰 · 지연), 예약 정보(번호 · 신청 시각 · 요청 사항 · 예약금 · 쿠폰),
 * 진행 상태, 취소 · 환불 기준(가게 설정 비율). 보낸 가게 이름은 응답에도 화면에도 없다. 처리(승인 · 방문 처리 등)는 O-01에서 한다.
 * 손님 등급(FR-CUS-04)은 계약 응답에 아직 없어 넣지 않았다(D4 '손님 등급은 아직 없다').
 */
export default function OwnerReservationDetailPage() {
  const { reservationId } = useParams();
  const [loaded, setLoaded] = useState(null); // { reservation } | { error }
  const [settings, setSettings] = useState(null); // 가게 예약 설정(취소 마감 · 하루 전 뒤 환불 비율)

  useEffect(() => {
    let active = true;
    getOwnerReservation(reservationId)
      .then((reservation) => active && setLoaded({ reservation }))
      .catch((error) => active && setLoaded({ error }));
    getReservationSettings()
      .then((data) => active && setSettings(data))
      .catch((error) => console.warn('예약 설정을 불러오지 못해 기본 비율로 안내해요.', error));
    return () => {
      active = false;
    };
  }, [reservationId]);

  if (!loaded) return <main className={styles.page} />;
  if (loaded.error) {
    const notFound = loaded.error instanceof ApiError && loaded.error.status === 404;
    return (
      <main className={styles.page}>
        <p className={styles.cap} role="alert">
          {notFound ? '예약을 찾을 수 없어요. 우리 가게 예약인지 확인해 주세요.' : '예약을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.'}
        </p>
        <Link to="/owner" className={`${buttonStyles.button} ${buttonStyles.secondary} ${buttonStyles.block} ${styles.action}`}>
          오늘 예약으로
        </Link>
      </main>
    );
  }

  const reservation = loaded.reservation;
  const { status } = reservation;
  const isChangeRequest = status === 'requested' && (reservation.pendingStartAt != null || reservation.pendingPartySize != null);
  const delayMinutes = reservation.expectedArrivalAt ? Math.max(0, Math.round((Date.parse(reservation.expectedArrivalAt) - Date.parse(reservation.startAt)) / 60_000)) : null;
  const perPerson = reservation.partySize > 0 ? Math.round(reservation.depositAmount / reservation.partySize) : 0;
  const lateRate = settings?.lateCancelRefundRate ?? REGION_LATE_REFUND_RATE;
  const statusText = status === 'canceled' ? `취소${CANCEL_REASON_LABELS[reservation.cancelReason] ? ` · ${CANCEL_REASON_LABELS[reservation.cancelReason]}` : ''}` : isChangeRequest ? '변경 요청' : (RESERVATION_STATUS_LABELS[status] ?? status);

  return (
    <main className={styles.page}>
      <section className={`${styles.card} ${styles.head}`}>
        <div className={styles.headTop}>
          <div className={`${styles.who} ${styles.num}`}>
            {formatTime(reservation.startAt)} {reservation.maskedName ?? '이름 없음'}
          </div>
          <span className={status === 'canceled' ? `${styles.badge} ${styles.badgeMuted}` : styles.badge}>{statusText}</span>
        </div>
        <div className={`${styles.cap} ${styles.num}`}>
          {LONG_DATE.format(new Date(reservation.startAt))} · {reservation.partySize}명 · {reservation.customerType === 'guest' ? '비회원' : '회원'}
        </div>
        <div className={styles.tags}>
          {reservation.fromRecommendation && <span className={`${styles.badge} ${styles.badgeRec}`}>추천 경유</span>}
          {reservation.coupon && <span className={`${styles.badge} ${styles.badgeCoupon}`}>{describeAppliedCoupon(reservation.coupon)}</span>}
          {delayMinutes !== null && status === 'confirmed' && (
            <span className={`${styles.badge} ${styles.badgeDelay}`}>
              {delayMinutes}분 늦어요 · 예상 {formatTime(reservation.expectedArrivalAt)}
            </span>
          )}
        </div>
        {isChangeRequest && (
          <p className={styles.note}>
            변경 요청 · 원래 {formatTime(reservation.startAt)} {reservation.partySize}명 → 바꾼 {LONG_DATE.format(new Date(reservation.pendingStartAt ?? reservation.startAt))}{' '}
            {formatTime(reservation.pendingStartAt ?? reservation.startAt)} {reservation.pendingPartySize ?? reservation.partySize}명
          </p>
        )}
      </section>

      <section className={`${styles.card} ${styles.rows}`} aria-label="예약 정보">
        <div className={styles.row}>
          <span className={styles.muted}>예약 번호</span>
          <b className={styles.num}>{reservation.reservationNo}</b>
        </div>
        <div className={styles.row}>
          <span className={styles.muted}>신청 시각</span>
          <b className={styles.num}>{DATE_TIME.format(new Date(reservation.requestedAt))}</b>
        </div>
        <div className={styles.row}>
          <span className={styles.muted}>요청 사항</span>
          <b>{reservation.requestNote || '없음'}</b>
        </div>
        <div className={styles.row}>
          <span className={styles.muted}>예약금</span>
          <b className={styles.num}>{reservation.depositAmount > 0 ? `${formatWon(perPerson)} × ${reservation.partySize}명 = ${formatWon(reservation.depositAmount)}` : '없음'}</b>
        </div>
        <div className={styles.row}>
          <span className={styles.muted}>쿠폰</span>
          <b>{reservation.coupon ? (reservation.coupon.status === 'used' ? '사용 완료' : '예약에 적용됨') : '없음'}</b>
        </div>
        {status === 'visited' && (
          <div className={styles.row}>
            <span className={styles.muted}>소개 수수료</span>
            <b className={styles.num}>{reservation.referralConfirmed ? `소개 확정 · ${formatWon(reservation.referralFee ?? 0)}` : '없음'}</b>
          </div>
        )}
      </section>

      <h2 className={styles.sectionTitle}>진행 상태</h2>
      {status === 'canceled' ? (
        <section className={styles.card}>
          <p className={styles.stepCanceled}>
            {statusText}. 취소된 예약은 방문 처리 · 쿠폰 사용 확인을 하지 않아요.
          </p>
        </section>
      ) : (
        <ol className={`${styles.card} ${styles.steps}`}>
          {progressSteps(reservation).map((step) => (
            <li key={step.key} className={step.separate ? `${styles.step} ${styles.stepSeparate}` : styles.step}>
              <span className={step.done ? `${styles.stepDot} ${styles.stepDone}` : styles.stepDot} aria-hidden="true">
                {step.done ? '✓' : ''}
              </span>
              <span>
                <b>{step.title}</b>
                {step.done ? <span className={styles.srOnly}> · 완료</span> : null}
                <br />
                <span className={styles.cap}>{step.sub}</span>
              </span>
            </li>
          ))}
        </ol>
      )}

      <h2 className={styles.sectionTitle}>취소 · 환불 기준</h2>
      <section className={`${styles.card} ${styles.rows}`}>
        <div className={styles.row}>
          <span className={styles.muted}>예약 24시간 전까지 취소</span>
          <b>예약금 100% 환불</b>
        </div>
        <div className={styles.row}>
          <span className={styles.muted}>그 뒤 ~ 취소 마감{settings?.cancelDeadlineHours != null ? `(예약 ${settings.cancelDeadlineHours}시간 전)` : ''} 전</span>
          <b className={styles.num}>설정 비율({Math.round(lateRate * 100)}%) 환불</b>
        </div>
        <div className={styles.row}>
          <span className={styles.muted}>방문 처리 · 취소 없이 다음 날</span>
          <b>자동 취소 · 환불 없음</b>
        </div>
      </section>

      <div className={styles.notice}>보낸 가게 이름은 예약 · 방문 처리 화면에 보이지 않아요. 추천으로 온 손님인지만 표시돼요.</div>

      <Link to={`/owner?date=${toDateKey(reservation.startAt)}`} className={`${buttonStyles.button} ${buttonStyles.primary} ${buttonStyles.block} ${styles.action}`}>
        {status === 'requested' ? '오늘 예약에서 승인 · 거절하기' : status === 'confirmed' ? '오늘 예약에서 방문 처리하기' : '그날 예약 보기'}
      </Link>
    </main>
  );
}

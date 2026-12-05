import { useId, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import {
  describeCancel,
  cancelOwnerReservation,
  confirmCouponUse,
  RESERVATION_STATUS_LABELS,
  STORE_CANCEL_REASON_MAX,
  visitReservation,
  VISIT_AMOUNT_LIMITS,
} from '@/api/ownerReservations.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import TextField from '@/components/TextField/TextField.jsx';
import { formatDayLabel, formatTime, formatWon, toDateKey } from './reservationFormat.js';
import { describeAppliedCoupon, previewVisit } from './visitPreview.js';
import styles from './OwnerReservations.module.css';

/** 안내 문장 속 손님 호칭: 가린 이름에 '님'을 붙인다. 이름이 '님'으로 끝나면(예: 시***님) 그대로, 없으면 '손님' */
const honorific = (maskedName) => (!maskedName ? '손님' : maskedName.endsWith('님') ? maskedName : `${maskedName}님`);

/**
 * 날짜별 목록의 예약 한 건(계약 D4 items[]).
 * 손님은 가린 이름만, 추천은 '추천으로 왔어요' 여부만 보여 준다. 보낸 가게 이름 · 전화번호는 응답에도 없다(FR-CUS-05, FR-RSV-04).
 * D28(#460): 신규 예약 · 변경은 바로 확정돼 승인 · 거절이 없다. '확정' 예약은 방문 처리와, 예약 시각 전이면 사장님 취소(사유 필수, 가게 측 취소),
 * 쿠폰이 있는 '방문' 예약은 쿠폰 사용 확인(B8)을 한다.
 * referralFeeRate: 목록 응답의 소개 수수료율(설정값, 방문 처리 미리보기용). nowMs: 서버 기준 지금(시연 시계 반영, 취소 가능 여부).
 */
export default function ReservationCard({ reservation, referralFeeRate, nowMs, onDecided, onOutdated }) {
  const { startAt, maskedName, partySize, status, cancelReason, customerType, fromRecommendation, requestNote, depositAmount } =
    reservation;
  const canceled = status === 'canceled';
  const details = [`${partySize}명`, customerType === 'guest' ? '비회원' : '회원'];
  if (depositAmount > 0) details.push(`예약금 ${formatWon(depositAmount)}`);

  return (
    <article className={`${styles.card} ${canceled ? styles.cardCanceled : ''}`}>
      <div className={styles.cardHead}>
        <p className={styles.cardWho}>
          <time className={styles.cardTime} dateTime={startAt}>
            {formatTime(startAt)}
          </time>
          <span>{maskedName ?? '이름 없음'}</span>
        </p>
        <Badge tone={status}>{RESERVATION_STATUS_LABELS[status] ?? status}</Badge>
      </div>

      {/* 손님이 입력한 지연(D14, FR-RSV-10): '손님이 N분 늦어요 · 예상 도착 HH:mm'. 예약 시각은 바뀌지 않는다 */}
      {reservation.expectedArrivalAt && status === 'confirmed' && (
        <p className={styles.delayTag} role="note">
          손님이 {Math.max(0, Math.round((Date.parse(reservation.expectedArrivalAt) - Date.parse(startAt)) / 60_000))}분 늦어요 · 예상 도착{' '}
          <time dateTime={reservation.expectedArrivalAt}>{formatTime(reservation.expectedArrivalAt)}</time>
        </p>
      )}

      {canceled && cancelReason && <CancelInfo reservation={reservation} />}

      <p className={styles.cardMeta}>
        {details.join(' · ')} · {/* O-13 예약 상세(A27): 예약 번호 · 진행 단계 · 취소 환불 기준 */}
        <Link to={`/owner/reservations/${encodeURIComponent(reservation.id)}`}>상세 보기 ›</Link>
        {/* O-05 고객 카드(B12): 우리 가게 방문 이력 · 메모. customerId는 C10 고객 카드와 같은 값(D4, #374) */}
        {reservation.customerId != null && (
          <>
            {' · '}
            <Link to={`/owner/customers/${encodeURIComponent(reservation.customerId)}`}>고객 카드 ›</Link>
          </>
        )}
      </p>
      {requestNote && <p className={styles.cardMeta}>요청: {requestNote}</p>}

      <p className={fromRecommendation ? styles.fromRecommendation : styles.cardMeta}>
        {fromRecommendation ? '추천으로 왔어요' : '일반 예약'}
      </p>

      {/* 적용된 쿠폰 표시(FR-CPN-08). 글자 + 앞 표시로도 구분(NFR-11) */}
      {reservation.coupon && (
        <p className={styles.couponTag}>
          {describeAppliedCoupon(reservation.coupon)} · {reservation.coupon.status === 'used' ? '사용 완료' : '적용됨'}
        </p>
      )}

      {status === 'visited' && reservation.visitAmount != null && (
        <p className={styles.cardMeta}>방문 금액 {formatWon(reservation.visitAmount)}(쿠폰 할인 전)</p>
      )}
      {/* 처리 결과: 소개 확정 여부와 확정된 수수료(#246). 보낸 가게는 없다(FR-CUS-05) */}
      {status === 'visited' && (
        <p className={reservation.referralConfirmed ? styles.referralTag : styles.cardMeta}>
          {reservation.referralConfirmed ? `소개 확정 · 수수료 ${formatWon(reservation.referralFee ?? 0)}` : '소개 수수료 없음'}
        </p>
      )}

      {status === 'confirmed' && (
        <ConfirmedActions reservation={reservation} referralFeeRate={referralFeeRate} nowMs={nowMs} onDecided={onDecided} onOutdated={onOutdated} />
      )}
      {status === 'visited' && reservation.coupon && <CouponUseAction reservation={reservation} onDecided={onDecided} />}
    </article>
  );
}

/** 입력 글자 → 방문 금액(원). 쉼표 허용, 범위 밖이면 null */
function parseVisitAmount(text) {
  const trimmed = text.replaceAll(',', '').trim();
  if (!/^\d+$/.test(trimmed)) return null;
  const amount = Number(trimmed);
  return amount >= VISIT_AMOUNT_LIMITS.min && amount <= VISIT_AMOUNT_LIMITS.max ? amount : null;
}

/**
 * 확정 예약의 처리: 방문 처리(B8)와 사장님 취소(D28). 한 번에 하나만 연다.
 * 취소는 예약 시각 전까지만 보인다(지난 뒤에는 방문 처리나 자동 취소, 서버도 409로 막는다).
 */
function ConfirmedActions({ reservation, referralFeeRate, nowMs, onDecided, onOutdated }) {
  const [mode, setMode] = useState(null); // 'visit' | 'cancel'
  const cancelable = nowMs != null && Date.parse(reservation.startAt) > nowMs;
  if (mode === 'visit') {
    return <VisitAction reservation={reservation} referralFeeRate={referralFeeRate} onDecided={onDecided} onOutdated={onOutdated} onClose={() => setMode(null)} />;
  }
  if (mode === 'cancel') return <StoreCancelAction reservation={reservation} onDecided={onDecided} onOutdated={onOutdated} onClose={() => setMode(null)} />;
  return (
    <div className={styles.decision}>
      <div className={styles.actions}>
        {cancelable && (
          <Button variant="secondary" onClick={() => setMode('cancel')}>
            예약 취소
          </Button>
        )}
        <Button onClick={() => setMode('visit')}>방문 처리</Button>
      </div>
    </div>
  );
}

/** 취소 사유 한 줄(describeCancel): 휴업 취소 · 가게 측 취소(+사장님이 적은 사유) · 자동 취소 · 손님 취소, 서버 refundAmount 기준 환불 */
function CancelInfo({ reservation }) {
  const { label, note, refund } = describeCancel(reservation);
  return (
    <p className={styles.cancelReason}>
      취소 사유: {label}
      {note && ` · ${note}`}
      {refund && ` · ${refund}`}
    </p>
  );
}

/**
 * 사장님 확정 예약 취소(D28 #460, '가게 측 취소'): 불가피한 사유를 적고(1 ~ 200자) 한 번 더 확인한다.
 * 예약금은 100% 환불된다. 적용 쿠폰은 유효기간이 남아 있고 다시 쓸 수 있는 조건이면 같은 쿠폰으로 손님에게 되돌려지고(D30 #541),
 * 만료됐거나 다시 쓸 수 없는 쿠폰은 돌아가지 않는다(판단은 서버). 손님에게 사유와 함께 취소 알림이 간다.
 * 화면 검사(trim)는 입력 편의용이고 서버가 최종 기준(400 invalid). 확정이 아니거나 예약 시각이 지났으면(409 · 404) 목록을 다시 읽는다.
 */
function StoreCancelAction({ reservation, onDecided, onOutdated, onClose }) {
  const id = useId();
  const [reason, setReason] = useState('');
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const who = honorific(reservation.maskedName);
  const trimmed = reason.trim();
  const refund = reservation.depositAmount > 0 ? `예약금 ${formatWon(reservation.depositAmount)}은 100% 환불돼요` : '예약금은 없어요';
  const coupon = reservation.coupon ? ' 적용된 쿠폰은 유효기간이 남아 있고 다시 쓸 수 있으면 손님에게 되돌아가요(만료됐거나 다시 쓸 수 없는 쿠폰은 돌아가지 않아요).' : '';

  function start(event) {
    event.preventDefault();
    if (trimmed.length < 1 || trimmed.length > STORE_CANCEL_REASON_MAX) {
      setError(`취소 사유를 1 ~ ${STORE_CANCEL_REASON_MAX}자로 적어 주세요.`);
      return;
    }
    setError(null);
    setConfirming(true);
  }

  async function run() {
    if (busy) return; // 연타 중복 제출 방지
    setBusy(true);
    setError(null);
    try {
      const result = await cancelOwnerReservation(reservation.id, trimmed);
      // 실제 환불액은 응답 refundAmount(서버 기준). 없으면 금액 없이 안내한다
      const refunded = describeCancel(result).refund;
      onDecided(result, `${who} 예약을 취소했어요 · 가게 측 취소${refunded ? ` · ${refunded}` : ''}. 손님에게 사유와 함께 알림이 가요.`);
    } catch (caught) {
      if (caught instanceof ApiError && (caught.code === 'conflict' || caught.code === 'not_found')) {
        onOutdated(`${who} 예약은 확정 상태가 아니거나 예약 시각이 지나 취소할 수 없어요. 목록을 다시 불러왔어요.`);
        return;
      }
      setError(caught instanceof ApiError ? caught.message : '예약을 취소하지 못했어요.');
      setConfirming(false);
      setBusy(false);
    }
  }

  if (confirming) {
    return (
      <div className={styles.decision}>
        <p className={styles.warning}>
          {who} 예약을 가게 측 취소할까요? {refund}.{coupon} 손님에게 취소 알림과 사유(‘{trimmed}’)가 가고, 되돌릴 수 없어요.
        </p>
        {error && (
          <p className={styles.error} role="alert">
            {error}
          </p>
        )}
        <div className={styles.actions}>
          <Button variant="secondary" onClick={() => setConfirming(false)} disabled={busy}>
            돌아가기
          </Button>
          <Button variant="danger" onClick={run} disabled={busy}>
            {busy ? '취소하는 중' : '예약 취소하기'}
          </Button>
        </div>
      </div>
    );
  }

  return (
    <form className={styles.decision} onSubmit={start} noValidate>
      <TextField
        id={`${id}-reason`}
        label="취소 사유(손님에게 보여요)"
        value={reason}
        maxLength={STORE_CANCEL_REASON_MAX}
        onChange={(event) => setReason(event.target.value)}
        hint={`${trimmed.length} / ${STORE_CANCEL_REASON_MAX}자 · 예: 재료 소진으로 영업을 일찍 마쳐요. 불가피할 때만 취소해 주세요.`}
        error={error}
      />
      <div className={styles.actions}>
        <Button variant="secondary" onClick={onClose}>
          돌아가기
        </Button>
        <Button type="submit" variant="danger">
          다음
        </Button>
      </div>
    </form>
  );
}

/**
 * 확정 예약의 방문 처리(B8, FR-RSV-09). 방문 금액은 쿠폰 할인 전 결제 금액이다.
 * 입력하는 동안 방문 금액 → 쿠폰 할인 → 할인 후 금액 → 소개 수수료를 미리 보여 주고(visitPreview.js),
 * 확정 할인액은 처리 응답의 couponDiscountAmount를 쓴다. 쿠폰 사용 확인은 방문 처리와 따로 한다(FR-CPN-08).
 */
function VisitAction({ reservation, referralFeeRate, onDecided, onOutdated, onClose }) {
  const id = useId();
  const [amountText, setAmountText] = useState('');
  const [fieldError, setFieldError] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const who = honorific(reservation.maskedName);

  async function submit(event) {
    event.preventDefault();
    const amount = parseVisitAmount(amountText);
    if (amount === null) {
      setFieldError('0 ~ 10,000,000원 사이 숫자로 넣어 주세요.');
      return;
    }
    setFieldError(null);
    setBusy(true);
    setError(null);
    try {
      const result = await visitReservation(reservation.id, amount);
      const parts = [`방문 금액 ${formatWon(amount)}`];
      if (result.couponDiscountAmount != null) parts.push(`쿠폰 할인 ${formatWon(result.couponDiscountAmount)}`);
      parts.push(
        result.referralConfirmed
          ? `소개 확정 · 수수료 ${formatWon(result.referralFee ?? 0)}(가상 잔액에서 공동 기금으로)`
          : '소개 수수료 없음',
      );
      onDecided(result, `${who} 방문을 처리했어요 · ${parts.join(' · ')}.`);
    } catch (caught) {
      if (caught instanceof ApiError && (caught.code === 'conflict' || caught.code === 'not_found')) {
        onOutdated(`${who} 예약은 확정 상태가 아니라 방문 처리할 수 없어요. 목록을 다시 불러왔어요.`);
        return;
      }
      setError(caught instanceof ApiError ? caught.message : '방문 처리하지 못했어요.');
      setBusy(false);
    }
  }

  return (
    <form className={styles.decision} onSubmit={submit} noValidate>
      <TextField
        id={`${id}-amount`}
        label="방문 금액(원, 쿠폰 할인 전)"
        inputMode="numeric"
        value={amountText}
        onChange={(event) => setAmountText(event.target.value)}
        hint="손님이 낸 결제 금액이에요. 쿠폰 할인은 이 금액에서 빠져요."
        error={fieldError}
      />
      <VisitPreview reservation={reservation} referralFeeRate={referralFeeRate} amount={parseVisitAmount(amountText)} />
      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      <div className={styles.actions}>
        <Button variant="secondary" onClick={onClose} disabled={busy}>
          돌아가기
        </Button>
        <Button type="submit" disabled={busy}>
          {busy ? '처리 중' : '방문 처리하기'}
        </Button>
      </div>
    </form>
  );
}

/** 방문 처리 미리보기. 금액을 아직 안 넣었으면 수수료 대상 여부만 안내한다(07-screens O-01). */
function VisitPreview({ reservation, referralFeeRate, amount }) {
  const { coupon, fromRecommendation } = reservation;
  if (amount === null) {
    return (
      <p className={styles.feeNote}>
        {fromRecommendation ? '추천으로 온 예약이에요. 쿠폰 할인 뒤 금액에 소개 수수료가 붙어요.' : '일반 예약이라 소개 수수료가 없어요.'}
      </p>
    );
  }
  const { discount, afterDiscount, fee } = previewVisit({ visitAmount: amount, coupon, fromRecommendation, referralFeeRate });
  const ratePercent = referralFeeRate != null ? `${Math.round(referralFeeRate * 1000) / 10}%` : null;
  let couponText = '쿠폰 없음';
  if (coupon) couponText = coupon.benefitType === 'service' ? `${coupon.serviceName} 제공(금액 할인 없음)` : `− ${formatWon(discount)}`;
  let feeText = '소개 수수료 없음(일반 예약)';
  if (fromRecommendation) feeText = fee === null ? '수수료율을 불러오지 못했어요' : `${formatWon(fee)}(${ratePercent}, 미리보기)`;
  return (
    <dl className={styles.preview} aria-label="방문 처리 미리보기">
      <div>
        <dt>방문 금액</dt>
        <dd>{formatWon(amount)}</dd>
      </div>
      <div>
        <dt>쿠폰 할인</dt>
        <dd>{couponText}</dd>
      </div>
      <div>
        <dt>할인 후 금액</dt>
        <dd>{formatWon(afterDiscount)}</dd>
      </div>
      <div>
        <dt>소개 수수료</dt>
        <dd>{feeText}</dd>
      </div>
    </dl>
  );
}

/**
 * 방문 처리된 예약의 쿠폰 사용 확인(B8, FR-CPN-08, E14). 쿠폰이 있는 방문 예약에만 보인다(FR-CPN-08 #2).
 * 쿠폰의 status · usedAt(S-1 #390)으로 이미 확인한 쿠폰은 버튼 대신 '쿠폰 사용 완료 · 시각'을 보여 준다. 확인하면 목록의 그 쿠폰도 used로 바꾼다.
 */
function CouponUseAction({ reservation, onDecided }) {
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);

  async function confirmUse() {
    setBusy(true);
    setMessage(null);
    try {
      const result = await confirmCouponUse(reservation.id);
      const discount = result.discountAmount > 0 ? `할인 ${formatWon(result.discountAmount)}` : '서비스 제공 쿠폰';
      onDecided({ ...reservation, coupon: { ...reservation.coupon, status: 'used', usedAt: result.usedAt } }, `${honorific(reservation.maskedName)} 쿠폰 사용을 확인했어요 · ${discount}.`);
    } catch (caught) {
      setMessage(caught instanceof ApiError && caught.code === 'conflict' ? caught.message : '쿠폰 사용을 확인하지 못했어요.');
    } finally {
      setBusy(false);
    }
  }

  const { status: couponStatus, usedAt } = reservation.coupon;
  if (couponStatus === 'used') {
    return (
      <p className={styles.cardMeta} role="status">
        쿠폰 사용 완료{usedAt ? ` · ${describeWhen(usedAt, reservation.startAt)}` : ''}
      </p>
    );
  }

  return (
    <div className={styles.decision}>
      {message && (
        <p className={styles.cardMeta} role="status">
          {message}
        </p>
      )}
      <Button variant="secondary" onClick={confirmUse} disabled={busy}>
        쿠폰 사용 확인
      </Button>
    </div>
  );
}

/** 운영 시간대 '11월 28일 21:00' · 같은 날이면 '21:00' */
function describeWhen(instant, baseInstant) {
  return toDateKey(instant) === toDateKey(baseInstant) ? formatTime(instant) : `${formatDayLabel(toDateKey(instant))} ${formatTime(instant)}`;
}

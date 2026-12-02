import { useId, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import {
  CANCEL_REASON_LABELS,
  confirmCouponUse,
  confirmReservation,
  rejectReservation,
  RESERVATION_STATUS_LABELS,
  visitReservation,
  VISIT_AMOUNT_LIMITS,
} from '@/api/ownerReservations.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import TextField from '@/components/TextField/TextField.jsx';
import { formatDayLabel, formatTime, formatWon, toDateKey } from './reservationFormat.js';
import { describeAppliedCoupon, previewVisit } from './visitPreview.js';
import styles from './OwnerReservations.module.css';

/**
 * 날짜별 목록의 예약 한 건(계약 D4 items[]).
 * 손님은 가린 이름만, 추천은 '추천으로 왔어요' 여부만 보여 준다. 보낸 가게 이름 · 전화번호는 응답에도 없다(FR-CUS-05, FR-RSV-04).
 * '신청' 예약은 승인 · 거절(B7, FR-RSV-03), '확정' 예약은 방문 처리, 쿠폰이 있는 '방문' 예약은 쿠폰 사용 확인(B8)을 한다.
 * referralFeeRate: 목록 응답의 소개 수수료율(설정값, 방문 처리 미리보기용).
 */
export default function ReservationCard({ reservation, referralFeeRate, onDecided, onOutdated }) {
  const { startAt, maskedName, partySize, status, cancelReason, customerType, fromRecommendation, requestNote, depositAmount } =
    reservation;
  const canceled = status === 'canceled';
  // 변경 신청(D8, O-02): 신청 상태이고 바꿀 값이 있으면 확정 예약의 변경 요청이다
  const isChangeRequest = status === 'requested' && (reservation.pendingStartAt != null || reservation.pendingPartySize != null);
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
        <Badge tone={status}>{isChangeRequest ? '변경 요청' : (RESERVATION_STATUS_LABELS[status] ?? status)}</Badge>
      </div>

      {isChangeRequest && <ChangeRequestInfo reservation={reservation} />}

      {/* 손님이 입력한 지연(D14, FR-RSV-10): '손님이 N분 늦어요 · 예상 도착 HH:mm'. 예약 시각은 바뀌지 않는다 */}
      {reservation.expectedArrivalAt && status === 'confirmed' && (
        <p className={styles.delayTag} role="note">
          손님이 {Math.max(0, Math.round((Date.parse(reservation.expectedArrivalAt) - Date.parse(startAt)) / 60_000))}분 늦어요 · 예상 도착{' '}
          <time dateTime={reservation.expectedArrivalAt}>{formatTime(reservation.expectedArrivalAt)}</time>
        </p>
      )}

      {canceled && cancelReason && <p className={styles.cancelReason}>취소 사유: {CANCEL_REASON_LABELS[cancelReason] ?? cancelReason}</p>}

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

      {status === 'requested' &&
        (isChangeRequest ? (
          <ChangeDecisionActions reservation={reservation} onOutdated={onOutdated} />
        ) : (
          <DecisionActions reservation={reservation} onDecided={onDecided} onOutdated={onOutdated} />
        ))}
      {status === 'confirmed' && (
        <VisitAction reservation={reservation} referralFeeRate={referralFeeRate} onDecided={onDecided} onOutdated={onOutdated} />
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
 * 확정 예약의 방문 처리(B8, FR-RSV-09). 방문 금액은 쿠폰 할인 전 결제 금액이다.
 * 입력하는 동안 방문 금액 → 쿠폰 할인 → 할인 후 금액 → 소개 수수료를 미리 보여 주고(visitPreview.js),
 * 확정 할인액은 처리 응답의 couponDiscountAmount를 쓴다. 쿠폰 사용 확인은 방문 처리와 따로 한다(FR-CPN-08).
 */
function VisitAction({ reservation, referralFeeRate, onDecided, onOutdated }) {
  const id = useId();
  const [open, setOpen] = useState(false);
  const [amountText, setAmountText] = useState('');
  const [fieldError, setFieldError] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const who = reservation.maskedName ?? '손님';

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
      onDecided(result, `${who}님 방문을 처리했어요 · ${parts.join(' · ')}.`);
    } catch (caught) {
      if (caught instanceof ApiError && (caught.code === 'conflict' || caught.code === 'not_found')) {
        onOutdated(`${who}님 예약은 확정 상태가 아니라 방문 처리할 수 없어요. 목록을 다시 불러왔어요.`);
        return;
      }
      setError(caught instanceof ApiError ? caught.message : '방문 처리하지 못했어요.');
      setBusy(false);
    }
  }

  if (!open) {
    return (
      <div className={styles.decision}>
        <Button onClick={() => setOpen(true)}>방문 처리</Button>
      </div>
    );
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
        <Button variant="secondary" onClick={() => setOpen(false)} disabled={busy}>
          취소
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
      onDecided({ ...reservation, coupon: { ...reservation.coupon, status: 'used', usedAt: result.usedAt } }, `${reservation.maskedName ?? '손님'}님 쿠폰 사용을 확인했어요 · ${discount}.`);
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

/**
 * O-02 예약 변경 요청(B7, FR-RSV-07): 원래 일시 · 인원과 바뀔 일시 · 인원. O-01 카드 안에 합쳐 보여 준다(07-screens O-02 '합쳐도 된다').
 * 원래 시각과 바뀐 시각 중 이른 쪽까지 승인하지 않으면 변경만 자동 거절된다(원래 예약은 그대로).
 */
function ChangeRequestInfo({ reservation }) {
  const { startAt, partySize, pendingStartAt, pendingPartySize } = reservation;
  const nextStart = pendingStartAt ?? startAt;
  const nextParty = pendingPartySize ?? partySize;
  return (
    <div className={styles.changeBox}>
      <p>
        <span className={styles.changeLabel}>원래</span> {describeWhen(startAt, startAt)} · {partySize}명
      </p>
      <p>
        <span className={styles.changeLabel}>바꿀 값</span> <strong>{describeWhen(nextStart, startAt)} · {nextParty}명</strong>
      </p>
      <p className={styles.cardMeta}>원래 시각과 바뀐 시각 중 이른 쪽까지 승인하지 않으면 변경만 자동 거절되고, 원래 예약은 그대로예요.</p>
    </div>
  );
}

/**
 * 변경 요청의 승인 · 거절(B7, FR-RSV-07). D3 승인 · 거절 API를 그대로 쓴다(D8 「사장님 처리」).
 * 승인: 자리를 다시 확인하고 예약금 차액을 서버가 정산해 바꾼 값으로 확정. 거절: 원래 값으로 확정 유지(취소가 아님).
 * 예약 날짜가 바뀔 수 있어 처리 뒤 목록을 다시 읽는다.
 */
function ChangeDecisionActions({ reservation, onOutdated }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const who = reservation.maskedName ?? '손님';
  const next = `${describeWhen(reservation.pendingStartAt ?? reservation.startAt, reservation.startAt)} · ${reservation.pendingPartySize ?? reservation.partySize}명`;
  const original = `${formatTime(reservation.startAt)} · ${reservation.partySize}명`;

  async function decide(action) {
    setBusy(true);
    setError(null);
    try {
      if (action === 'confirm') {
        await confirmReservation(reservation.id);
        onOutdated(`${who}님 변경을 승인했어요 · 바꾼 값(${next})으로 확정됐고, 예약금 차액은 자동으로 정산돼요.`);
      } else {
        await rejectReservation(reservation.id);
        onOutdated(`${who}님 변경을 거절했어요 · 원래 예약(${original}) 그대로예요.`);
      }
    } catch (caught) {
      if (caught instanceof ApiError && caught.code === 'insufficient_balance') {
        setError('손님 가상 잔액이 모자라 늘어난 예약금을 받을 수 없어요. 변경은 대기 그대로예요.');
      } else if (caught instanceof ApiError && (caught.code === 'conflict' || caught.code === 'not_found')) {
        onOutdated(`${who}님 변경 요청은 이미 처리됐거나 처리할 수 있는 시각이 지났어요. 목록을 다시 불러왔어요.`);
        return;
      } else {
        setError(caught instanceof ApiError ? caught.message : '처리하지 못했어요.');
      }
      setBusy(false);
    }
  }

  return (
    <div className={styles.decision}>
      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      <div className={styles.actions}>
        <Button variant="secondary" onClick={() => decide('reject')} disabled={busy}>
          변경 거절
        </Button>
        <Button onClick={() => decide('confirm')} disabled={busy}>
          변경 승인
        </Button>
      </div>
    </div>
  );
}

/** 신청 예약의 승인 · 거절. 거절은 한 번 더 확인한다(취소 · 환불로 되돌릴 수 없음). */
function DecisionActions({ reservation, onDecided, onOutdated }) {
  const [confirmingReject, setConfirmingReject] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const who = reservation.maskedName ?? '손님';
  const refund = reservation.depositAmount > 0 ? `예약금 ${formatWon(reservation.depositAmount)}은 100% 환불돼요` : '예약금은 없어요';

  async function decide(action) {
    setBusy(true);
    setError(null);
    try {
      if (action === 'confirm') {
        const result = await confirmReservation(reservation.id);
        onDecided(result, `${who}님 예약을 승인했어요 · 손님에게 확정 알림이 가요.`);
      } else {
        const result = await rejectReservation(reservation.id);
        onDecided(result, `${who}님 예약을 거절했어요 · 사유: 가게 측 취소 · ${refund}. 손님에게 알림이 가요.`);
      }
    } catch (caught) {
      if (caught instanceof ApiError && (caught.code === 'conflict' || caught.code === 'not_found')) {
        onOutdated(`${who}님 예약은 이미 처리됐거나 예약 시각이 지나 자동 거절 대상이에요. 목록을 다시 불러왔어요.`);
        return;
      }
      setError(caught instanceof ApiError ? caught.message : '처리하지 못했어요.');
      setBusy(false);
    }
  }

  if (confirmingReject) {
    return (
      <div className={styles.decision}>
        <p className={styles.warning}>거절하면 예약이 취소(사유 ‘가게 측 취소’)되고 {refund}. 되돌릴 수 없어요.</p>
        {error && (
          <p className={styles.error} role="alert">
            {error}
          </p>
        )}
        <div className={styles.actions}>
          <Button variant="secondary" onClick={() => setConfirmingReject(false)} disabled={busy}>
            돌아가기
          </Button>
          <Button variant="danger" onClick={() => decide('reject')} disabled={busy}>
            거절하기
          </Button>
        </div>
      </div>
    );
  }

  return (
    <div className={styles.decision}>
      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      <div className={styles.actions}>
        <Button variant="secondary" onClick={() => setConfirmingReject(true)} disabled={busy}>
          거절
        </Button>
        <Button onClick={() => decide('confirm')} disabled={busy}>
          승인
        </Button>
      </div>
    </div>
  );
}

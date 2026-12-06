import { useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import styles from './MyReservationsPage.module.css';

const isChangePending = (reservation) => Boolean(reservation.pendingStartAt || reservation.pendingPartySize);
const won = (amount) => `${amount.toLocaleString('ko-KR')}원`;

/** 지금 취소하면 받는 환불 안내(cancelable · refundIfCanceled, D13 · C13): 100% · 일부 · 예약금 없음 · 마감 뒤 불가 */
function refundText(reservation) {
  if (!reservation.cancelable) return '가게 취소 마감이 지나 취소 · 변경할 수 없어요.';
  const refund = reservation.refundIfCanceled ?? 0;
  if (!reservation.depositAmount) return '예약금이 없는 예약이라 바로 취소돼요.';
  if (refund >= reservation.depositAmount) return `지금 취소하면 예약금 ${won(refund)}을 전부 돌려받아요.`;
  if (refund > 0) return `지금 취소하면 예약금 ${won(reservation.depositAmount)} 중 ${won(refund)}만 돌려받아요(일부 환불).`;
  return `지금 취소하면 예약금 ${won(reservation.depositAmount)}은 돌려받지 못해요.`;
}

/**
 * 앞으로 갈 예약의 변경 · 취소(G-04 회원 · G-13 비회원 공용). 변경은 확정 · 마감 전 · 변경 대기 아님(D8), 취소는 마감 전(D6).
 * cancel: 취소 요청 함수(회원 cancelReservation · 비회원 cancelGuestReservation), changeTo: 변경 화면 주소.
 */
export default function ReservationActions({ reservation, storeName, hasNextCourse = false, onChanged, cancel, changeTo, delayTo = null }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const changeable = reservation.status === 'confirmed' && reservation.cancelable && !isChangePending(reservation);

  async function submitCancel() {
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      await cancel(reservation.id);
      onChanged();
    } catch (cancelError) {
      const code = cancelError instanceof ApiError ? cancelError.code : null;
      if (code === 'conflict') setError('가게 취소 마감이 지나 취소할 수 없어요.');
      else if (code === 'not_found') setError('예약을 찾을 수 없어요. 목록을 다시 불러와 주세요.');
      else setError('취소하지 못했어요. 잠시 뒤 다시 시도해 주세요.');
      setBusy(false);
    }
  }

  return (
    <div className={styles.actions}>
      <p className={styles.cap}>{refundText(reservation)}</p>
      {reservation.status === 'requested' && !isChangePending(reservation) && reservation.cancelable && <p className={styles.cap}>변경은 가게가 확정한 뒤에 할 수 있어요.</p>}
      {confirming ? (
        <div className={styles.confirm} role="alertdialog" aria-label="예약 취소 확인">
          <p className={styles.confirmText}>
            {storeName} 예약을 취소할까요?{hasNextCourse ? ' 다음 코스 예약은 그대로 남아요.' : ''}
          </p>
          <div className={styles.actionButtons}>
            <button type="button" className={`${styles.actionButton} ${styles.danger}`} disabled={busy} onClick={submitCancel}>
              {busy ? '취소하는 중…' : '예약 취소하기'}
            </button>
            <button type="button" className={styles.actionButton} disabled={busy} onClick={() => setConfirming(false)}>
              그대로 두기
            </button>
          </div>
        </div>
      ) : (
        <div className={delayTo ? `${styles.actionButtons} ${styles.actionButtons3}` : styles.actionButtons}>
          {changeable ? (
            <Link to={changeTo} className={styles.actionButton}>
              변경
            </Link>
          ) : (
            <button type="button" className={styles.actionButton} disabled>
              변경
            </button>
          )}
          <button type="button" className={styles.actionButton} disabled={!reservation.cancelable} onClick={() => setConfirming(true)}>
            취소
          </button>
          {/* 목업: 변경 · 취소 · 도착 시간(G-07). 확정 예약만(D14) — 회원 · 비회원(#573) */}
          {delayTo && (
            <Link to={delayTo} className={styles.actionButton}>
              도착 시간
            </Link>
          )}
        </div>
      )}
      {error && (
        <p className={styles.cap} role="alert">
          {error}
        </p>
      )}
    </div>
  );
}

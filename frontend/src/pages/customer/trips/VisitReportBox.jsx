import { useState } from 'react';
import { ApiError } from '@/api/client.js';
import { myVisitReportStatusText, reportVisit } from '@/api/visitReports.js';
import styles from './MyReservationsPage.module.css';

const won = (amount) => `${(amount ?? 0).toLocaleString('ko-KR')}원`;

/** 신고 종류: 방문 처리된 예약은 금액 신고, 자동 취소된 예약은 미처리 신고(C23). 그 밖은 신고 없음 */
function reportTypeOf(reservation) {
  if (reservation.status === 'visited') return 'amount';
  if (reservation.status === 'canceled' && reservation.cancelReason === 'auto_canceled') return 'not_processed';
  return null;
}

const COPY = Object.freeze({
  amount: { button: '금액이 달라요', confirm: '가게가 기록한 금액과 실제 결제 금액이 다르다고 신고할까요?' },
  not_processed: { button: '방문했어요', confirm: '방문했는데 방문 처리가 안 됐다고 신고할까요?' },
});

/**
 * 내 예약(G-04)의 방문 금액과 신고(FR-STL-07 · 08, A31). 방문 처리된 예약은 결제 금액 · 쿠폰 할인 · 할인 후 금액(수수료 없음)과 '금액이 달라요',
 * 자동 취소된 예약은 '방문했어요'. 손님은 금액을 적지 않는다(11-29). 신고한 예약은 처리 상태 · 인정 금액 · 정산 확정(읽기 전용)을 보인다(C24).
 * 아직 신고하지 않은 예약은 그 달 정산이 확정됐는지 알 수 없어, 서버가 409로 거절하면 잠근다(C 협의).
 */
export default function VisitReportBox({ reservation, reports, onReported }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null); // { message, locked }
  const type = reportTypeOf(reservation);
  if (!type) return null;
  const report = reports.find((item) => item.reservationId === reservation.id && item.type === type);

  async function submit() {
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      onReported(await reportVisit(reservation.id, type));
      setConfirming(false);
    } catch (submitError) {
      const code = submitError instanceof ApiError ? submitError.code : null;
      if (code === 'conflict') setError({ message: '이 예약은 지금 신고할 수 없어요. 그 달 정산이 확정됐거나 이미 신고한 예약이에요.', locked: true });
      else if (code === 'not_found') setError({ message: '예약을 찾을 수 없어요. 목록을 다시 불러와 주세요.', locked: true });
      else setError({ message: '신고하지 못했어요. 잠시 뒤 다시 시도해 주세요.', locked: false });
      setConfirming(false);
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className={styles.actions}>
      {type === 'amount' && reservation.visitAmount != null && (
        <dl className={styles.amounts} aria-label="방문 금액">
          <div>
            <dt>결제 금액</dt>
            <dd className={styles.num}>{won(reservation.visitAmount)}</dd>
          </div>
          <div>
            <dt>쿠폰 할인</dt>
            <dd className={styles.num}>{reservation.couponDiscount ? `−${won(reservation.couponDiscount)}` : '없음'}</dd>
          </div>
          <div>
            <dt>할인 후 금액</dt>
            <dd className={styles.num}>
              <b>{won(reservation.amountAfterDiscount ?? reservation.visitAmount)}</b>
            </dd>
          </div>
        </dl>
      )}
      {report ? (
        <div className={styles.note}>
          {COPY[type].button} 신고 · {myVisitReportStatusText(report)}
          {/* C24: 인정된 신고만 인정 금액(수수료 없음), 정산이 확정된 달이면 읽기 전용 이력 */}
          {report.acceptedAmount != null && <div className={styles.num}>인정 금액 {won(report.acceptedAmount)}</div>}
          {report.monthConfirmed && <div className={styles.reportLocked}>그 달 정산이 확정돼 지난 기록으로만 볼 수 있어요.</div>}
        </div>
      ) : confirming ? (
        <div className={styles.confirm} role="alertdialog" aria-label="신고 확인">
          <p className={styles.confirmText}>{COPY[type].confirm}</p>
          <p className={styles.cap}>금액은 적지 않아도 돼요. 상인회가 가게에 확인한 뒤 처리해요.</p>
          <div className={styles.actionButtons}>
            <button type="button" className={`${styles.actionButton} ${styles.danger}`} disabled={busy} onClick={submit}>
              {busy ? '신고하는 중…' : '신고하기'}
            </button>
            <button type="button" className={styles.actionButton} disabled={busy} onClick={() => setConfirming(false)}>
              그만두기
            </button>
          </div>
        </div>
      ) : (
        <button type="button" className={`${styles.actionButton} ${styles.reportButton}`} disabled={Boolean(error?.locked)} onClick={() => setConfirming(true)}>
          {COPY[type].button}
        </button>
      )}
      {error && (
        <p className={styles.cap} role="alert">
          {error.message}
        </p>
      )}
    </div>
  );
}

import { useId, useState } from 'react';
import { ApiError } from '@/api/client.js';
import { updateMyStoreStatus } from '@/api/ownerStore.js';
import { BUSINESS_STATUS_LABELS } from '@/api/stores.js';
import Button from '@/components/Button/Button.jsx';
import styles from './ReservationSettings.module.css';

// 바꾸면 어떻게 되는지(07-screens O-03, FR-STO-02 · FR-CPN-07, E28 #492 · 12-04 최종 계약 6장). 실제 발급 · 추천 판정은 서버가 한다
const STATUS_EFFECTS = {
  open: '예약을 받고 추천 후보에 들어가요.',
  paused: '휴업 중에는 새 예약을 받지 않고, 새 가게 쿠폰 발급과 추천도 멈춰요. 손님이 이미 받은 쿠폰과 예약에 적용된 쿠폰은 그대로예요. 직접 영업을 다시 시작하면 발급 · 추천도 원래 조건대로 돌아와요.',
  closed: '운영 중단이면 새 예약 · 새 쿠폰 발급 · 추천이 모두 멈춰요. 예약에 이어지지 않은 미사용 쿠폰만 적용 취소되고(그 쿠폰의 30일 제한은 풀려요), 예약에 적용된 쿠폰과 방문한 예약의 쿠폰은 그대로예요.',
};
const PAUSE_EFFECT = '예약 받기를 잠시 멈추면 새 예약과 예약 목적 추천에서 빠져요. 영업 중이면 가게 쿠폰은 원래 조건대로 발급되고, 이미 받은 예약과 쿠폰은 그대로예요.';

/**
 * O-03 영업 상태 · 예약 받기(B10, FR-STO-02). 사장님이 직접 바꾸고 바로 반영된다(C22).
 * 이미 받은 예약은 그대로 둔다. 영업시간 · 휴무일은 O-12(B24).
 */
export default function StoreStatusForm({ store, onSaved }) {
  const id = useId();
  const [businessStatus, setBusinessStatus] = useState(store.businessStatus);
  const [reservationEnabled, setReservationEnabled] = useState(store.reservationEnabled);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(null);
  const changed = businessStatus !== store.businessStatus || reservationEnabled !== store.reservationEnabled;

  async function submit(event) {
    event.preventDefault();
    setSaving(true);
    setError(null);
    try {
      const saved = await updateMyStoreStatus({ businessStatus, reservationEnabled });
      onSaved(saved);
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : '저장하지 못했어요.');
    } finally {
      setSaving(false);
    }
  }

  return (
    <form className={styles.card} onSubmit={submit} aria-labelledby={`${id}-title`}>
      <div className={styles.cardHead}>
        <h2 id={`${id}-title`} className={styles.sectionTitle}>
          영업 상태 · 예약 받기
        </h2>
        <span className={store.reservable ? styles.stateOn : styles.stateOff}>{store.reservable ? '지금 예약 받는 중' : '지금 예약 안 받음'}</span>
      </div>

      <fieldset className={styles.fieldset}>
        <legend className={styles.label}>영업 상태</legend>
        <div className={styles.choices}>
          {Object.entries(BUSINESS_STATUS_LABELS).map(([value, label]) => (
            <label key={value} className={styles.choice}>
              <input type="radio" name={`${id}-status`} value={value} checked={businessStatus === value} onChange={() => setBusinessStatus(value)} />
              {label}
            </label>
          ))}
        </div>
        <p className={businessStatus === 'open' ? styles.hint : styles.warning}>{STATUS_EFFECTS[businessStatus]}</p>
      </fieldset>

      <fieldset className={styles.fieldset}>
        <legend className={styles.label}>예약 받기</legend>
        <div className={styles.choices}>
          <label className={styles.choice}>
            <input type="radio" name={`${id}-accept`} checked={reservationEnabled} onChange={() => setReservationEnabled(true)} />
            받는 중
          </label>
          <label className={styles.choice}>
            <input type="radio" name={`${id}-accept`} checked={!reservationEnabled} onChange={() => setReservationEnabled(false)} />
            잠시 멈춤
          </label>
        </div>
        {!reservationEnabled && <p className={styles.warning}>{PAUSE_EFFECT}</p>}
      </fieldset>

      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      <Button type="submit" disabled={saving || !changed} block>
        {saving ? '저장 중' : changed ? '영업 상태 저장' : '바뀐 내용 없음'}
      </Button>
    </form>
  );
}

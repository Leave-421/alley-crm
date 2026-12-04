import { useEffect, useState } from 'react';
import { getMyWithdrawalFees, getStoreWithdrawalFees } from '@/api/stores.js';
import Button from '@/components/Button/Button.jsx';
import { formatMonth, formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';

/**
 * 최종 탈퇴 조건 확인(B21 후속, CONTRACTS_API.md 「최종 탈퇴 조건」 C7 후속 2 #401 · #434). O-16(사장님, storeId 없음) · A-09(상인회, storeId)가 같이 쓴다.
 * ① 남은 예약: openReservationCount(남은 신청 · 확정 예약 수). 0보다 크면 탈퇴 처리가 거절된다.
 * ② 관련 달 정산 확정: items는 그 가게 예약이 있는 달 · 소개 수수료를 낸 달마다 한 줄(수수료가 없는 달은 fee 0).
 *    confirmed: false인 달이 '확정을 기다리는 달'이고, 하나라도 있으면 탈퇴 처리가 거절된다. 금액은 월 정산(A-04)과 같다(정정 차액 포함).
 * 탈퇴 신청은 언제나 받고, 두 조건은 상인회 최종 처리 때만 확인한다. 예약도 수수료도 없으면 신청 뒤 바로 처리할 수 있다.
 * showAll: 확정된 달까지 모두 보여 준다(A-09 '달별 금액과 확정 여부'). 없으면 확정을 기다리는 달만.
 */
export default function WithdrawalFees({ storeId = null, showAll = false }) {
  const [reloadCount, setReloadCount] = useState(0);
  const key = `${storeId ?? 'mine'}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', openReservationCount: 0, items: [], error: null });
  const state = result.key === key || (result.status === 'ready' && String(result.key).split('#')[0] === key.split('#')[0]) ? result : { status: 'loading', openReservationCount: 0, items: [], error: null };

  useEffect(() => {
    let active = true;
    const id = key.split('#')[0];
    (id === 'mine' ? getMyWithdrawalFees() : getStoreWithdrawalFees(id))
      .then((data) => {
        if (active) setResult({ key, status: 'ready', openReservationCount: data.openReservationCount ?? 0, items: data.items ?? [], error: null });
      })
      .catch((error) => {
        if (active) setResult({ key, status: 'error', openReservationCount: 0, items: [], error });
      });
    return () => {
      active = false;
    };
  }, [key]);

  if (state.status === 'loading') return <p role="status">남은 예약과 달별 정산을 불러오고 있어요.</p>;
  if (state.status === 'error') {
    return (
      <div role="alert">
        <p className={styles.error}>남은 예약과 달별 정산을 불러오지 못했어요. {state.error?.message}</p>
        <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
          다시 불러오기
        </Button>
      </div>
    );
  }

  const open = state.openReservationCount;
  const waiting = state.items.filter((item) => !item.confirmed);
  const shown = showAll ? state.items : waiting;
  const waitingTotal = waiting.reduce((sum, item) => sum + item.fee, 0);
  const ready = open === 0 && waiting.length === 0;
  return (
    <div>
      <p className={open > 0 ? styles.error : styles.hint}>
        {open > 0 ? `남은 신청 · 확정 예약 ${open}건 — 방문 처리하거나 자동 처리로 끝나야 탈퇴할 수 있어요.` : '남은 신청 · 확정 예약이 없어요.'}
      </p>
      {state.items.length === 0 ? (
        <p className={styles.hint}>예약 · 소개 수수료가 있는 달이 없어요.</p>
      ) : (
        <>
          {shown.length > 0 && (
            <ul aria-label={showAll ? '달별 소개 수수료와 정산 확정 여부' : '확정을 기다리는 달'}>
              {shown.map((item) => (
                <li key={item.month}>
                  {formatMonth(item.month)} · {item.fee === 0 ? '소개 수수료 없음' : `소개 수수료 ${formatWon(item.fee)}`} · {item.confirmed ? '확정' : '확정을 기다리는 달'}
                </li>
              ))}
            </ul>
          )}
          {waiting.length > 0 ? (
            <p className={styles.error}>
              확정을 기다리는 달 {waiting.length}개{waitingTotal > 0 ? ` · 소개 수수료 합계 ${formatWon(waitingTotal)}` : ''}. 상인회가 이 달 정산을 확정해야 탈퇴할 수 있어요.
            </p>
          ) : (
            <p className={styles.hint}>확정을 기다리는 달이 없어요.</p>
          )}
        </>
      )}
      {ready && <p className={styles.notice}>남은 예약도, 확정을 기다리는 달도 없어요. {storeId ? '지금 바로 탈퇴를 처리할 수 있어요.' : '신청한 뒤 상인회가 바로 처리할 수 있어요.'}</p>}
    </div>
  );
}

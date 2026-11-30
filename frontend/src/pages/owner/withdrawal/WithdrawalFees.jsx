import { useEffect, useState } from 'react';
import { getMyWithdrawalFees, getStoreWithdrawalFees } from '@/api/stores.js';
import Button from '@/components/Button/Button.jsx';
import { formatMonth, formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';

/**
 * 탈퇴 전 달별 소개 수수료(B21 후속, CONTRACTS_API.md C7 후속 #380). O-16(사장님, storeId 없음) · A-09(상인회, storeId)가 같이 쓴다.
 * 확정 전(confirmed: false) 달이 미정산이고, 하나라도 있으면 탈퇴 신청 · 처리가 거절된다. 금액은 월 정산(A-04)과 같다(정정 차액 포함).
 * showAll: 확정된 달까지 모두 보여 준다(A-09 '달별 금액과 확정 여부'). 없으면 미정산 달만.
 */
export default function WithdrawalFees({ storeId = null, showAll = false }) {
  const [reloadCount, setReloadCount] = useState(0);
  const key = `${storeId ?? 'mine'}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', items: [], error: null });
  const state = result.key === key ? result : { status: 'loading', items: [], error: null };

  useEffect(() => {
    let active = true;
    const id = key.split('#')[0];
    (id === 'mine' ? getMyWithdrawalFees() : getStoreWithdrawalFees(id))
      .then((data) => {
        if (active) setResult({ key, status: 'ready', items: data.items ?? [], error: null });
      })
      .catch((error) => {
        if (active) setResult({ key, status: 'error', items: [], error });
      });
    return () => {
      active = false;
    };
  }, [key]);

  if (state.status === 'loading') return <p role="status">달별 소개 수수료를 불러오고 있어요.</p>;
  if (state.status === 'error') {
    return (
      <div role="alert">
        <p className={styles.error}>달별 소개 수수료를 불러오지 못했어요. {state.error?.message}</p>
        <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
          다시 불러오기
        </Button>
      </div>
    );
  }

  const unsettled = state.items.filter((item) => !item.confirmed);
  const shown = showAll ? state.items : unsettled;
  const unsettledTotal = unsettled.reduce((sum, item) => sum + item.fee, 0);
  return (
    <div>
      {state.items.length === 0 ? (
        <p className={styles.hint}>낸 소개 수수료가 없어요.</p>
      ) : (
        <>
          {shown.length > 0 && (
            <ul aria-label={showAll ? '달별 소개 수수료' : '확정 전 달의 소개 수수료'}>
              {shown.map((item) => (
                <li key={item.month}>
                  {formatMonth(item.month)} · {formatWon(item.fee)} · {item.confirmed ? '확정' : '확정 전'}
                </li>
              ))}
            </ul>
          )}
          {unsettled.length > 0 ? (
            <p className={styles.error}>
              확정 전 {unsettled.length}개 달 · 합계 {formatWon(unsettledTotal)}. 상인회가 이 달 정산을 확정해야 탈퇴할 수 있어요.
            </p>
          ) : (
            <p className={styles.hint}>확정하지 않은 정산 달이 없어요.</p>
          )}
        </>
      )}
    </div>
  );
}

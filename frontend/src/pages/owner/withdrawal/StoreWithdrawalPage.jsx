import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import { getMyStoreJoin, requestStoreWithdrawal } from '@/api/stores.js';
import Button from '@/components/Button/Button.jsx';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import pageStyles from './StoreWithdrawalPage.module.css';
import WithdrawalFees from './WithdrawalFees.jsx';
import ArrowLink from '@/components/ArrowLink/ArrowLink.jsx';

/**
 * O-16 가게 탈퇴 신청(B21). 기준: 07-screens O-16, FR-STO-03, FR-CPN-04 · 07, CONTRACTS_API.md C7.
 * 사장님이 신청하고 상인회가 A-09에서 처리한다. 철회는 없다.
 * 신청 중에는 새 예약 · 예약 변경(D25 #359) · 추천 노출 · 오늘의 코스 · 새 가게 쿠폰 발급(E #367)이 멈추고, 기존 예약과 이미 발급된 쿠폰은 유지된다.
 * 승인된 가게면 언제나 신청할 수 있다(#401). 남은 예약 · 정산 확정은 상인회 최종 처리 때만 확인하므로, 신청 전에 남은 예약 수와 확정을 기다리는 달을 보여 준다(#434).
 */
export default function StoreWithdrawalPage() {
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', join: null, error: null });
  const [requested, setRequested] = useState(null); // 신청 뒤 서버가 돌려준 StoreJoin
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const state = result.key === reloadCount || (result.key != null && result.status === 'ready') ? result : { status: 'loading', join: null, error: null };
  const join = requested ?? state.join;

  useEffect(() => {
    let active = true;
    getMyStoreJoin()
      .then((data) => {
        if (active) setResult({ key: reloadCount, status: 'ready', join: data, error: null });
      })
      .catch((caught) => {
        if (active) setResult({ key: reloadCount, status: 'error', join: null, error: caught });
      });
    return () => {
      active = false;
    };
  }, [reloadCount]);

  async function submit() {
    setBusy(true);
    setError(null);
    try {
      setRequested(await requestStoreWithdrawal());
      setConfirming(false);
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : '탈퇴를 신청하지 못했어요.');
      setConfirming(false);
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className={`${styles.page} ${pageStyles.page}`}>
      <header className={styles.intro}>
        <h1 className={styles.title}>가게 탈퇴 신청</h1>
        <p className={styles.lead}>신청하면 상인회가 확인한 뒤 처리해요.</p>
      </header>

      <section className={styles.section} aria-labelledby="withdraw-before">
        <h2 id="withdraw-before" className={styles.sectionTitle}>
          신청하기 전에 확인해 주세요
        </h2>
        <article className={styles.card}>
          <h3 className={styles.cardTitle}>신청하면 바로 바뀌는 것</h3>
          <p className={styles.hint}>탈퇴를 신청하면 새로운 예약과 예약 변경, 추천 노출, 새 쿠폰 발급이 중단돼요. 기존 예약과 이미 발급된 쿠폰은 유지돼요.</p>
        </article>
        {/* 최종 탈퇴 조건(C · D · E 합의, D 요청 문구): 신청 · 확정 예약이 없고, 예약이 있는 모든 달의 정산이 확정돼야 한다 */}
        <article className={styles.card}>
          <h3 className={styles.cardTitle}>탈퇴가 처리되기까지</h3>
          <ul className={styles.hint}>
            <li>신청 · 확정된 예약이 남아 있지 않아야 해요.</li>
            <li>우리 가게 예약이 있는 모든 달의 정산이 확정돼야 해요.</li>
          </ul>
          <p className={styles.hint}>마지막 예약 달의 정산은 다음 달 8일부터 확정할 수 있어서, 신청부터 탈퇴 처리까지 최대 5 ~ 6주 걸릴 수 있어요.</p>
        </article>
        <article className={styles.card}>
          <h3 className={styles.cardTitle}>남은 예약 · 확정을 기다리는 달</h3>
          <p className={styles.hint}>신청은 언제든 할 수 있어요. 아래가 남아 있으면 상인회가 탈퇴를 처리할 수 없어 처리까지 기다려야 해요.</p>
          <WithdrawalFees />
          <ArrowLink to="/owner/settlement">소개 · 정산 보기</ArrowLink>
        </article>
        <article className={styles.card}>
          <h3 className={styles.cardTitle}>받아 둔 쿠폰</h3>
          <p className={styles.hint}>탈퇴가 처리되면 예약에 이어지지 않은 우리 가게 미사용 쿠폰은 적용 취소되고, 그 쿠폰의 30일 제한(같은 가게 쿠폰)이 풀려요. 방문한 예약의 쿠폰 · 할인 기록은 그대로예요.</p>
        </article>
        <article className={styles.card}>
          <h3 className={styles.cardTitle}>지도와 추천</h3>
          <p className={styles.hint}>탈퇴가 처리되면 가게 목록 · 지도 · 다음 방문 추천에서 빠지고, 사장님 기능은 쓸 수 없어요. 방문 이력 · 수수료 기록은 집계에만 남아요.</p>
        </article>
      </section>

      {state.status === 'loading' && !requested && <p role="status">가게 상태를 불러오고 있어요.</p>}
      {state.status === 'error' && !requested && (
        <section className={styles.card} role="alert">
          <p>가게 상태를 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}

      {join?.joinStatus === 'withdraw_requested' && (
        <p className={styles.notice} role="status">
          탈퇴를 신청했어요. 남은 예약이 끝나고 예약이 있는 모든 달의 정산이 확정되면 상인회가 처리해요(최대 5 ~ 6주). 그동안 새 예약 · 예약 변경 · 추천 노출 · 새 쿠폰
          발급은 멈추고, 기존 예약과 이미 발급된 쿠폰은 그대로예요.
        </p>
      )}

      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}

      {join?.joinStatus === 'approved' &&
        (confirming ? (
          <div className={styles.confirmBox}>
            <p>가게 탈퇴를 신청할까요? 신청한 뒤에는 취소할 수 없어요.</p>
            <div className={styles.actions}>
              <Button variant="secondary" onClick={() => setConfirming(false)} disabled={busy}>
                돌아가기
              </Button>
              <Button onClick={submit} disabled={busy}>
                {busy ? '신청 중' : '탈퇴 신청하기'}
              </Button>
            </div>
          </div>
        ) : (
          <Button variant="secondary" onClick={() => setConfirming(true)}>
            탈퇴 신청하기
          </Button>
        ))}
    </main>
  );
}

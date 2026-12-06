import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import { getStoreJoins, STORE_ALLEY_LABELS, STORE_CATEGORY_LABELS, withdrawStore } from '@/api/stores.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import { formatDayLabel, toDateKey } from '@/pages/owner/reservations/reservationFormat.js';
import WithdrawalFees from '@/pages/owner/withdrawal/WithdrawalFees.jsx';
import ArrowLink from '@/components/ArrowLink/ArrowLink.jsx';

const PAGE_SIZE = 20;

/**
 * A-09 탈퇴 처리(B21). 기준: 07-screens A-09, FR-STO-03, FR-CPN-04 · 07, CONTRACTS_API.md C7.
 * 사장님이 신청한 탈퇴(withdraw_requested)를 처리한다. 최종 탈퇴 조건(남은 예약 없음 · 관련 달 정산 확정, #401)이 안 맞으면 서버가 409로 거절하고, 그 사유를 보여 준다.
 * 신청마다 신청일(StoreJoin.withdrawRequestedAt), 남은 예약 수와 달별 소개 수수료 · 확정 여부(#434)를 보여 준다. 예약이 없는 가게는 바로 처리할 수 있다.
 */
export default function StoreWithdrawalsPage() {
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', items: [], total: 0, error: null });
  const [notice, setNotice] = useState(null);
  const state = result.key === reloadCount || (result.key != null && result.status === 'ready') ? result : { status: 'loading', items: [], total: 0, error: null };

  useEffect(() => {
    let active = true;
    getStoreJoins({ status: 'withdraw_requested', page: 0, size: PAGE_SIZE })
      .then((page) => {
        if (active) setResult({ key: reloadCount, status: 'ready', items: page.items ?? [], total: page.totalElements ?? 0, error: null });
      })
      .catch((error) => {
        if (active) setResult({ key: reloadCount, status: 'error', items: [], total: 0, error });
      });
    return () => {
      active = false;
    };
  }, [reloadCount]);

  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>탈퇴 처리</h1>
        <p className={styles.lead}>사장님이 신청한 가게 탈퇴를 처리해요. 신청 중인 가게는 새 예약 · 예약 변경 · 추천 노출 · 새 쿠폰 발급이 멈춰 있고, 기존 예약과 이미 발급된 쿠폰은 유지돼요.</p>
      </header>
      <nav aria-label="탈퇴 처리 바로가기">
        <ArrowLink to="/association/stores/manage">가게 관리</ArrowLink>
      </nav>

      <p className={styles.warning}>
        탈퇴는 ① 신청 · 확정된 예약이 남아 있지 않고 ② 그 가게 예약이 있는 모든 달의 정산이 확정돼야 처리할 수 있어요. 마지막 예약 달은 다음 달 8일부터 확정할 수 있어서,
        신청 뒤 처리까지 최대 5 ~ 6주 걸릴 수 있어요. <Link to="/association/settlement">정산 확정하러 가기 ›</Link>
      </p>

      {notice && (
        <p className={styles.notice} role="status">
          {notice}
        </p>
      )}

      {state.status === 'loading' && <p role="status">탈퇴 신청을 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>탈퇴 신청을 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}
      {state.status === 'ready' &&
        (state.items.length === 0 ? (
          <p className={styles.hint}>탈퇴 신청한 가게가 없어요.</p>
        ) : (
          <ul className={styles.cards} aria-label={`탈퇴 신청 ${state.total}곳`}>
            {state.items.map((join) => (
              <li key={join.storeId}>
                <WithdrawalCard
                  join={join}
                  onDone={(message) => {
                    setNotice(message);
                    setReloadCount((value) => value + 1);
                  }}
                />
              </li>
            ))}
          </ul>
        ))}
    </main>
  );
}

/** 탈퇴 신청 한 곳: 가게 · 업종 · 골목 · '사장님이 신청', 확인 뒤 탈퇴 처리 */
function WithdrawalCard({ join, onDone }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);

  async function run() {
    setBusy(true);
    setError(null);
    try {
      await withdrawStore(join.storeId);
      onDone(`‘${join.name}’ 탈퇴를 처리했어요. 가게 목록 · 지도 · 추천에서 빠졌어요.`);
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : '탈퇴를 처리하지 못했어요.');
      setConfirming(false);
    } finally {
      setBusy(false);
    }
  }

  return (
    <article className={styles.card}>
      <div className={styles.cardHead}>
        <h3 className={styles.cardTitle}>{join.name}</h3>
        <Badge tone="requested">사장님이 신청</Badge>
      </div>
      <dl className={styles.facts}>
        <div>
          <dt>업종 · 골목</dt>
          <dd>
            {STORE_CATEGORY_LABELS[join.category] ?? join.category} · {STORE_ALLEY_LABELS[join.alley] ?? join.alley}
          </dd>
        </div>
        <div>
          <dt>신청일</dt>
          {/* withdrawRequestedAt(#380): 칸이 생기기 전(#373) 신청은 null이라 날짜 없이 */}
          <dd>{join.withdrawRequestedAt ? formatDayLabel(toDateKey(join.withdrawRequestedAt)) : '기록 없음'}</dd>
        </div>
      </dl>
      <div>
        <h4 className={styles.label}>남은 예약 · 달별 정산</h4>
        <WithdrawalFees storeId={join.storeId} showAll />
      </div>
      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      {confirming ? (
        <div className={styles.confirmBox}>
          <p>‘{join.name}’ 탈퇴를 처리할까요? 되돌릴 수 없어요.</p>
          <ul className={styles.hint}>
            <li>예약에 이어지지 않은 이 가게의 미사용 쿠폰은 적용 취소되고, 그 쿠폰의 30일 제한이 풀려요. 방문한 예약의 쿠폰 · 할인 기록은 그대로예요.</li>
            <li>가게 목록 · 지도 · 다음 방문 추천에서 빠지고, 사장님 기능은 쓸 수 없어요.</li>
            <li>방문 이력 · 수수료 기록은 지우지 않고 집계에만 남아요. 이미 받은 예약은 바뀌지 않아요.</li>
          </ul>
          <div className={styles.actions}>
            <Button variant="secondary" onClick={() => setConfirming(false)} disabled={busy}>
              돌아가기
            </Button>
            <Button onClick={run} disabled={busy}>
              {busy ? '처리 중' : '탈퇴 처리하기'}
            </Button>
          </div>
        </div>
      ) : (
        <Button variant="secondary" onClick={() => setConfirming(true)}>
          탈퇴 처리
        </Button>
      )}
    </article>
  );
}

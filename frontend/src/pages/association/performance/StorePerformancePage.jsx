import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { CANCEL_RATE_REASON_LABELS, getStorePerformance } from '@/api/storePerformance.js';
import Button from '@/components/Button/Button.jsx';
import { formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';

const BELOW_MINIMUM = '5명 미만';
const REASONS = Object.keys(CANCEL_RATE_REASON_LABELS);

/** 0.2 → '20%' */
const formatRate = (rate) => `${Math.round(rate * 1000) / 10}%`;
const count = (value, unit) => `${value.toLocaleString('ko-KR')}${unit}`;

/**
 * A-02 가게 성과 비교(B17). 기준: 07-screens A-02, FR-ANL-04 · 05 · 07, CONTRACTS_API.md C19.
 * 가게별 예약 · 방문 수와 취소율(전체 · 사유별), 소개 실적(보낸 · 받은 손님, 낸 수수료), 재방문율, 수락률. 전체 기간.
 * 칸마다 고유 손님이 1 ~ 4명이면 '5명 미만'으로 숨긴다(FR-ANL-05). 취소는 다른 지표와 섞지 않고 따로 보여 준다(FR-ANL-07).
 * 상대 가게는 응답에 없다. 가게 관리(A-05)는 이 탭 안에서 들어간다(07-screens A-02 이동).
 */
export default function StorePerformancePage() {
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  const state = result.key === reloadCount ? result : { status: 'loading', data: null, error: null };

  useEffect(() => {
    let active = true;
    getStorePerformance()
      .then((data) => {
        if (active) setResult({ key: reloadCount, status: 'ready', data, error: null });
      })
      .catch((error) => {
        if (active) setResult({ key: reloadCount, status: 'error', data: null, error });
      });
    return () => {
      active = false;
    };
  }, [reloadCount]);

  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>가게 성과 비교</h1>
        <p className={styles.lead}>참여 가게의 예약 · 취소, 소개 실적, 재방문율, 코스 제안 수락률을 가게별로 봐요(전체 기간). 5명 미만 묶음은 숫자를 숨겨요.</p>
      </header>
      <nav aria-label="가게 성과 바로가기">
        <Link to="/association/stores/manage">가게 관리 ›</Link>
      </nav>

      {state.status === 'loading' && <p role="status">가게 성과를 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>가게 성과를 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}
      {state.status === 'ready' &&
        (state.data.stores.length === 0 ? (
          <p className={styles.hint}>아직 참여 가게가 없어요.</p>
        ) : (
          <>
            <p className={styles.hint}>
              취소율은 결과가 정해진 예약(방문 + 취소) 중 취소 비율이에요. 재방문율은 {state.data.revisitDays}일 안에 다른 날 다시 온 손님 비율, 수락률은 이 가게 예약에 보여 준 다음 코스 제안 중 소개가 확정된 비율이에요.
            </p>
            <ul className={styles.cards} aria-label="가게별 성과(이름 순)">
              {state.data.stores.map((store) => (
                <li key={store.storeId}>
                  <StoreCard store={store} />
                </li>
              ))}
            </ul>
          </>
        ))}
    </main>
  );
}

/** 가게 한 곳: 예약 · 취소 / 소개 실적 / 재방문율 · 수락률 */
function StoreCard({ store }) {
  const { reservations, referral, revisit, acceptance } = store;
  return (
    <article className={styles.card}>
      <div className={styles.cardHead}>
        <h3 className={styles.cardTitle}>{store.storeName}</h3>
      </div>

      <h4 className={styles.label}>예약 · 취소</h4>
      {reservations.belowMinimum ? (
        <p className={styles.muted}>{BELOW_MINIMUM}</p>
      ) : (
        <dl className={styles.facts}>
          <div>
            <dt>예약</dt>
            <dd>{count(reservations.total, '건')}</dd>
          </div>
          <div>
            <dt>방문</dt>
            <dd>{count(reservations.visited, '건')}</dd>
          </div>
          <div>
            <dt>취소</dt>
            <dd>
              {count(reservations.canceled, '건')}
              {reservations.cancelRate != null && ` · 취소율 ${formatRate(reservations.cancelRate)}`}
            </dd>
          </div>
          {reservations.cancelRateByReason &&
            REASONS.map((reason) => (
              <div key={reason}>
                <dt>{CANCEL_RATE_REASON_LABELS[reason]}</dt>
                <dd>{formatRate(reservations.cancelRateByReason[reason] ?? 0)}</dd>
              </div>
            ))}
        </dl>
      )}

      <h4 className={styles.label}>소개 실적</h4>
      <dl className={styles.facts}>
        <div>
          <dt>보낸 손님</dt>
          <dd>{referral.sent.belowMinimum ? BELOW_MINIMUM : count(referral.sent.count, '명')}</dd>
        </div>
        <div>
          <dt>받은 손님</dt>
          <dd>{referral.received.belowMinimum ? BELOW_MINIMUM : count(referral.received.count, '명')}</dd>
        </div>
        <div>
          <dt>낸 수수료</dt>
          <dd>{referral.received.belowMinimum ? BELOW_MINIMUM : formatWon(referral.received.feePaid)}</dd>
        </div>
      </dl>

      <h4 className={styles.label}>재방문 · 수락</h4>
      <dl className={styles.facts}>
        <div>
          <dt>재방문율</dt>
          <dd>{describeRevisit(revisit)}</dd>
        </div>
        <div>
          <dt>코스 제안 수락률</dt>
          <dd>
            {acceptance.rate == null
              ? '보여 준 제안 없음'
              : `${formatRate(acceptance.rate)} (${acceptance.acceptedProposals}/${acceptance.shownProposals}건)`}
          </dd>
        </div>
      </dl>
    </article>
  );
}

function describeRevisit(group) {
  if (group.belowMinimum) return BELOW_MINIMUM;
  if (group.rate == null) return '방문한 손님 없음';
  return `${formatRate(group.rate)} (${group.revisitedCustomers}/${group.customers}명)`;
}

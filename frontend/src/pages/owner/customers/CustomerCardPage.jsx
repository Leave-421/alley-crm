import { useEffect, useId, useState } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '@/api/client.js';
import { CUSTOMER_GRADE_LABELS, CUSTOMER_MEMO_MAX, getOwnerCustomer, updateCustomerMemo } from '@/api/customers.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import { formatDayLabel, formatTime, formatWon, toDateKey } from '@/pages/owner/reservations/reservationFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import ArrowLink from '@/components/ArrowLink/ArrowLink.jsx';
import { honorific } from '../honorific.js';
import card from './CustomerCard.module.css';

const GRADE_TONE = { new: 'requested', regular: 'confirmed', loyal: 'visited', at_risk: 'canceled' };

/**
 * O-05 고객 카드(B12). 기준: 07-screens O-05, FR-CUS-03 · 04 · 05 · 07, CONTRACTS_API.md C10.
 * 우리 가게 방문 이력 · 등급 · 추천으로 온 횟수와 우리 가게 메모(가게마다 따로). 다른 가게 방문 · 보낸 가게 이름은 응답에도 없다.
 * 파기된 비회원은 이름 · 전화번호 · 메모 없이 방문 기록과 등급만 보여 주고, 메모를 쓸 수 없다(FR-CUS-07).
 * 진입: O-04 고객 목록 · O-01 예약 카드(사장님 예약 응답 D4의 customerId, #374).
 */
export default function CustomerCardPage() {
  const { customerId } = useParams();
  const [reloadCount, setReloadCount] = useState(0);
  const key = `${customerId}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  const [saved, setSaved] = useState({ key: null, data: null }); // 메모를 저장한 뒤 서버가 돌려준 고객 카드
  const state = result.key === key || (result.status === 'ready' && String(result.key).split('#')[0] === key.split('#')[0]) ? result : { status: 'loading', data: null, error: null };
  const data = saved.key === key ? saved.data : state.data;

  useEffect(() => {
    let active = true;
    getOwnerCustomer(key.split('#')[0])
      .then((card) => {
        if (active) setResult({ key, status: 'ready', data: card, error: null });
      })
      .catch((error) => {
        if (active) setResult({ key, status: 'error', data: null, error });
      });
    return () => {
      active = false;
    };
  }, [key]);

  const notFound = state.status === 'error' && state.error instanceof ApiError && state.error.status === 404;

  return (
    <main className={`${styles.page} ${card.page}`}>
      <header className={styles.intro}>
        <h1 className={styles.title}>고객 카드</h1>
        <p className={styles.lead}>우리 가게에서의 방문 기록과 메모예요. 다른 가게 방문은 보이지 않아요.</p>
      </header>
      <nav aria-label="고객 카드 바로가기">
        <ArrowLink to="/owner/customers">고객 목록</ArrowLink>
      </nav>

      {state.status === 'loading' && !data && <p role="status">고객 카드를 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>{notFound ? '우리 가게 손님이 아니거나 찾을 수 없는 손님이에요.' : `고객 카드를 불러오지 못했어요. ${state.error?.message ?? ''}`}</p>
          {!notFound && (
            <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
              다시 불러오기
            </Button>
          )}
        </section>
      )}
      {data && (
        <>
          <Summary customer={data.customer} />
          {data.customer.purged ? (
            <p className={styles.hint}>보관 기간이 지나 이름 · 연락처 · 메모를 지운 비회원이에요. 방문 기록과 등급은 남아요.</p>
          ) : (
            <MemoEditor key={key} customerId={data.customer.customerId} memo={data.memo} onSaved={(card) => setSaved({ key, data: card })} />
          )}
          <Visits visits={data.visits} />
        </>
      )}
    </main>
  );
}

/** 이름(가린 이름) · 회원 여부 · 등급 · 방문 수 · 마지막 방문 · 추천으로 온 방문 수 */
function Summary({ customer }) {
  return (
    <article className={styles.card}>
      <div className={styles.cardHead}>
        <h2 className={styles.cardTitle}>{customer.purged ? '정보가 파기된 비회원' : honorific(customer.maskedName)}</h2>
        {customer.grade ? <Badge tone={GRADE_TONE[customer.grade]}>{CUSTOMER_GRADE_LABELS[customer.grade] ?? customer.grade}</Badge> : <Badge>방문 전</Badge>}
      </div>
      <dl className={styles.facts}>
        <div>
          <dt>구분</dt>
          <dd>{customer.customerType === 'guest' ? '비회원' : '회원'}</dd>
        </div>
        <div>
          <dt>우리 가게 방문</dt>
          <dd>{customer.visitCount}회</dd>
        </div>
        <div>
          <dt>마지막 방문</dt>
          <dd>{customer.lastVisitedAt ? formatDayLabel(toDateKey(customer.lastVisitedAt)) : '아직 없음'}</dd>
        </div>
        <div>
          <dt>추천으로 온 방문</dt>
          <dd>{customer.recommendedVisitCount > 0 ? `${customer.recommendedVisitCount}회` : '없음'}</dd>
        </div>
      </dl>
    </article>
  );
}

/** 우리 가게 메모(500자, 빈 값으로 저장하면 지움). 메모는 가게마다 따로이고 다른 가게에는 보이지 않는다 */
function MemoEditor({ customerId, memo, onSaved }) {
  const id = useId();
  const [text, setText] = useState(memo ?? '');
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState(null);
  const [error, setError] = useState(null);
  const trimmed = text.trim();
  const tooLong = trimmed.length > CUSTOMER_MEMO_MAX;
  const unchanged = trimmed === (memo ?? '');

  async function save(event) {
    event.preventDefault();
    if (tooLong || unchanged) return;
    setBusy(true);
    setNotice(null);
    setError(null);
    try {
      const card = await updateCustomerMemo(customerId, trimmed);
      onSaved(card);
      setNotice(trimmed ? '메모를 저장했어요.' : '메모를 지웠어요.');
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : '메모를 저장하지 못했어요.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <form className={styles.card} onSubmit={save} noValidate>
      <label htmlFor={`${id}-memo`} className={styles.label}>
        우리 가게 메모
      </label>
      <textarea
        id={`${id}-memo`}
        rows={3}
        value={text}
        placeholder="예: 창가 자리를 좋아하세요"
        aria-invalid={tooLong}
        aria-describedby={`${id}-memo-hint`}
        onChange={(event) => setText(event.target.value)}
      />
      <p id={`${id}-memo-hint`} className={tooLong ? styles.error : styles.hint}>
        {trimmed.length} / {CUSTOMER_MEMO_MAX}자 · 우리 가게에만 보여요. 비우고 저장하면 지워져요.
      </p>
      {notice && (
        <p className={styles.notice} role="status">
          {notice}
        </p>
      )}
      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      <div className={styles.actions}>
        <Button type="submit" disabled={busy || tooLong || unchanged}>
          {busy ? '저장 중' : '메모 저장'}
        </Button>
      </div>
    </form>
  );
}

/** 우리 가게 방문 이력(방문 처리된 예약만, 최근 방문부터) */
function Visits({ visits }) {
  return (
    <section className={styles.section} aria-labelledby="customer-visits">
      <h2 id="customer-visits" className={styles.sectionTitle}>
        우리 가게 방문 이력
      </h2>
      {visits.length === 0 ? (
        <p className={styles.hint}>아직 방문 처리된 예약이 없어요.</p>
      ) : (
        <ul className={styles.cards} aria-label="방문 이력(최근 방문부터)">
          {visits.map((visit) => (
            <li key={visit.reservationId}>
              <article className={styles.card}>
                <div className={styles.cardHead}>
                  <h3 className={styles.cardTitle}>
                    {formatDayLabel(toDateKey(visit.startAt))} {formatTime(visit.startAt)}
                  </h3>
                  {visit.fromRecommendation && <Badge tone="confirmed">추천으로 왔어요</Badge>}
                </div>
                <dl className={styles.facts}>
                  <div>
                    <dt>예약 번호</dt>
                    <dd>{visit.reservationNo}</dd>
                  </div>
                  <div>
                    <dt>인원</dt>
                    <dd>{visit.partySize}명</dd>
                  </div>
                  <div>
                    <dt>방문 금액</dt>
                    <dd>{visit.visitAmount == null ? '—' : `${formatWon(visit.visitAmount)}(쿠폰 할인 전)`}</dd>
                  </div>
                </dl>
                <Link to={`/owner/reservations/${encodeURIComponent(visit.reservationId)}`}>예약 상세 ›</Link>
              </article>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

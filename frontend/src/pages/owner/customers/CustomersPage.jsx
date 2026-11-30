import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { CUSTOMER_GRADE_LABELS, CUSTOMER_GRADES, getOwnerCustomers } from '@/api/customers.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import { formatDayLabel, toDateKey } from '@/pages/owner/reservations/reservationFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import CustomerTabs from './CustomerTabs.jsx';

const PAGE_SIZE = 20;
const FILTERS = [{ value: null, label: '전체' }, ...CUSTOMER_GRADES.map((grade) => ({ value: grade, label: CUSTOMER_GRADE_LABELS[grade] }))];
const GRADE_TONE = { new: 'requested', regular: 'confirmed', loyal: 'visited', at_risk: 'canceled' };

/**
 * O-04 고객 목록(B11). 기준: 07-screens O-04, FR-CUS-04 · 05 · 07, CONTRACTS_API.md C10.
 * 우리 가게 손님만, 등급 4단계(신규 · 일반 · 단골 · 이탈 위험) 필터. 등급은 서버가 우리 가게 방문 처리 횟수로 계산한다.
 * 다른 가게 정보는 '추천으로 왔는지'만 보여 준다(recommendedVisitCount). 이름은 가린 이름, 전화번호 · 다른 가게 방문은 없다.
 * 세그먼트 분석(O-06, B13)은 같은 화면의 탭이다. 고객 카드(O-05, B12)로 가는 길은 그 화면을 만들 때 더한다.
 */
export default function CustomersPage() {
  const [grade, setGrade] = useState(null);
  const [reloadCount, setReloadCount] = useState(0);
  const requestKey = `${grade ?? 'all'}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', items: [], total: 0, error: null });
  const [extra, setExtra] = useState({ key: null, items: [] });
  const [moreError, setMoreError] = useState(null);
  const state = result.key === requestKey ? result : { status: 'loading', items: [], total: 0, error: null };

  useEffect(() => {
    let active = true;
    const selected = requestKey.split('#')[0];
    getOwnerCustomers({ grade: selected === 'all' ? undefined : selected, page: 0, size: PAGE_SIZE })
      .then((page) => {
        if (active) setResult({ key: requestKey, status: 'ready', items: page.items ?? [], total: page.totalElements ?? 0, error: null });
      })
      .catch((error) => {
        if (active) setResult({ key: requestKey, status: 'error', items: [], total: 0, error });
      });
    return () => {
      active = false;
    };
  }, [requestKey]);

  // 필터를 바꾸면 '더 보기'로 붙인 손님은 버린다(그 요청 키의 것만 쓴다)
  const extraItems = extra.key === requestKey ? extra.items : [];
  const customers = [...state.items, ...extraItems];

  async function loadMore() {
    setMoreError(null);
    try {
      const page = await getOwnerCustomers({ grade: grade ?? undefined, page: Math.floor(customers.length / PAGE_SIZE), size: PAGE_SIZE });
      setExtra({ key: requestKey, items: [...extraItems, ...(page.items ?? [])] });
    } catch {
      setMoreError('손님을 더 불러오지 못했어요.');
    }
  }

  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>고객 목록</h1>
        <p className={styles.lead}>우리 가게에 예약한 손님이에요. 등급은 우리 가게 방문 횟수로 정해지고, 다른 가게 방문은 보이지 않아요.</p>
      </header>
      <CustomerTabs />

      <div className={styles.choices} role="group" aria-label="손님 등급">
        {FILTERS.map((item) => (
          <label key={item.label} className={styles.choice}>
            <input type="radio" name="customer-grade" checked={grade === item.value} onChange={() => setGrade(item.value)} />
            {item.label}
          </label>
        ))}
      </div>
      <p className={styles.hint}>신규 1회 · 일반 2회 · 단골 3회 이상 방문 · 이탈 위험은 단골인데 마지막 방문 뒤 60일이 넘은 손님이에요.</p>

      {state.status === 'loading' && <p role="status">손님을 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>손님을 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((count) => count + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}
      {state.status === 'ready' &&
        (customers.length === 0 ? (
          <p className={styles.hint}>{grade ? `${CUSTOMER_GRADE_LABELS[grade]} 손님이 없어요.` : '아직 예약한 손님이 없어요.'}</p>
        ) : (
          <>
            <p className={styles.muted}>{grade ? `${CUSTOMER_GRADE_LABELS[grade]} ` : ''}손님 {state.total}명</p>
            <ul className={styles.cards} aria-label="고객 목록(최근 예약 순)">
              {customers.map((customer) => (
                <li key={customer.customerId}>
                  <CustomerCard customer={customer} />
                </li>
              ))}
            </ul>
          </>
        ))}
      {moreError && (
        <p className={styles.error} role="alert">
          {moreError}
        </p>
      )}
      {state.status === 'ready' && customers.length < state.total && (
        <Button variant="secondary" onClick={loadMore}>
          더 보기
        </Button>
      )}
    </main>
  );
}

/** 손님 한 명: 가린 이름 · 회원 여부 · 등급 · 우리 가게 방문 수 · 마지막 방문 · 추천으로 온 방문 수 */
function CustomerCard({ customer }) {
  const name = customer.purged ? '정보가 파기된 비회원' : `${customer.maskedName ?? '손님'}님`;
  return (
    <article className={styles.card}>
      <div className={styles.cardHead}>
        <h3 className={styles.cardTitle}>{name}</h3>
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
      {customer.purged && <p className={styles.hint}>보관 기간이 지나 이름 · 연락처를 지웠어요. 방문 기록과 등급은 남아요.</p>}
      <Link to={`/owner/customers/${encodeURIComponent(customer.customerId)}`}>방문 이력 · 메모 보기 ›</Link>
    </article>
  );
}

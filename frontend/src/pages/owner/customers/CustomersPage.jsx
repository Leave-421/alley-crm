import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { CUSTOMER_GRADE_LABELS, CUSTOMER_GRADES, getOwnerCustomers } from '@/api/customers.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import StatusMix from '@/components/StatusMix/StatusMix.jsx';
import { formatDayLabel, toDateKey } from '@/pages/owner/reservations/reservationFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import list from './CustomersPage.module.css';
import { honorific } from '../honorific.js';
import CustomerTabs from './CustomerTabs.jsx';

const PAGE_SIZE = 20;
const FILTERS = [{ value: null, label: '전체' }, ...CUSTOMER_GRADES.map((grade) => ({ value: grade, label: CUSTOMER_GRADE_LABELS[grade] }))];
const GRADE_TONE = { new: 'requested', regular: 'confirmed', loyal: 'visited', at_risk: 'canceled' };
// 등급 분포 막대 · 범례 색(신규 → 일반 → 단골은 한 색의 옅음 → 짙음, 이탈 위험은 따로 녹슨 색, 방문 전은 회색)
const GRADE_COLOR = { new: 'var(--color-pink-300)', regular: 'var(--color-berry-500)', loyal: 'var(--color-brand-700)', at_risk: 'var(--color-rust-600)', none: 'var(--color-gray-300)' };

const loadAll = (key) => {
  const grade = key.split('#')[0];
  return getOwnerCustomers({ grade: grade === 'all' ? undefined : grade, page: 0, size: PAGE_SIZE });
};
// 등급별 손님 수: 등급마다 한 건짜리 페이지를 받아 totalElements만 쓴다(목록 API 그대로, C10)
const loadCounts = () =>
  Promise.all([undefined, ...CUSTOMER_GRADES].map((grade) => getOwnerCustomers({ grade, page: 0, size: 1 }).then((page) => [grade ?? 'all', page.totalElements ?? 0]))).then(
    (pairs) => Object.fromEntries(pairs),
  );

/**
 * O-04 고객 목록(B11). 기준: 07-screens O-04, FR-CUS-04 · 05 · 07, CONTRACTS_API.md C10.
 * 우리 가게 손님만, 등급 4단계(신규 · 일반 · 단골 · 이탈 위험) 필터. 등급은 서버가 우리 가게 방문 처리 횟수로 계산한다.
 * 다른 가게 정보는 '추천으로 왔는지'만 보여 준다(recommendedVisitCount). 이름은 가린 이름, 전화번호 · 다른 가게 방문은 없다.
 * 배치(CRM 목록): 맨 위 등급 분포 막대(필터 칸에 등급별 인원), 아래 손님 한 줄씩(이니셜 · 등급 · 방문 수 막대 · 마지막 방문 · 추천 방문).
 * 넓은 화면은 표처럼 칸을 맞추고, 폰은 두 줄로 접는다. 줄을 누르면 고객 카드(O-05).
 */
export default function CustomersPage() {
  const [grade, setGrade] = useState(null);
  const [reloadCount, setReloadCount] = useState(0);
  const requestKey = `${grade ?? 'all'}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', items: [], total: 0, error: null });
  const [extra, setExtra] = useState({ key: null, items: [] });
  const [moreError, setMoreError] = useState(null);
  const [counts, setCounts] = useState(null); // { all, new, regular, loyal, at_risk } | null(못 받음)
  const state = result.key === requestKey || (result.status === 'ready' && String(result.key).split('#')[0] === String(requestKey).split('#')[0]) ? result : { status: 'loading', items: [], total: 0, error: null };

  useEffect(() => {
    let active = true;
    loadAll(requestKey)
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

  useEffect(() => {
    let active = true;
    loadCounts()
      .then((value) => active && setCounts(value))
      .catch(() => active && setCounts(null)); // 분포를 못 받아도 목록은 그대로 쓴다
    return () => {
      active = false;
    };
  }, [reloadCount]);

  // 필터를 바꾸면 '더 보기'로 붙인 손님은 버린다(그 요청 키의 것만 쓴다)
  const extraItems = extra.key === requestKey ? extra.items : [];
  const customers = [...state.items, ...extraItems];
  const maxVisits = Math.max(1, ...customers.map((customer) => customer.visitCount ?? 0));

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

      {counts && <GradeMix counts={counts} />}

      <div className={styles.choices} role="group" aria-label="손님 등급">
        {FILTERS.map((item) => (
          <label key={item.label} className={styles.choice}>
            <input type="radio" name="customer-grade" checked={grade === item.value} onChange={() => setGrade(item.value)} />
            {item.label}
            {counts && <span className={list.chipCount}>{(counts[item.value ?? 'all'] ?? 0).toLocaleString('ko-KR')}</span>}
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
          <section className={list.table} aria-label={`고객 목록(최근 예약 순) ${grade ? `${CUSTOMER_GRADE_LABELS[grade]} ` : ''}손님 ${state.total}명`}>
            <div className={list.head} aria-hidden="true">
              <span>손님</span>
              <span>등급</span>
              <span>우리 가게 방문</span>
              <span>마지막 방문</span>
              <span>추천으로 온 방문</span>
              <span />
            </div>
            <ul className={list.rows}>
              {customers.map((customer) => (
                <li key={customer.customerId}>
                  <CustomerRow customer={customer} maxVisits={maxVisits} />
                </li>
              ))}
            </ul>
            <p className={list.foot}>
              {grade ? `${CUSTOMER_GRADE_LABELS[grade]} ` : ''}손님 {state.total.toLocaleString('ko-KR')}명 중 {customers.length.toLocaleString('ko-KR')}명
            </p>
          </section>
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

/** 등급 분포: 전체 손님을 등급별로 나눈 한 줄 막대 + 범례(인원 · 비율). 방문 전(등급 없음) = 전체 - 네 등급 합 */
function GradeMix({ counts }) {
  const total = counts.all ?? 0;
  const graded = CUSTOMER_GRADES.reduce((sum, grade) => sum + (counts[grade] ?? 0), 0);
  const parts = [
    ...CUSTOMER_GRADES.map((grade) => ({ key: grade, label: CUSTOMER_GRADE_LABELS[grade], value: counts[grade] ?? 0, color: GRADE_COLOR[grade] })),
    { key: 'none', label: '방문 전', value: Math.max(0, total - graded), color: GRADE_COLOR.none },
  ];
  return <StatusMix id="grade-mix" title="등급 분포" totalLabel="손님" total={total} parts={parts} />;
}
/** 손님 한 줄: 이니셜 · 가린 이름 · 회원 여부 · 등급 · 우리 가게 방문 수(막대) · 마지막 방문 · 추천으로 온 방문 수. 줄 전체가 고객 카드 링크 */
function CustomerRow({ customer, maxVisits }) {
  const name = customer.purged ? '정보가 파기된 비회원' : honorific(customer.maskedName);
  const initial = customer.purged ? '–' : (customer.maskedName ?? '손').slice(0, 1);
  const visits = customer.visitCount ?? 0;
  return (
    <Link to={`/owner/customers/${encodeURIComponent(customer.customerId)}`} className={list.row} aria-label={`${name} 방문 이력 · 메모 보기`}>
      <span className={list.who}>
        <span className={customer.grade ? `${list.avatar} ${list[`avatar_${customer.grade}`]}` : list.avatar} aria-hidden="true">
          {initial}
        </span>
        <span className={list.name}>
          <strong>{name}</strong>
          <small>{customer.customerType === 'guest' ? '비회원' : '회원'}{customer.purged ? ' · 이름 · 연락처 파기됨' : ''}</small>
        </span>
      </span>
      <span className={list.grade}>{customer.grade ? <Badge tone={GRADE_TONE[customer.grade]}>{CUSTOMER_GRADE_LABELS[customer.grade] ?? customer.grade}</Badge> : <Badge>방문 전</Badge>}</span>
      <span className={list.stats}>
      <span className={list.visits}>
        <span className={list.cellLabel}>방문</span>
        <span className={list.bar} aria-hidden="true">
          <span style={{ width: `${(visits / maxVisits) * 100}%` }} />
        </span>
        <span className={list.num}>{visits}회</span>
      </span>
      <span className={list.last}>
        <span className={list.cellLabel}>마지막</span>
        {customer.lastVisitedAt ? formatDayLabel(toDateKey(customer.lastVisitedAt)) : '아직 없음'}
      </span>
      <span className={list.reco}>
        <span className={list.cellLabel}>추천</span>
        {customer.recommendedVisitCount > 0 ? <span className={list.recoYes}>{customer.recommendedVisitCount}회</span> : <span className={list.muted}>없음</span>}
      </span>
      </span>
      <span className={list.chevron} aria-hidden="true">
        ›
      </span>
    </Link>
  );
}

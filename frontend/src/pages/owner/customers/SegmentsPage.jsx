import { useEffect, useState } from 'react';
import { getSegments, SEGMENTS } from '@/api/segments.js';
import Button from '@/components/Button/Button.jsx';
import ExtraMetricsPanel from '@/pages/analytics/ExtraMetricsPanel.jsx';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import CustomerTabs from './CustomerTabs.jsx';

/**
 * O-06 세그먼트 분석(B13). 기준: 07-screens O-06, FR-ANL-01, 결정 11-23 (2), CONTRACTS_API.md C16.
 * 우리 가게를 방문한 손님을 '이용한 전체 가게 중 우리 가게를 이용한 비율'로 네 익명 집단에 나눈 묶음 숫자만 보여 준다.
 * 5명 미만 숨김을 적용하지 않는다(11-23 (2)) — 3명 · 0명 묶음도 그대로 보인다. 다른 가게 이름 · 손님 단위 값은 없다.
 * O-04 고객 목록과 같은 화면의 탭이다(하단 탭 '고객').
 */
export default function SegmentsPage() {
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', data: null, error: null });
  const state = result.key === reloadCount ? result : { status: 'loading', data: null, error: null };

  useEffect(() => {
    let active = true;
    getSegments()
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

  const byValue = new Map((state.data?.segments ?? []).map((item) => [item.segment, item]));
  const total = state.data?.totalCustomers ?? 0;

  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>세그먼트 분석</h1>
        <p className={styles.lead}>우리 가게를 방문한 손님이 골목에서 이용한 가게 중 우리 가게 비율로 나눈 익명 묶음이에요(전체 기간).</p>
      </header>
      <CustomerTabs />

      {state.status === 'loading' && <p role="status">세그먼트를 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>세그먼트를 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}
      {state.status === 'ready' &&
        (total === 0 ? (
          <p className={styles.hint}>아직 방문 처리된 손님이 없어요.</p>
        ) : (
          <>
            <p className={styles.muted}>방문한 손님 {total.toLocaleString('ko-KR')}명</p>
            <ul className={styles.cards} aria-label="세그먼트(우리 가게 비율 높은 순)">
              {SEGMENTS.map((segment) => {
                const item = byValue.get(segment.value) ?? { customerCount: 0, visitCount: 0 };
                const share = total > 0 ? Math.round((item.customerCount / total) * 1000) / 10 : 0;
                return (
                  <li key={segment.value}>
                    <article className={styles.card}>
                      <div className={styles.cardHead}>
                        <h3 className={styles.cardTitle}>{segment.label}</h3>
                        <span className={styles.muted}>우리 가게 비율 {segment.range}</span>
                      </div>
                      <dl className={styles.facts}>
                        <div>
                          <dt>손님</dt>
                          <dd>
                            {item.customerCount.toLocaleString('ko-KR')}명 ({share}%)
                          </dd>
                        </div>
                        <div>
                          <dt>우리 가게 방문</dt>
                          <dd>{item.visitCount.toLocaleString('ko-KR')}회</dd>
                        </div>
                      </dl>
                    </article>
                  </li>
                );
              })}
            </ul>
          </>
        ))}
      <p className={styles.hint}>비율 = 손님의 우리 가게 방문 ÷ 골목 전체 방문이에요. 묶음 숫자만 보여 주고, 손님이 다른 어느 가게에 갔는지는 보이지 않아요.</p>
      {/* O-06 여유: 추가 지표(FR-ANL-08) — 가게 클릭 · 추천 노출 · 추천 후 예약 전환율 · 시간대별 예약(B22) */}
      <ExtraMetricsPanel scope="owner" parts={['activity', 'hourly']} />
    </main>
  );
}

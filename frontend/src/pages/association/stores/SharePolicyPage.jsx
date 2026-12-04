import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import { getSharePolicy, SHARE_ITEMS, updateSharePolicyItem } from '@/api/sharePolicy.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import ArrowLink from '@/components/ArrowLink/ArrowLink.jsx';

/**
 * A-08 정보 공유 설정(B21). 기준: 07-screens A-08, FR-CUS-01 · 05 · 06, 결정 11-24 (5), CONTRACTS_API.md C11.
 * 인원 · 방문 일시 · 성별·연령대는 켜고 끌 수 있고, 이름 · 연락처 · 방문한 가게 목록은 필수라 끌 수 없다.
 * 바꾼 값은 그 뒤 예약의 공유 동의에 쓰이고, 이미 남은 동의 기록은 바뀌지 않는다. 가게(사장님)는 이 설정을 바꿀 수 없다.
 */
export default function SharePolicyPage() {
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', items: [], error: null });
  const [saved, setSaved] = useState(null); // 바꾼 뒤 서버가 돌려준 전체 목록
  const [busyItem, setBusyItem] = useState(null);
  const [notice, setNotice] = useState(null);
  const [error, setError] = useState(null);
  const state = result.key === reloadCount || (result.key != null && result.status === 'ready') ? result : { status: 'loading', items: [], error: null };
  const items = saved ?? state.items;

  useEffect(() => {
    let active = true;
    getSharePolicy()
      .then((data) => {
        if (active) setResult({ key: reloadCount, status: 'ready', items: data.items ?? [], error: null });
      })
      .catch((caught) => {
        if (active) setResult({ key: reloadCount, status: 'error', items: [], error: caught });
      });
    return () => {
      active = false;
    };
  }, [reloadCount]);

  async function toggle(item, enabled) {
    setBusyItem(item);
    setNotice(null);
    setError(null);
    try {
      const data = await updateSharePolicyItem(item, enabled);
      setSaved(data.items ?? []);
      setNotice(`‘${SHARE_ITEMS[item]?.label ?? item}’ 공유를 ${enabled ? '켰어요' : '껐어요'}. 이제부터 들어오는 예약에 적용돼요.`);
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : '공유 설정을 바꾸지 못했어요.');
    } finally {
      setBusyItem(null);
    }
  }

  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>정보 공유 설정</h1>
        <p className={styles.lead}>우리 골목 가게끼리 나누는 손님 정보 항목을 정해요. 공유 정보는 다음 방문 추천과 집계 계산에만 써요.</p>
      </header>
      <nav aria-label="정보 공유 설정 바로가기">
        <ArrowLink to="/association/stores/manage">가게 관리</ArrowLink>
      </nav>

      <p className={styles.warning}>
        손님은 공유에 동의하지 않으면 예약할 수 없어요. 가게(사장님)는 이 설정을 바꿀 수 없고, 바꾼 값은 그 뒤 예약부터 적용돼요(이미 받은 동의 기록은 그대로).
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

      {state.status === 'loading' && !saved && <p role="status">공유 설정을 불러오고 있어요.</p>}
      {state.status === 'error' && !saved && (
        <section className={styles.card} role="alert">
          <p>공유 설정을 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((value) => value + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}
      {items.length > 0 && (
        <ul className={styles.cards} aria-label="공유 항목">
          {items.map(({ item, enabled, required }) => (
            <li key={item}>
              <article className={styles.card}>
                <div className={styles.cardHead}>
                  <h3 className={styles.cardTitle}>{SHARE_ITEMS[item]?.label ?? item}</h3>
                  {required ? <Badge tone="confirmed">필수 · 늘 공유</Badge> : <Badge tone={enabled ? 'visited' : 'canceled'}>{enabled ? '공유 중' : '공유 안 함'}</Badge>}
                </div>
                <p className={styles.hint}>쓰는 곳: {SHARE_ITEMS[item]?.use ?? '추천 · 집계 계산'}</p>
                {required ? (
                  <p className={styles.muted}>손님 식별과 추천 · 소개 판정에 꼭 필요해서 끌 수 없어요.</p>
                ) : (
                  <Button variant="secondary" onClick={() => toggle(item, !enabled)} disabled={busyItem !== null}>
                    {busyItem === item ? '바꾸는 중' : enabled ? '공유 끄기' : '공유 켜기'}
                  </Button>
                )}
              </article>
            </li>
          ))}
        </ul>
      )}
    </main>
  );
}

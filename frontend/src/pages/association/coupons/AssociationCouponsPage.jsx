import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import { getAssociationCouponEvents, stopAssociationCouponEvent } from '@/api/couponEvents.js';
import { getMyWallet } from '@/api/settlement.js';
import { getStorePerformance } from '@/api/storePerformance.js';
import { getStores } from '@/api/stores.js';
import { useSession } from '@/auth/session.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import { formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import AssociationCouponForm from './AssociationCouponForm.jsx';
import { formatPeriod } from './couponPeriod.js';
import styles from './AssociationCoupons.module.css';

/**
 * A-10 상인회 쿠폰 관리(B27, 번호 임시). 기준: 07-screens A-10, FR-CPN-12 · 13, 결정 11-25 (5), CONTRACTS_API.md 3.8 · D9.
 * 화면 배치는 B가 정한다(11-25 (5)): 할인을 공동 기금이 부담하므로 '정산' 탭 안, A-04에서 진입.
 */
export default function AssociationCouponsPage() {
  const { account } = useSession();
  const regionId = account?.regionId ?? null;
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', events: [], stores: [], fundBalance: 0, error: null });
  const [creating, setCreating] = useState(false);
  const [notice, setNotice] = useState(null);
  const requestKey = regionId ? `${regionId}#${reloadCount}` : null;
  const state = result.key === requestKey || (result.status === 'ready' && String(result.key).split('#')[0] === String(requestKey).split('#')[0]) ? result : { status: 'loading', events: [], stores: [], fundBalance: 0, error: null };

  useEffect(() => {
    if (!requestKey) return undefined;
    let active = true;
    // 가게별 통계(C19)는 가게를 고를 때 참고용이라, 못 불러와도 행사 관리는 그대로 쓴다(performance null)
    Promise.all([getAssociationCouponEvents(), getStores(requestKey.split('#')[0]), getMyWallet(), getStorePerformance().catch(() => null)])
      .then(([events, stores, wallet, performance]) => {
        if (active) {
          setResult({
            key: requestKey,
            status: 'ready',
            events: events.items,
            stores: stores.items.filter((store) => store.joinStatus === 'approved'), // 고를 수 있는 가게는 승인된 가게(3.8)
            fundBalance: wallet.balance,
            performance: performance ? Object.fromEntries(performance.stores.map((item) => [String(item.storeId), item])) : null,
            error: null,
          });
        }
      })
      .catch((error) => {
        if (active) setResult({ key: requestKey, status: 'error', events: [], stores: [], fundBalance: 0, error });
      });
    return () => {
      active = false;
    };
  }, [requestKey]);

  const reload = () => setReloadCount((count) => count + 1);

  return (
    <main className={`${styles.page} ${styles.centered}`}>
      <header className={styles.intro}>
        <h1 className={styles.title}>상인회 쿠폰</h1>
        <p className={styles.lead}>골목 전체를 위한 쿠폰 행사를 만들어요. 할인은 공동 기금이 부담하고, 회원이 선착순으로 받아요.</p>
      </header>

      {notice && (
        <p className={styles.notice} role="status">
          {notice}
        </p>
      )}

      {!regionId && <p role="alert">상인회 계정의 권역을 찾지 못했어요.</p>}
      {regionId && state.status === 'loading' && <p role="status">상인회 쿠폰을 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>상인회 쿠폰을 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={reload}>
            다시 불러오기
          </Button>
        </section>
      )}

      {state.status === 'ready' && (
        <>
          {creating ? (
            <AssociationCouponForm
              stores={state.stores}
              performance={state.performance ?? null}
              fundBalance={state.fundBalance}
              onCancel={() => setCreating(false)}
              onCreated={(event) => {
                setCreating(false);
                setNotice(`'${event.title}' 행사를 확정했어요. 공동 기금에서 ${formatWon(event.reservedBudget)}을 예산으로 잡았어요.`);
                reload();
              }}
            />
          ) : (
            <div className={styles.toolbar}>
              <Button onClick={() => setCreating(true)}>새 행사 만들기</Button>
              <span className={styles.muted}>
                공동 기금 잔액 {formatWon(state.fundBalance)} · <Link to="/association/settlement">공동 기금 · 정산 ›</Link>
              </span>
            </div>
          )}

          <section className={styles.section} aria-label="상인회 쿠폰 행사">
            <h2 className={styles.sectionTitle}>행사 {state.events.length}개</h2>
            {state.events.length === 0 ? (
              <p className={styles.hint}>아직 만든 행사가 없어요.</p>
            ) : (
              <ul className={styles.cards}>
                {state.events.map((event) => (
                  <li key={event.id}>
                    <EventCard
                      event={event}
                      stores={state.stores}
                      onStopped={(stopped) => {
                        setNotice(`'${stopped.title}' 행사를 중단했어요. 새로 받기만 멈추고, 받은 쿠폰은 유효기간까지 쓸 수 있어요.`);
                        reload();
                      }}
                      onOutdated={(message) => {
                        setNotice(message);
                        reload();
                      }}
                    />
                  </li>
                ))}
              </ul>
            )}
          </section>
        </>
      )}
    </main>
  );
}

const SHORT_DATE = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric' });

/**
 * 행사 상태 배지(B33 #495, 3.8 E29). 반환 완료(budgetReleasedAt)가 가장 앞이고, 그다음 수동 중단 · 받는 중 · 받기 전 · 받기 마감(수량 소진) ·
 * 쓰는 기간 끝(반환 대기) · 받는 기간 끝. 중단 가능 여부는 이 배지가 아니라 서버의 stoppable로만 정한다.
 */
function statusOf(event) {
  const now = Date.now();
  if (event.budgetReleasedAt) return { tone: 'visited', label: '반환 완료' };
  if (event.stoppedAt) return { tone: 'canceled', label: '중단' };
  if (event.issuable) return { tone: 'confirmed', label: '받는 중' };
  if (Date.parse(event.issueStartAt) > now) return { tone: 'requested', label: '받기 전' };
  if (event.remainingQuantity <= 0 && now < Date.parse(event.issueEndAt)) return { tone: 'neutral', label: '받기 마감(수량 소진)' };
  if (now >= Date.parse(event.validEndAt)) return { tone: 'neutral', label: '쓰는 기간 끝 · 반환 대기' };
  return { tone: 'neutral', label: '받는 기간 끝' };
}

/** 예산 안내 한 줄. 반환 완료 뒤에는 remainingBudget을 현재 잔액 · 반환액처럼 보이지 않는다(3.8, 최초 반환액 필드는 없음) */
function budgetHint(event) {
  if (event.budgetReleasedAt) {
    return `쓰는 기간이 끝나 쓰지 않은 예산을 공동 기금으로 돌려줬어요(${SHORT_DATE.format(new Date(event.budgetReleasedAt))}). 잡은 예산과 쓴 예산은 기록으로 남아요.`;
  }
  if (event.stoppedAt) return '중단해서 새로 받기만 멈췄어요. 받은 쿠폰은 쓰는 기간까지 쓸 수 있고, 쓰지 않은 예산은 쓰는 기간이 끝나면 공동 기금으로 돌아가요.';
  return '쓰지 않은 예산은 쓰는 기간이 끝나면 공동 기금으로 돌아가요.';
}

function describeBenefit(event) {
  return event.benefitType === 'fixed_discount'
    ? `${formatWon(event.discountAmount)} 할인`
    : `${event.discountPercent}% 할인(한 장 최대 ${formatWon(event.maxDiscountAmount)})`;
}

/**
 * 행사 한 개: 혜택 · 가게 · 기간, 발급 수 / 수량, 잡은 · 쓴 · 남은 예산, 중단(FR-CPN-12 · 13).
 * 중단 버튼은 stoppable: true일 때만(B33). 중단이 409(받는 기간 끝 · 쓰는 기간 끝 · 이미 중단 · 반환 완료)면 최신 목록을 다시 읽는다.
 */
function EventCard({ event, stores, onStopped, onOutdated }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const status = statusOf(event);
  const storeNames =
    event.eligibleStoreScope === 'all'
      ? '모든 참여 가게'
      : event.storeIds.map((storeId) => stores.find((store) => store.id === storeId)?.name ?? `가게 ${storeId}`).join(' · ');

  async function stop() {
    if (busy) return; // 연타 중복 요청 방지
    setBusy(true);
    setError(null);
    try {
      onStopped(await stopAssociationCouponEvent(event.id));
    } catch (caught) {
      if (caught instanceof ApiError && (caught.code === 'conflict' || caught.code === 'not_found')) {
        onOutdated(`'${event.title}' 행사는 받는 기간이 끝났거나 이미 중단 · 예산 반환돼 중단할 수 없어요. 최신 상태로 다시 불러왔어요.`);
        return;
      }
      setError(caught instanceof ApiError ? caught.message : '중단하지 못했어요.');
      setBusy(false);
    }
  }

  return (
    <article className={styles.card}>
      <div className={styles.cardHead}>
        <h3 className={styles.cardTitle}>{event.title}</h3>
        <Badge tone={status.tone}>{status.label}</Badge>
      </div>
      <dl className={styles.facts}>
        <div>
          <dt>혜택</dt>
          <dd>{describeBenefit(event)}</dd>
        </div>
        <div>
          <dt>쓸 수 있는 가게</dt>
          <dd>{storeNames}</dd>
        </div>
        <div>
          <dt>받는 기간</dt>
          <dd>{formatPeriod(event.issueStartAt, event.issueEndAt)}</dd>
        </div>
        <div>
          <dt>쓰는 기간</dt>
          <dd>{formatPeriod(event.validStartAt, event.validEndAt)}</dd>
        </div>
        <div>
          <dt>발급</dt>
          <dd>
            {event.issuedCount} / {event.totalQuantity}장
          </dd>
        </div>
        <div>
          <dt>예산</dt>
          <dd>
            {event.budgetReleasedAt
              ? `잡은 ${formatWon(event.reservedBudget)} · 쓴 ${formatWon(event.usedBudget)} · 반환 완료`
              : `남은 ${formatWon(event.remainingBudget)} · 쓴 ${formatWon(event.usedBudget)} · 잡은 ${formatWon(event.reservedBudget)}`}
          </dd>
        </div>
      </dl>
      <p className={styles.hint}>{budgetHint(event)}</p>

      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      {event.stoppable === true &&
        (confirming ? (
          <div className={styles.confirmBox}>
            <p className={styles.warning}>중단하면 다시 켤 수 없어요. 새로 받기만 멈추고, 이미 받은 쿠폰은 유효기간까지 쓸 수 있어요. 예산은 쓰는 기간이 끝날 때 돌아가요.</p>
            <div className={styles.actions}>
              <Button variant="secondary" onClick={() => setConfirming(false)} disabled={busy}>
                돌아가기
              </Button>
              <Button variant="danger" onClick={stop} disabled={busy}>
                중단하기
              </Button>
            </div>
          </div>
        ) : (
          <Button variant="secondary" onClick={() => setConfirming(true)}>
            행사 중단
          </Button>
        ))}
    </article>
  );
}

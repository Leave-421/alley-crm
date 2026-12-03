import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { couponBenefitText, getMyCoupons } from '@/api/coupons.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { useStores } from '@/map/useStores.js';
import styles from './MyCouponsPage.module.css';

const DAY_MS = 86_400_000;
const DATE_TIME = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const DATE = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric' });
const won = (amount) => `${amount.toLocaleString('ko-KR')}원`;

/** 목업 탭: 사용 가능 · 예약 적용 · 사용 완료 · 만료·취소 */
const TABS = Object.freeze([
  { key: 'usable', label: '사용 가능', statuses: ['downloaded'], empty: '사용 가능한 쿠폰이 없어요' },
  { key: 'applied', label: '예약 적용', statuses: ['applied'], empty: '예약에 적용된 쿠폰이 없어요' },
  { key: 'used', label: '사용 완료', statuses: ['used'], empty: '사용한 쿠폰이 없어요' },
  { key: 'ended', label: '만료·취소', statuses: ['expired', 'apply_canceled'], empty: '만료되거나 적용이 취소된 쿠폰이 없어요' },
]);

const STATUS_LINES = Object.freeze({
  applied: '예약에 적용됨',
  used: '사용 완료',
  expired: '기간 만료',
  apply_canceled: '적용 취소',
});

/** 그 가게 쿠폰을 다시 받을 수 있는 때(stores[], 3.4와 같은 계산). 상인회 쿠폰은 행사당 1장이라 없음 */
function redownloadText(coupon, storesById) {
  const limit = coupon.storeId ? storesById.get(coupon.storeId) : null;
  if (!limit) return '';
  if (limit.downloadStatus === 'waiting' && limit.nextDownloadableAt) return ` · ${DATE_TIME.format(Date.parse(limit.nextDownloadableAt))}부터 다시 받을 수 있어요`;
  if (limit.downloadStatus === 'available') return ' · 지금 다시 받을 수 있어요';
  return '';
}

/**
 * 쿠폰함(G-10 내 쿠폰, A17 · FR-CPN-09 · 04). 확정 목업 GuestCoupons: 상태 탭 4개, 쿠폰 카드(가게 · 혜택 · 상태 · 기한 · 다시 받기), 가게 보러 가기 · 적용된 예약 보기.
 * 기간 · 남은 기간은 서버 시각(serverTime) 기준. 데이터는 회원 쿠폰 목록(E24 #403 GET /coupons/mine).
 */
export default function MyCouponsPage() {
  const { status, role } = useSession();
  const isMember = status === SESSION_STATUS.AUTHENTICATED && role === 'customer';
  const { stores } = useStores();
  const [tab, setTab] = useState(TABS[0].key);
  const [loaded, setLoaded] = useState(null); // { data } | { error }

  useEffect(() => {
    if (!isMember) return undefined;
    let active = true;
    getMyCoupons()
      .then((data) => active && setLoaded({ data }))
      .catch((error) => active && setLoaded({ error }));
    return () => {
      active = false;
    };
  }, [isMember]);

  if (status === SESSION_STATUS.LOADING) return <main className={styles.page} />;
  if (!isMember) {
    return (
      <main className={styles.page}>
        <section className={styles.emptyCard}>
          <div className={styles.emptyTitle}>로그인하면 받은 쿠폰을 모아 볼 수 있어요</div>
          <Link to="/login" className={`${buttonStyles.button} ${buttonStyles.secondary} ${styles.action}`}>
            로그인
          </Link>
        </section>
      </main>
    );
  }

  const items = loaded?.data?.items ?? [];
  const storesById = new Map((loaded?.data?.stores ?? []).map((limit) => [limit.storeId, limit]));
  const nowMs = loaded?.data ? Date.parse(loaded.data.serverTime) : 0;
  const current = TABS.find((item) => item.key === tab);
  const shown = items.filter((coupon) => current.statuses.includes(coupon.status));
  const storeOf = (storeId) => stores.find((store) => store.id === storeId);

  return (
    <main className={styles.page}>
      <div className={styles.tabs} role="tablist" aria-label="쿠폰 상태">
        {TABS.map((item) => (
          <button
            key={item.key}
            type="button"
            role="tab"
            aria-selected={tab === item.key}
            className={tab === item.key ? `${styles.tab} ${styles.tabOn}` : styles.tab}
            onClick={() => setTab(item.key)}
          >
            {item.label}
          </button>
        ))}
      </div>

      {!loaded && <p className={styles.cap}>쿠폰을 불러오는 중이에요…</p>}
      {loaded?.error && <p className={styles.cap}>쿠폰을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.</p>}
      {loaded?.data && shown.length === 0 && (
        <section className={styles.emptyCard}>
          <div className={styles.emptyTitle}>{current.empty}</div>
          {tab === 'usable' && <div className={styles.cap}>골목에서 새 예약 혜택을 찾아보세요.</div>}
          <Link to="/alleys" className={`${buttonStyles.button} ${buttonStyles.secondary} ${styles.action}`}>
            골목 고르기
          </Link>
        </section>
      )}

      {shown.map((coupon) => {
        const isAssociation = coupon.issuerKind === 'association';
        const storeName = coupon.store?.name ?? '';
        const reservationStore = coupon.reservation ? storeOf(coupon.reservation.storeId) : null;
        const mapStore = coupon.storeId ? storeOf(coupon.storeId) : null;
        const daysLeft = Math.max(0, Math.ceil((Date.parse(coupon.expiresAt) - nowMs) / DAY_MS));
        const active = coupon.status === 'downloaded' || coupon.status === 'applied';

        let statusLine = STATUS_LINES[coupon.status] ?? coupon.status;
        if (coupon.status === 'downloaded') statusLine = `예약 시 사용 가능 · D-${daysLeft}`;

        let detail = '';
        if (coupon.status === 'downloaded') {
          detail = `${DATE_TIME.format(Date.parse(coupon.expiresAt))}까지 · ${isAssociation ? '상인회 쿠폰은 행사마다 1장' : '같은 가게 쿠폰은 30일에 1번'}`;
        } else if (coupon.status === 'applied') {
          detail = coupon.reservation
            ? `${DATE_TIME.format(Date.parse(coupon.reservation.startAt))} ${reservationStore?.name ?? ''} 예약에 적용됐어요`
            : '예약에 적용됐어요';
        } else if (coupon.status === 'used') {
          detail = `${DATE.format(Date.parse(coupon.usedAt ?? coupon.expiresAt))} 사용${coupon.discountApplied ? ` · ${won(coupon.discountApplied)} 할인` : ''}`;
        } else if (coupon.status === 'expired') {
          detail = `${DATE_TIME.format(Date.parse(coupon.expiresAt))}에 만료${redownloadText(coupon, storesById)}`;
        } else if (coupon.status === 'apply_canceled') {
          detail = `예약이 취소돼 적용이 풀렸어요${redownloadText(coupon, storesById)}`;
        }

        return (
          // 겉 칸은 그림자만(티켓은 홈을 파내서 자기 그림자가 잘린다 — 겉에서 홈 모양을 따라 그린다)
          <div key={coupon.couponId} className={styles.couponWrap}>
          <article className={active ? `${styles.coupon} ${styles.couponActive}` : styles.coupon}>
            {/* 티켓 모양: 왼쪽 혜택(떼는 부분), 점선, 오른쪽 가게 · 상태 · 기한 */}
            <div className={styles.stub}>
              <span className={styles.stubLabel}>쿠폰</span>
              <div className={styles.benefit}>{couponBenefitText(coupon)}</div>
            </div>
            <div className={styles.body}>
              <div className={styles.from}>{isAssociation ? `상인회 쿠폰 · ${coupon.associationEvent?.title ?? ''}` : `${storeName} · 예약 혜택`}</div>
              <div className={coupon.status === 'apply_canceled' ? `${styles.status} ${styles.statusWarn}` : styles.status}>{statusLine}</div>
              <div className={styles.cap}>{detail}</div>
              {coupon.status === 'applied' && coupon.reservation && (
                <Link to={`/reservations?focus=${encodeURIComponent(coupon.reservation.id)}`} className={`${buttonStyles.button} ${buttonStyles.primary} ${styles.action}`}>
                  적용된 예약 보기
                </Link>
              )}
              {coupon.status === 'downloaded' && !isAssociation && mapStore && coupon.store?.joinStatus !== 'withdrawn' && (
                <Link to={`/alleys/${mapStore.alley}?focus=${encodeURIComponent(mapStore.id)}`} className={`${buttonStyles.button} ${buttonStyles.primary} ${styles.action}`}>
                  {storeName} 보러 가기
                </Link>
              )}
              {coupon.status === 'downloaded' && isAssociation && (
                <Link to="/alleys" className={`${buttonStyles.button} ${buttonStyles.primary} ${styles.action}`}>
                  골목 고르기
                </Link>
              )}
            </div>
          </article>
          </div>
        );
      })}
    </main>
  );
}

import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import { claimAssociationCoupon, couponBenefitText, getAssociationCouponOffer } from '@/api/coupons.js';
import styles from './NotificationsPage.module.css';

const DAY = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric' });
// 끝 시각은 그 순간 전까지라(예: 12. 8. 00:00) 1ms 앞 날짜로 보인다 → '12월 7일까지'
const lastDay = (iso) => DAY.format(new Date(Date.parse(iso) - 1));
const period = (start, end) => `${DAY.format(new Date(start))} ~ ${lastDay(end)}`;

/**
 * 알림함(G-11)의 상인회 쿠폰 행사 카드(FR-CPN-13, 3.9). 혜택 · 쓸 수 있는 가게 · 받을 수 있는 기간 · 유효기간과 선착순 '받기'.
 * 다 나가면 카드는 남기고 '마감', 받았으면 받은 상태. 발급 수 · 남은 수는 보이지 않는다. 받으면 알림도 읽음으로(onClaimed).
 */
export default function AssociationCouponOffer({ eventId, onClaimed }) {
  const [loaded, setLoaded] = useState(null); // { offer } | { error }
  const [claiming, setClaiming] = useState(false);
  const [message, setMessage] = useState(null);

  useEffect(() => {
    let active = true;
    getAssociationCouponOffer(eventId)
      .then((offer) => active && setLoaded({ offer }))
      .catch((error) => active && setLoaded({ error }));
    return () => {
      active = false;
    };
  }, [eventId]);

  async function claim() {
    if (claiming) return;
    setClaiming(true);
    setMessage(null);
    try {
      const coupon = await claimAssociationCoupon(eventId);
      setLoaded((prev) => ({ offer: { ...prev.offer, status: 'received', myCouponId: coupon.couponId } }));
      onClaimed();
    } catch (error) {
      if (error instanceof ApiError && error.code === 'conflict') {
        // 이유는 응답에 없다 — 카드를 다시 불러 마감 · 받음 상태로 보인다
        const offer = await getAssociationCouponOffer(eventId).catch(() => null);
        if (offer) setLoaded({ offer });
        setMessage('지금은 받을 수 없어요.');
      } else {
        setMessage('쿠폰을 받지 못했어요. 잠시 뒤 다시 시도해 주세요.');
      }
    } finally {
      setClaiming(false);
    }
  }

  if (!loaded) return <p className={styles.cap}>쿠폰 행사를 불러오는 중이에요…</p>;
  if (loaded.error) return <p className={styles.cap}>쿠폰 행사를 불러오지 못했어요.</p>;
  const { offer } = loaded;
  const stores = offer.eligibleStoreScope === 'all' || offer.stores.length === 0 ? '모든 참여 가게' : offer.stores.map((store) => store.name).join(' · ');

  return (
    <div className={styles.offer}>
      <div className={styles.offerTitle}>{offer.title}</div>
      <div className={styles.offerBenefit}>{couponBenefitText(offer)}</div>
      <dl className={styles.offerRows}>
        <div>
          <dt>쓸 수 있는 가게</dt>
          <dd>{stores}</dd>
        </div>
        <div>
          <dt>받는 기간</dt>
          <dd>{period(offer.issueStartAt, offer.issueEndAt)}</dd>
        </div>
        <div>
          <dt>사용 기간</dt>
          <dd>{period(offer.validStartAt, offer.validEndAt)}</dd>
        </div>
      </dl>
      {offer.status === 'available' && (
        <button type="button" className={styles.offerButton} disabled={claiming} onClick={claim}>
          {claiming ? '받는 중…' : '선착순 받기'}
        </button>
      )}
      {offer.status === 'received' && (
        <p className={styles.offerState}>
          받았어요 · 쓸 수 있는 가게 예약에서 고를 수 있어요. <Link to="/alleys">골목 고르기</Link>
        </p>
      )}
      {offer.status === 'closed' && <p className={`${styles.offerState} ${styles.offerClosed}`}>마감 · 이 행사는 더 받을 수 없어요</p>}
      {offer.status === 'upcoming' && <p className={styles.offerState}>{DAY.format(new Date(offer.issueStartAt))}부터 받을 수 있어요</p>}
      {message && (
        <p className={styles.cap} role="alert">
          {message}
        </p>
      )}
    </div>
  );
}

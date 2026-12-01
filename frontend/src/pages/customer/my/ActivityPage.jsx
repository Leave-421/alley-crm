import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { getMyCoupons } from '@/api/coupons.js';
import { getMyReservations } from '@/api/reservations.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { useStores } from '@/map/useStores.js';
import styles from './ActivityPage.module.css';

const DAY_KEY = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' });
const HHMM = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const DATE = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric' });

const FILTERS = Object.freeze([
  { key: 'all', label: '전체' },
  { key: 'reservation', label: '예약' },
  { key: 'coupon', label: '쿠폰' },
]);
const KIND_LABELS = Object.freeze({ reservation: '예약', coupon: '쿠폰' });

/** 목업처럼 오늘이면 '오늘 16:10', 아니면 '11월 20일' */
function whenText(iso, nowMs) {
  const ms = Date.parse(iso);
  return DAY_KEY.format(ms) === DAY_KEY.format(nowMs) ? `오늘 ${HHMM.format(ms)}` : DATE.format(ms);
}

/**
 * 예약 · 쿠폰 활동(시각 있는 것만). 예약: 신청(requestedAt) · 방문 완료(visitedAt).
 * 쿠폰(E24 #403): 받음(downloadedAt) · 처음 적용(reservation.requestedAt) · 사용(usedAt) · 만료(expiresAt, status가 expired일 때만).
 * 적용 취소 · 늦은 방문 복원은 시각이 저장되지 않아 넣지 않는다.
 */
function buildActivities(reservations, coupons, storeName) {
  const list = [];
  for (const r of reservations) {
    const name = r.storeName || storeName(r.storeId);
    list.push({ id: `r-req-${r.id}`, kind: 'reservation', at: r.requestedAt, text: `${name} ${HHMM.format(Date.parse(r.startAt))} 예약을 요청했어요` });
    if (r.visitedAt) list.push({ id: `r-visit-${r.id}`, kind: 'reservation', at: r.visitedAt, text: `${name} ${DATE.format(Date.parse(r.visitedAt))} 방문 완료` });
  }
  for (const c of coupons) {
    const name = c.issuerKind === 'association' ? `상인회 쿠폰 '${c.associationEvent?.title ?? ''}'` : `${c.store?.name ?? storeName(c.storeId)} 쿠폰`;
    list.push({ id: `c-down-${c.couponId}`, kind: 'coupon', at: c.downloadedAt, text: `${name}을 받았어요` });
    if (c.reservation?.requestedAt) {
      const where = storeName(c.reservation.storeId);
      list.push({ id: `c-apply-${c.couponId}`, kind: 'coupon', at: c.reservation.requestedAt, text: `${where} ${HHMM.format(Date.parse(c.reservation.startAt))} 예약에 쿠폰이 적용됐어요` });
    }
    if (c.usedAt) list.push({ id: `c-use-${c.couponId}`, kind: 'coupon', at: c.usedAt, text: `${name} 사용 완료` });
    if (c.status === 'expired') list.push({ id: `c-exp-${c.couponId}`, kind: 'coupon', at: c.expiresAt, text: `${name} 기간이 만료됐어요` });
  }
  return list.filter((item) => item.at).sort((a, b) => Date.parse(b.at) - Date.parse(a.at));
}

/**
 * 활동 기록(G-16, A26 · FR-RSV-02 · FR-CPN-07). 확정 목업 GuestLog: 안내, 전체 · 예약 · 쿠폰 칩, 최근 것부터 활동 카드.
 * 별도 API 없이 내 예약(D13)과 내 쿠폰(E24)을 합친다 — 둘 다 본인 것만 오므로 본인 활동만 보인다(FR-CUS-05).
 */
export default function ActivityPage() {
  const { status, role } = useSession();
  const isMember = status === SESSION_STATUS.AUTHENTICATED && role === 'customer';
  const { stores } = useStores();
  const [filter, setFilter] = useState('all');
  const [loaded, setLoaded] = useState(null); // { reservations, coupons, nowMs, couponError } | { error }

  useEffect(() => {
    if (!isMember) return undefined;
    let active = true;
    // 쿠폰 목록을 못 불러와도 예약 활동은 보여준다
    Promise.all([getMyReservations(), getMyCoupons().catch((error) => ({ error }))])
      .then(([mine, coupons]) => {
        if (!active) return;
        setLoaded({
          reservations: mine.items.flatMap((group) => group.reservations),
          coupons: coupons.items ?? [],
          nowMs: coupons.serverTime ? Date.parse(coupons.serverTime) : Date.now(),
          couponError: coupons.error ?? null,
        });
      })
      .catch((error) => active && setLoaded({ error }));
    return () => {
      active = false;
    };
  }, [isMember]);

  if (status === SESSION_STATUS.LOADING) return <main className={styles.page} />;
  if (!isMember) {
    return (
      <main className={styles.page}>
        <section className={styles.item}>
          <div className={styles.text}>로그인하면 내 예약 · 쿠폰 활동을 볼 수 있어요</div>
          <Link to="/login" className={`${buttonStyles.button} ${buttonStyles.secondary} ${styles.action}`}>
            로그인
          </Link>
        </section>
      </main>
    );
  }

  const storeName = (storeId) => stores.find((store) => store.id === storeId)?.name ?? '가게';
  const activities = loaded?.reservations ? buildActivities(loaded.reservations, loaded.coupons, storeName) : [];
  const shown = activities.filter((item) => filter === 'all' || item.kind === filter);

  return (
    <main className={styles.page}>
      <p className={styles.intro}>내가 한 예약·쿠폰 활동만 보여요.</p>
      <div className={styles.chips} role="tablist" aria-label="활동 종류">
        {FILTERS.map((item) => (
          <button
            key={item.key}
            type="button"
            role="tab"
            aria-selected={filter === item.key}
            className={filter === item.key ? `${styles.chip} ${styles.chipOn}` : styles.chip}
            onClick={() => setFilter(item.key)}
          >
            {item.label}
          </button>
        ))}
      </div>

      {!loaded && <p className={styles.cap}>활동을 불러오는 중이에요…</p>}
      {loaded?.error && <p className={styles.cap}>활동을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.</p>}
      {loaded?.couponError && <p className={styles.cap}>쿠폰 활동을 불러오지 못해 예약 활동만 보여요.</p>}
      {loaded?.reservations && shown.length === 0 && <p className={styles.cap}>아직 활동이 없어요.</p>}

      <div className={styles.list}>
        {shown.map((item) => (
          <article key={item.id} className={styles.item}>
            <div className={styles.head}>
              <span className={item.kind === 'coupon' ? `${styles.badge} ${styles.badgeCoupon}` : styles.badge}>{KIND_LABELS[item.kind]}</span>
              <span className={styles.cap}>{whenText(item.at, loaded.nowMs)}</span>
            </div>
            <div className={styles.text}>{item.text}</div>
          </article>
        ))}
      </div>
    </main>
  );
}

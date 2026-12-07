import { useEffect, useState } from 'react';
import { Link, useLocation, useParams, useSearchParams } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { getGuestReservations } from '@/api/guest.js';
import { getMyReservations } from '@/api/reservations.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { useStores } from '@/map/useStores.js';
import { ReserveFlow } from './ReservePage.jsx';
import styles from './ReservePage.module.css';

/**
 * 기준 예약을 다시 읽는 곳(F4): 새로 고침 · 주소 직접 열기 · 뒤로 갔다 앞으로처럼 이동할 때 넘긴 값이 없을 때만 쓴다.
 * 회원은 내 예약(D13), 비회원 제한 세션은 앱 세션에 '로그인 안 함'으로 보여 비회원 예약 목록(C13)에서 찾는다.
 */
const loadMemberReservations = () => getMyReservations().then((data) => data.items.flatMap((group) => group.reservations));
const loadGuestReservations = () => getGuestReservations().then((data) => data.items);

/**
 * 다음 코스 예약(G-03). 기준 가게 예약 완료 화면(G-02) · 내 예약 · 비회원 예약 조회의 '다음 코스로 예약하기'에서 들어온다.
 * 주소: /reservations/:reservationId/next?store=추천가게ID&proposal=정식제안ID(없으면 생략)
 * 기준 예약의 가게 · 시각은 이동할 때 함께 넘긴 값(location.state)을 먼저 쓰고, 없으면 손님 종류에 맞는 예약 목록에서 다시 읽는다.
 */
export default function NextCoursePage() {
  const { reservationId } = useParams();
  const [searchParams] = useSearchParams();
  const { state } = useLocation();
  const { status: sessionStatus, role } = useSession();
  const { status, stores } = useStores();
  const passedStoreId = state?.rootStoreId ?? null;
  const passedStartAt = state?.rootStartAt ?? null;
  const passed = passedStoreId && passedStartAt ? { storeId: passedStoreId, startAt: passedStartAt } : null;
  const hasPassed = Boolean(passed);
  const [loaded, setLoaded] = useState(null); // { root: { storeId, startAt } | null } | { error }

  useEffect(() => {
    if (hasPassed || sessionStatus === SESSION_STATUS.LOADING) return undefined;
    let active = true;
    const load = sessionStatus === SESSION_STATUS.AUTHENTICATED && role === 'customer' ? loadMemberReservations : loadGuestReservations;
    load()
      .then((items) => {
        const found = items.find((item) => item.id === reservationId);
        if (active) setLoaded({ root: found ? { storeId: found.storeId, startAt: found.startAt, status: found.status } : null });
      })
      .catch((error) => active && setLoaded({ error }));
    return () => {
      active = false;
    };
  }, [hasPassed, sessionStatus, role, reservationId]);

  // 다시 읽은 예약은 확정일 때만 기준으로 쓴다(FR-RSV-11: 취소된 예약은 기준이 될 수 없다)
  const reloadedUnusable = Boolean(loaded?.root) && loaded.root.status !== 'confirmed';
  const root = passed ?? (reloadedUnusable ? null : loaded?.root) ?? null;
  const member = sessionStatus === SESSION_STATUS.AUTHENTICATED && role === 'customer';
  const back = member ? { to: '/reservations', label: '내 예약 보기', list: '내 예약' } : { to: '/guest-reservation', label: '비회원 예약 조회로', list: '비회원 예약 조회' };
  if (status === 'loading' || (!passed && !loaded)) return <main className={styles.page} />;
  const store = stores.find((item) => item.id === searchParams.get('store'));

  if (!store || !root) {
    let message = `기준 가게 예약 정보를 찾을 수 없어요. ${back.list}에서 다시 들어와 주세요.`;
    if (status === 'error') message = '가게 정보를 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.';
    else if (reloadedUnusable) message = '이 예약은 다음 코스의 기준으로 쓸 수 없어요. 확정된 예약에서만 다음 코스를 예약할 수 있어요.';
    else if (loaded?.error) message = `기준 가게 예약을 불러오지 못했어요. 로그인 상태를 확인하고 ${back.list}에서 다시 들어와 주세요.`;
    return (
      <main className={styles.page}>
        <section className={styles.card}>
          <p className={styles.notice}>{message}</p>
          <Link to={back.to} className={`${buttonStyles.button} ${buttonStyles.secondary} ${styles.linkButton}`}>
            {back.label}
          </Link>
        </section>
      </main>
    );
  }

  return (
    <ReserveFlow
      store={store}
      alley={store.alley}
      course={{ rootReservationId: reservationId, rootStoreId: root.storeId, rootStartAt: root.startAt, proposalId: searchParams.get('proposal') }}
      rootStoreName={stores.find((item) => item.id === root.storeId)?.name}
    />
  );
}

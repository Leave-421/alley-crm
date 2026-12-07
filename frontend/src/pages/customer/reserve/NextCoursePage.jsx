import { useEffect, useState } from 'react';
import { Link, useParams, useSearchParams } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { getGuestReservations } from '@/api/guest.js';
import { getMyReservations } from '@/api/reservations.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { loadServerNowMs } from '@/auth/useServerNow.js';
import { useStores } from '@/map/useStores.js';
import { ReserveFlow } from './ReservePage.jsx';
import { serviceDateKey } from './reserveTime.js';
import styles from './ReservePage.module.css';

/** 기준 예약을 읽는 곳: 회원은 내 예약(D13), 비회원 제한 세션은 앱 세션에 '로그인 안 함'으로 보여 비회원 예약 목록(C13) */
const loadMemberReservations = () => getMyReservations().then((data) => data.items.flatMap((group) => group.reservations));
const loadGuestReservations = () => getGuestReservations().then((data) => data.items);

/**
 * 다음 코스의 기준으로 쓸 수 있는지(FR-RSV-11, D12 · A36 「정식 제안의 직접 진입」).
 * 신청 · 확정은 된다. 방문 완료는 소개 신청 기한(기준 예약일 다음 날 00:00 Asia/Seoul 직전) 안, 곧 서버 시각으로 예약일이 오늘일 때만 —
 * 지도의 기준 예약 고르기(pickCourseBase)와 같은 판단. 취소 등 그 밖은 안 된다(백엔드도 취소 · 거절은 conflict).
 */
function rootUsability(reservation, nowMs) {
  if (reservation.status === 'requested' || reservation.status === 'confirmed') return 'ok';
  if (reservation.status === 'visited') return serviceDateKey(Date.parse(reservation.startAt)) === serviceDateKey(nowMs) ? 'ok' : 'expired';
  return 'unusable';
}

/**
 * 다음 코스 예약(G-03). 예약 완료 화면(G-02) · 내 예약 · 비회원 예약 조회 · 골목 지도의 '다음 코스로 예약하기'에서 들어온다.
 * 주소: /reservations/:reservationId/next?store=추천가게ID&proposal=정식제안ID(없으면 생략)
 * 기준 예약은 들어올 때마다 손님 종류에 맞는 예약 목록에서 다시 읽는다(F4) — 이동할 때 넘긴 값(location.state)은 새로 고침에서 사라지고,
 * 남아 있어도 그사이 기준 예약이 취소됐을 수 있어 쓰지 않는다.
 */
export default function NextCoursePage() {
  const { reservationId } = useParams();
  const [searchParams] = useSearchParams();
  const { status: sessionStatus, role } = useSession();
  const { status, stores } = useStores();
  const member = sessionStatus === SESSION_STATUS.AUTHENTICATED && role === 'customer';
  const [loaded, setLoaded] = useState(null); // { key, root: Reservation | null, nowMs } | { key, error }
  const key = `${member ? 'member' : 'guest'}:${reservationId}`;

  useEffect(() => {
    if (sessionStatus === SESSION_STATUS.LOADING) return undefined;
    let active = true;
    // 방문 완료의 소개 신청 기한은 서버(시연) 시각 기준
    Promise.all([(member ? loadMemberReservations : loadGuestReservations)(), loadServerNowMs()])
      .then(([items, nowMs]) => active && setLoaded({ key, root: items.find((item) => item.id === reservationId) ?? null, nowMs }))
      .catch((error) => active && setLoaded({ key, error }));
    return () => {
      active = false;
    };
  }, [sessionStatus, member, reservationId, key]);

  // 다른 기준 예약 · 다른 세션으로 바뀌면 앞 결과를 쓰지 않는다
  if (status === 'loading' || loaded?.key !== key) return <main className={styles.page} />;
  const back = member ? { to: '/reservations', label: '내 예약 보기', list: '내 예약' } : { to: '/guest-reservation', label: '비회원 예약 조회로', list: '비회원 예약 조회' };
  const store = stores.find((item) => item.id === searchParams.get('store'));
  const root = loaded.root ?? null;
  const usability = root ? rootUsability(root, loaded.nowMs) : null;

  if (!store || usability !== 'ok') {
    let message = `기준 가게 예약 정보를 찾을 수 없어요. ${back.list}에서 다시 들어와 주세요.`;
    if (status === 'error') message = '가게 정보를 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.';
    else if (loaded.error) message = `기준 가게 예약을 불러오지 못했어요. 로그인 상태를 확인하고 ${back.list}에서 다시 들어와 주세요.`;
    else if (usability === 'expired') message = '방문 완료한 예약은 그날이 끝나기 전까지만 다음 코스를 예약할 수 있어요.';
    else if (usability === 'unusable') message = '이 예약은 다음 코스의 기준으로 쓸 수 없어요. 취소된 예약에서는 다음 코스를 예약할 수 없어요.';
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

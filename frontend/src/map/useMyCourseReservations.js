import { useEffect, useState } from 'react';
import { ApiError } from '@/api/client.js';
import { getGuestReservations } from '@/api/guest.js';
import { getMyReservations } from '@/api/reservations.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { loadServerNowMs } from '@/auth/useServerNow.js';
import { serviceDateKey } from '@/pages/customer/reserve/reserveTime.js';

const EMPTY = Object.freeze({ upcoming: [], visited: [], nowMs: null });

/**
 * 손님의 예약 중 골목 화면이 쓰는 것: 앞으로 갈 예약(신청 · 확정, 시작 전 · 가까운 것부터)과 방문 완료 예약(최근 것부터).
 * '다음 코스로 예약하기'의 기준 예약 · 시트 '예약 시간'의 앞 일정을 여기서 찾는다(FR-RSV-11, A36).
 * 회원은 계정 예약, 로그인 안 함은 비회원 제한 세션(C13)의 그 전화번호 예약(#425). 둘 다 아니면 빈 목록.
 * loaded: 세션 확인과 예약 조회가 끝났는지 — 끝나기 전에 추천을 열면 탐색 노출을 남긴 뒤 정식 제안으로 바뀌어 같은 카드에 기록이 겹친다.
 */
export function useMyCourseReservations() {
  const { status, role } = useSession();
  const isMember = status === SESSION_STATUS.AUTHENTICATED && role === 'customer';
  const mayBeGuest = status === SESSION_STATUS.ANONYMOUS;
  const [loaded, setLoaded] = useState(null); // { isMember, upcoming, visited, nowMs }

  useEffect(() => {
    if (!isMember && !mayBeGuest) return undefined;
    let active = true;
    const reservations = isMember
      ? getMyReservations().then((data) => data.items.flatMap((group) => group.reservations))
      : getGuestReservations()
          .then((data) => data.items)
          .catch((error) => {
            // 제한 세션이 없으면 401 · 403 — 비회원 조회를 하지 않은 손님이라 기준 예약이 없다
            if (error instanceof ApiError && (error.status === 401 || error.status === 403)) return [];
            throw error;
          });
    // 앞으로 갈 예약 · 소개 신청 기한은 서버(시연) 시각 기준 — G-04와 같은 판단
    Promise.all([reservations, loadServerNowMs()])
      .then(([all, nowMs]) => {
        const upcoming = all
          .filter((r) => (r.status === 'requested' || r.status === 'confirmed') && Date.parse(r.startAt) > nowMs)
          .sort((a, b) => Date.parse(a.startAt) - Date.parse(b.startAt));
        const visited = all.filter((r) => r.status === 'visited').sort((a, b) => Date.parse(b.startAt) - Date.parse(a.startAt));
        if (active) setLoaded({ isMember, upcoming, visited, nowMs });
      })
      .catch((error) => {
        console.warn('내 예약을 불러오지 못해 다음 코스를 잠가 둬요.', error);
        if (active) setLoaded({ isMember, ...EMPTY });
      });
    return () => {
      active = false;
    };
  }, [isMember, mayBeGuest]);

  if (status === SESSION_STATUS.LOADING) return { loaded: false, ...EMPTY };
  if (!isMember && !mayBeGuest) return { loaded: true, ...EMPTY }; // 사장님 · 상인회
  // 세션 종류가 바뀌면 앞 세션의 예약을 쓰지 않는다
  if (loaded?.isMember !== isMember) return { loaded: false, ...EMPTY };
  return { loaded: true, upcoming: loaded.upcoming, visited: loaded.visited, nowMs: loaded.nowMs };
}

/**
 * 지도에서 고른 가게의 정식 코스 제안 기준 예약(A36, 계약 「A36 G-01 정식 제안의 직접 진입」).
 * 그 가게의 가까운 미래 신청 · 확정 예약을 먼저 쓰고, 없으면 소개 신청 기한 안의 방문 완료 예약 중 시작 시각이 가장 최근인 것.
 * 기한(applyDeadline)은 기준 예약일 다음 날 00:00(Asia/Seoul) 직전이라, 서버 시각으로 예약일이 오늘인 방문 완료만 해당한다(마감 정각부터는 제외).
 * nowMs: 가게를 고를 때 새로 읽은 서버(시연) 시각 — 화면을 연 채 자정을 넘기면 열 때 시각으로는 지난 방문 완료를 고르게 된다(#582).
 */
export function pickCourseBase(storeId, mine, nowMs) {
  const future = mine.upcoming.find((r) => r.storeId === storeId && Date.parse(r.startAt) > nowMs);
  if (future) return future;
  const today = serviceDateKey(nowMs);
  return mine.visited.find((r) => r.storeId === storeId && serviceDateKey(Date.parse(r.startAt)) === today) ?? null;
}

/** 추천 알림(#425)으로 연 기준 예약을 내 예약에서 찾는다(미래 · 방문 완료) */
export function findMyReservation(mine, reservationId) {
  return mine.upcoming.find((r) => r.id === reservationId) ?? mine.visited.find((r) => r.id === reservationId) ?? null;
}

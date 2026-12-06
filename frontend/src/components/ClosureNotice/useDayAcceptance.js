import { useEffect, useState } from 'react';
import { getAvailableSlots } from '@/api/reservations.js';

/**
 * 휴업 일정이 있는 가게 하나의 날짜별 예약 접수 여부(available-slots acceptingReservations, 날짜 단위 서버 판단).
 * 가게 목록에서 가게마다 읽지 않고, 고른 가게의 날짜 7일치만 한 번 읽는다. 일정이 없는 가게는 읽지 않는다.
 * 못 읽은 날짜는 막지 않는다(고르면 그 날짜 조회가 다시 시도하고 오류를 보인다). 모든 날짜가 막혀 있으면 아무것도 끄지 않는다.
 * @returns {{ isOff: (dateKey: string) => boolean, firstOpenKey: string | null }}
 */
export function useDayAcceptance(store, dateKeys) {
  const [loaded, setLoaded] = useState(null); // { storeId, byDate }
  const hasClosure = Boolean(store?.closure);
  const storeId = store?.id;
  const keysText = dateKeys.join(',');

  useEffect(() => {
    if (!hasClosure) return undefined;
    let active = true;
    Promise.all(
      keysText.split(',').map((key) =>
        getAvailableSlots(storeId, key)
          .then((data) => [key, data.acceptingReservations !== false])
          .catch(() => [key, true]),
      ),
    ).then((entries) => active && setLoaded({ storeId, byDate: Object.fromEntries(entries) }));
    return () => {
      active = false;
    };
  }, [storeId, hasClosure, keysText]);

  const byDate = hasClosure && loaded?.storeId === storeId ? loaded.byDate : null;
  const anyOpen = byDate ? Object.values(byDate).some(Boolean) : false;
  const isOff = (key) => anyOpen && byDate[key] === false;
  return { isOff, firstOpenKey: anyOpen ? dateKeys.find((key) => !isOff(key)) : null };
}

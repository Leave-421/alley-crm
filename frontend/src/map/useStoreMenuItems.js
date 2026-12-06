import { useEffect, useState } from 'react';
import { getStoreMenuItems } from '@/api/stores.js';

/**
 * 연 가게의 대표 메뉴(C27 공개 조회, 회원 · 비회원 · 사장님 · 상인회 누구나). 가게 상세 · 예약 · 쿠폰과 따로 불러서,
 * 실패하면(404 · 네트워크) 메뉴 영역만 비우고 시트의 나머지는 그대로 쓴다. 가게를 바꾸거나 시트를 닫으면 앞 가게의 응답은 버린다.
 */
export function useStoreMenuItems(storeId) {
  const [loaded, setLoaded] = useState(null); // { storeId, items }

  useEffect(() => {
    if (!storeId) return undefined;
    let active = true;
    getStoreMenuItems(storeId)
      .then((data) => active && setLoaded({ storeId, items: Array.isArray(data?.items) ? data.items : [] }))
      .catch((error) => {
        console.warn('대표 메뉴를 불러오지 못했어요.', error);
        if (active) setLoaded({ storeId, items: [] });
      });
    return () => {
      active = false;
    };
  }, [storeId]);

  // 다른 가게의 응답이 남아 있으면 쓰지 않는다
  return loaded?.storeId === storeId ? loaded.items : [];
}

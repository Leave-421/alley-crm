import { useEffect, useState } from 'react';
import { getRegions, getStores } from '@/api/stores.js';

// 권역의 참여 가게 목록 — CONTRACTS_API.md C6. 권역 선택은 v1 제외라 GET /regions의 첫 권역(v1은 1개)을 쓰고,
// GET /stores?regionId=로 가게 전체를 받는다. 앱에서 한 번만 불러 화면들이 나눠 쓴다(실패하면 다음에 다시 부른다).

let regionPending = null;
let storesPending = null;

/** 손님 화면이 쓰는 권역 ID(GET /regions의 첫 권역). 권역이 없으면 null */
export function loadRegionId() {
  regionPending ??= getRegions()
    .then((regions) => regions.items?.[0]?.id ?? null)
    .catch((error) => {
      regionPending = null;
      throw error;
    });
  return regionPending;
}

/** 가게 목록(Store[]) 한 번 불러 두기. 권역이 없으면 빈 목록 */
export function loadStores() {
  storesPending ??= loadRegionId()
    .then((regionId) => (regionId ? getStores(regionId).then((data) => data.items ?? []) : []))
    .catch((error) => {
      storesPending = null;
      throw error;
    });
  return storesPending;
}

/**
 * 가게 목록 { stores, status: 'loading' | 'ready' | 'error' }. 화면은 불러오는 동안 · 실패를 따로 보여 주고,
 * 가게 ID는 이 목록의 것(서버 ID)만 API에 쓴다.
 */
export function useStores() {
  const [state, setState] = useState({ status: 'loading', stores: [] });

  useEffect(() => {
    let active = true;
    loadStores()
      .then((stores) => active && setState({ status: 'ready', stores }))
      .catch((error) => {
        console.warn('가게 목록을 불러오지 못했어요.', error);
        if (active) setState({ status: 'error', stores: [] });
      });
    return () => {
      active = false;
    };
  }, []);

  return state;
}

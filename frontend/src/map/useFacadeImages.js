import { useMemo } from 'react';
import { buildFacadeImageMap } from './alleyIllustrations.js';
import { useStores } from './useStores.js';

/**
 * 가게 ID → 정면 건물 그림(골목 · 시트와 같은 그림). 가게 목록(GET /stores)을 받으면 만든다.
 * 홈 · 예약 완료처럼 골목 밖 화면에서 가게 썸네일(StoreThumb)을 그릴 때 쓴다. 아직 못 받았으면 빈 Map.
 */
export function useFacadeImages() {
  const { stores } = useStores();
  return useMemo(() => buildFacadeImageMap(stores ?? []), [stores]);
}

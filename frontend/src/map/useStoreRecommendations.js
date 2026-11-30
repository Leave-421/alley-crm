import { useEffect, useState } from 'react';
import { getRecommendations, recordRecommendationExposures, sendRecommendationFeedback } from '@/api/recommendations.js';
import { groupRecommendationCards } from '@/pages/customer/reserve/recommendationCards.js';

/**
 * 기준 가게의 지도 추천 묶음. 받은 묶음을 그린 뒤 탐색 노출을 기록한다 — 묶음마다 새 displayId,
 * 개발 모드의 이중 effect로 두 번 가도 같은 displayId라 서버가 한 번으로 친다(3.1 R-1).
 * 리롤(FR-CRS-06): 다음 묶음 조회 → 표시 → 새 displayId로 노출 기록 → 넘긴 묶음의 노출로 reroll 기록(3.11).
 * 거절: 그 카드를 이 묶음에서만 숨기고 채우지 않는다, 그 카드의 노출로 reject 기록. 사유는 묻지 않는다.
 */
export function useStoreRecommendations(storeId) {
  const [loaded, setLoaded] = useState(null); // { storeId, data, displayId, rerolledFrom? } | { storeId, error }
  const [rerolling, setRerolling] = useState(false);
  const [rejected, setRejected] = useState({ displayId: null, storeIds: [] });

  useEffect(() => {
    if (!storeId) return undefined;
    let active = true;
    getRecommendations(storeId)
      .then((data) => active && setLoaded({ storeId, data, displayId: crypto.randomUUID() }))
      .catch((error) => active && setLoaded({ storeId, error }));
    return () => {
      active = false;
    };
  }, [storeId]);

  const current = loaded?.storeId === storeId ? loaded : null;
  const [recorded, setRecorded] = useState(null); // { displayId, exposureIds: { [storeId]: exposureId } }

  useEffect(() => {
    const items = current?.data?.items;
    if (!items?.length) return undefined;
    let active = true;
    const { displayId } = current;
    // storeIds는 화면에 그린 순서(유형별 그룹 순, 3.1 '화면 순서대로')
    const storeIds = groupRecommendationCards(items).flatMap((group) => group.items.map((card) => card.store.id));
    recordRecommendationExposures({ displayId, baseStoreId: current.storeId, page: current.data.page, storeIds })
      .then((result) => {
        if (!active) return;
        setRecorded({ displayId, exposureIds: Object.fromEntries(result.items.map((item) => [item.storeId, item.exposureId])) });
        // 리롤로 그린 묶음이면 새 노출을 기록한 뒤 넘긴 묶음의 리롤을 남긴다(같은 노출 · 종류는 서버가 한 번으로 친다)
        if (current.rerolledFrom?.length) {
          sendRecommendationFeedback('reroll', current.rerolledFrom).catch((error) => console.warn('리롤 기록 실패', error));
        }
      })
      .catch((error) => console.warn('추천 표시 기록 실패', error));
    return () => {
      active = false;
    };
  }, [current]);

  // 리롤 · 거절 기록은 그 카드를 그렸을 때 받은 노출 ID로만 한다(3.11)
  // 추천을 못 불러왔으면(current.error) displayId가 없다 — 없는 값끼리 같다고 보면 안 된다(#339와 같은 실수)
  const exposureIds = current?.displayId && recorded?.displayId === current.displayId ? recorded.exposureIds : {};
  const rejectedIds = current?.displayId && rejected.displayId === current.displayId ? rejected.storeIds : [];

  function reroll() {
    const data = current?.data;
    if (rerolling || !data || data.pageCount <= 1) return;
    const rerolledFrom = Object.values(exposureIds);
    setRerolling(true);
    getRecommendations(storeId, (data.page + 1) % data.pageCount)
      .then((next) => setLoaded({ storeId, data: next, displayId: crypto.randomUUID(), rerolledFrom }))
      .catch((error) => console.warn('다른 추천을 불러오지 못했어요.', error)) // 지금 묶음을 그대로 둔다
      .finally(() => setRerolling(false));
  }

  function reject(cardStoreId) {
    if (!current?.displayId) return;
    setRejected({ displayId: current.displayId, storeIds: [...rejectedIds, cardStoreId] });
    const exposureId = exposureIds[cardStoreId];
    if (exposureId) sendRecommendationFeedback('reject', [exposureId]).catch((error) => console.warn('거절 기록 실패', error));
  }

  if (!current) return null;
  const items = current.data?.items.filter((card) => !rejectedIds.includes(card.store.id));
  return { ...current, items, allRejected: rejectedIds.length > 0 && items?.length === 0, canReroll: (current.data?.pageCount ?? 0) > 1, rerolling, reroll, reject };
}

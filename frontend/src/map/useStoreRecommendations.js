import { useEffect, useState } from 'react';
import { ApiError } from '@/api/client.js';
import { getRecommendations, recordRecommendationExposures, sendRecommendationFeedback } from '@/api/recommendations.js';
import { groupRecommendationCards } from '@/pages/customer/reserve/recommendationCards.js';

const NETWORK_RETRIES = 2; // 네트워크 실패면 같은 displayId로 다시 보낸다(3.11 리롤 순서 3, 서버가 한 번으로 친다)
const RETRY_DELAY_MS = 800;
const MAX_CONFLICT_REDRAWS = 1;

/** 표시 기록. 서버에 닿지 못했을 때(status 0)만 같은 내용 · 같은 displayId로 몇 번 다시 보낸다 */
async function recordWithRetry(body, isActive) {
  for (let attempt = 0; ; attempt += 1) {
    try {
      return await recordRecommendationExposures(body);
    } catch (error) {
      const network = error instanceof ApiError && error.status === 0;
      if (!network || attempt >= NETWORK_RETRIES || !isActive()) throw error;
      await new Promise((resolve) => setTimeout(resolve, RETRY_DELAY_MS * (attempt + 1)));
    }
  }
}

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
    const page = current.data.page;
    recordWithRetry({ displayId, baseStoreId: current.storeId, page, storeIds }, () => active)
      .then((result) => {
        if (!active) return;
        setRecorded({ displayId, exposureIds: Object.fromEntries(result.items.map((item) => [item.storeId, item.exposureId])) });
        // 리롤로 그린 묶음이면 새 노출을 기록한 뒤 넘긴 묶음의 리롤을 남긴다(같은 노출 · 종류는 서버가 한 번으로 친다)
        if (current.rerolledFrom?.length) {
          sendRecommendationFeedback('reroll', current.rerolledFrom).catch((error) => console.warn('리롤 기록 실패', error));
        }
      })
      .catch((error) => {
        if (!active) return;
        // 3.11 리롤 순서 3: 그사이 후보가 바뀌었으면(409) 같은 page를 다시 조회해 새 displayId로 다시 그린다.
        // 넘긴 묶음의 리롤 기록(rerolledFrom)은 다시 그린 묶음을 기록한 뒤 보내도록 넘겨 둔다. 계속 409면 한 번만 다시 그린다
        if (error instanceof ApiError && error.code === 'conflict' && (current.conflictRetries ?? 0) < MAX_CONFLICT_REDRAWS) {
          getRecommendations(current.storeId, page)
            .then((data) => active && setLoaded({ ...current, data, displayId: crypto.randomUUID(), conflictRetries: (current.conflictRetries ?? 0) + 1 }))
            .catch((reloadError) => console.warn('추천을 다시 불러오지 못했어요.', reloadError));
          return;
        }
        console.warn('추천 표시 기록 실패', error);
      });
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

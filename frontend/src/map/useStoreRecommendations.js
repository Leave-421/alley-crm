import { useEffect, useRef, useState } from 'react';
import { ApiError } from '@/api/client.js';
import { getCourseProposals, getRecommendations, recordCourseProposals, recordRecommendationExposures, sendRecommendationFeedback } from '@/api/recommendations.js';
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
 *
 * proposalReservationId: 정식 코스 제안의 기준 예약 — 추천 알림으로 연 예약(#425) 또는 지도에서 고른 가게의 내 예약(A36).
 * 있으면 탐색 추천 대신 그 예약의 정식 코스 제안(3.1)을 조회 · 표시 기록하고 카드마다 courseProposalId(proposalId)를 붙인다
 * — 같은 조합은 서버가 1건으로 센다(FR-CRS-02 #3). 같은 카드에 탐색 노출은 보내지 않는다. 리롤은 서버 page만,
 * 거절은 화면에서 숨기기만 한다(피드백은 탐색 노출 ID만 받음, 3.11).
 * 서버가 그 기준 예약을 받지 않으면(404 · 409) 탐색 추천으로 열고(formal: false), 그 밖의 실패는 오류로 둔다(retry로 다시).
 * shown: 카드가 지금 화면에 보이는지(넓은 화면 패널을 접으면 false). 안 보이는 동안은 표시 기록(탐색 노출 · 정식 제안)을 보내지 않고,
 * 다시 보이면 같은 displayId로 기록한다 — 서버는 같은 표시로 한 번만 센다(#582).
 * proposalStatus(정식만): 'recording' 표시 기록 중 · 'ready' 제안 ID 받음 · 'error' 기록 실패 — 화면은 'ready'에서만 다음 코스를 연다.
 */
function loadCards(storeId, proposalReservationId, page = 0) {
  if (!proposalReservationId) return getRecommendations(storeId, page).then((data) => ({ data, formal: false }));
  return getCourseProposals(proposalReservationId, page)
    .then((data) => ({ data, formal: true }))
    .catch((error) => {
      if (!(error instanceof ApiError) || (error.code !== 'not_found' && error.code !== 'conflict')) throw error;
      console.warn('정식 코스 제안을 열지 못해 지도 추천으로 보여줘요.', error);
      return getRecommendations(storeId, page).then((data) => ({ data, formal: false }));
    });
}

export function useStoreRecommendations(storeId, proposalReservationId = null, shown = true) {
  const [loaded, setLoaded] = useState(null); // { storeId, data, displayId, rerolledFrom? } | { storeId, error }
  const [rerolling, setRerolling] = useState(false);
  const [rejected, setRejected] = useState({ displayId: null, storeIds: [] });

  useEffect(() => {
    if (!storeId) return undefined;
    let active = true;
    loadCards(storeId, proposalReservationId)
      .then(({ data, formal }) => active && setLoaded({ storeId, proposalReservationId, data, formal, displayId: crypto.randomUUID() }))
      .catch((error) => active && setLoaded({ storeId, proposalReservationId, error }));
    return () => {
      active = false;
    };
  }, [storeId, proposalReservationId]);

  const current = loaded?.storeId === storeId && loaded.proposalReservationId === proposalReservationId ? loaded : null;
  const [proposals, setProposals] = useState(null); // 정식 제안: { displayId, ids: { [storeId]: courseProposalId } } | { displayId, error: true }
  const [recorded, setRecorded] = useState(null); // { displayId, exposureIds: { [storeId]: exposureId } }
  const recordedDisplayId = useRef(null); // 표시 기록이 끝난 묶음 — 패널을 접었다 펼쳐도 다시 보내지 않는다

  useEffect(() => {
    const items = current?.data?.items;
    if (!items?.length || !shown || recordedDisplayId.current === current.displayId) return undefined;
    let active = true;
    const { displayId } = current;
    // storeIds는 화면에 그린 순서(유형별 그룹 순, 3.1 '화면 순서대로')
    const storeIds = groupRecommendationCards(items).flatMap((group) => group.items.map((card) => card.store.id));
    const page = current.data.page;
    if (current.formal) {
      // 정식 제안 표시 기록(3.1, 조합당 1건). 방문자 기록 줄에 서지 않는다(3.13)
      recordCourseProposals(current.proposalReservationId, storeIds)
        .then((result) => {
          if (!active) return;
          recordedDisplayId.current = displayId;
          setProposals({ displayId, ids: Object.fromEntries(result.items.map((item) => [item.storeId, item.courseProposalId])) });
        })
        .catch((error) => {
          if (!active) return;
          // 409: 그사이 후보가 바뀜 — 같은 기준 · 같은 page를 다시 읽어 새 displayId로 그린 뒤 실제로 새로 그린 카드만 기록한다(한 번만)
          if (error instanceof ApiError && error.code === 'conflict' && (current.conflictRetries ?? 0) < MAX_CONFLICT_REDRAWS) {
            getCourseProposals(current.proposalReservationId, page)
              .then((data) => active && setLoaded({ ...current, data, displayId: crypto.randomUUID(), conflictRetries: (current.conflictRetries ?? 0) + 1 }))
              .catch((reloadError) => {
                console.warn('정식 코스 제안을 다시 불러오지 못했어요.', reloadError);
                if (active) setProposals({ displayId, error: true });
              });
            return;
          }
          console.warn('정식 코스 제안 기록 실패', error);
          setProposals({ displayId, error: true });
        });
      return () => {
        active = false;
      };
    }
    recordWithRetry({ displayId, baseStoreId: current.storeId, page, storeIds }, () => active)
      .then((result) => {
        if (!active) return;
        recordedDisplayId.current = displayId;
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
  }, [current, shown]);

  // 리롤 · 거절 기록은 그 카드를 그렸을 때 받은 노출 ID로만 한다(3.11)
  // 추천을 못 불러왔으면(current.error) displayId가 없다 — 없는 값끼리 같다고 보면 안 된다(#339와 같은 실수)
  const exposureIds = current?.displayId && recorded?.displayId === current.displayId ? recorded.exposureIds : {};
  const rejectedIds = current?.displayId && rejected.displayId === current.displayId ? rejected.storeIds : [];
  const proposalsNow = current?.displayId && proposals?.displayId === current.displayId ? proposals : null;
  const proposalIds = proposalsNow?.ids ?? {};
  let proposalStatus = null;
  if (current?.formal) proposalStatus = !current.data?.items?.length ? 'ready' : proposalsNow ? (proposalsNow.error ? 'error' : 'ready') : 'recording';

  // 다시 시도: 지금 page를 처음부터 다시 읽어 새 displayId로 그린다(오류 · 정식 기록 실패 · 정식을 못 연 경우)
  function retry() {
    if (!storeId) return;
    const page = current?.data?.page ?? 0;
    loadCards(storeId, proposalReservationId, page)
      .then(({ data, formal }) => setLoaded({ storeId, proposalReservationId, data, formal, displayId: crypto.randomUUID() }))
      .catch((error) => setLoaded({ storeId, proposalReservationId, error }));
  }

  function reroll() {
    const data = current?.data;
    if (rerolling || !data || data.pageCount <= 1) return;
    const rerolledFrom = Object.values(exposureIds);
    setRerolling(true);
    const nextPage = (data.page + 1) % data.pageCount;
    // 정식 제안은 서버 page만 넘긴다(리롤 피드백 없음, 3.11)
    const request = current.formal ? getCourseProposals(proposalReservationId, nextPage) : getRecommendations(storeId, nextPage);
    request
      .then((next) => setLoaded({ storeId, proposalReservationId, formal: current.formal, data: next, displayId: crypto.randomUUID(), rerolledFrom: current.formal ? [] : rerolledFrom }))
      .catch((error) => console.warn('다른 추천을 불러오지 못했어요.', error)) // 지금 묶음을 그대로 둔다
      .finally(() => setRerolling(false));
  }

  function reject(cardStoreId) {
    if (!current?.displayId) return;
    setRejected({ displayId: current.displayId, storeIds: [...rejectedIds, cardStoreId] });
    if (current.formal) return; // 정식 제안은 거절 피드백이 없다(3.11)
    const exposureId = exposureIds[cardStoreId];
    if (exposureId) sendRecommendationFeedback('reject', [exposureId]).catch((error) => console.warn('거절 기록 실패', error));
  }

  if (!current) return null;
  // proposalId: 정식 제안을 기록해 받은 ID. 탐색 추천 · 기록 전은 null('다음 코스로 예약하기'가 소개 후보 없이 간다)
  const items = current.data?.items
    .filter((card) => !rejectedIds.includes(card.store.id))
    .map((card) => ({ ...card, proposalId: proposalIds[card.store.id] ?? null }));
  return { ...current, items, allRejected: rejectedIds.length > 0 && items?.length === 0, canReroll: (current.data?.pageCount ?? 0) > 1, rerolling, reroll, reject, retry, proposalStatus };
}

import { queueBrowsingRecord } from '@/api/browsing.js';
import { api } from '@/api/client.js';

// 다음 방문 추천 — CONTRACTS_API.md 「3.1 다음 방문 추천」(E7).

/** 추천 근거 배지(CONTRACTS.md 「3」 badge) */
export const RECOMMENDATION_BADGE_LABELS = Object.freeze({
  visit_data: '방문 데이터 기반',
  local_popular: '지역 인기 가게',
});

/**
 * 기준 가게의 다음 방문 추천(최대 3곳 한 묶음). 로그인 불필요, 기록하지 않는다.
 * @returns {Promise<{ baseStoreId: string, page: number, pageCount: number, items: object[], publicData: { source: string, period: string } | null }>}
 */
export function getRecommendations(baseStoreId, page = 0) {
  return api.get('/api/v1/recommendations', { query: { baseStoreId, page } });
}

/**
 * 지도 추천 표시 기록(탐색 노출). 카드 묶음을 실제로 그린 뒤 한 번 보낸다. displayId는 묶음을 새로 그릴 때마다 새 UUID,
 * 재전송이면 같은 값. storeIds는 그린 가게(1 ~ 3곳, 화면 순서). 응답 exposureId는 쿠폰 출처(FR-CPN-10)에 쓴다.
 * @returns {Promise<{ items: { storeId: string, exposureId: string }[] }>}
 */
export function recordRecommendationExposures({ displayId, baseStoreId, page, storeIds }) {
  return queueBrowsingRecord(() => api.post('/api/v1/recommendation-exposures', { displayId, baseStoreId, page, storeIds }));
}

/**
 * 기준 예약의 정식 코스 제안(E7). 손님(회원 · 비회원 제한 세션)만, 남의 예약이면 404. 기록하지 않는다.
 * @returns {Promise<{ baseReservationId: string, baseStoreId: string, applyDeadline: string, page: number, pageCount: number, items: object[], publicData: object | null }>}
 */
export function getCourseProposals(baseReservationId, page = 0) {
  return api.get('/api/v1/course-proposals', { query: { baseReservationId, page } });
}

/**
 * 정식 코스 제안 표시 기록. 실제로 그린 가게(1 ~ 3곳)를 보내면 가게마다 courseProposalId를 돌려준다(조합당 1건).
 * '다음 코스로 예약하기'에서 그 ID를 예약 요청에 그대로 넘긴다(D12).
 * @returns {Promise<{ items: { storeId: string, courseProposalId: string, firstShownAt: string }[] }>}
 */
export function recordCourseProposals(baseReservationId, storeIds) {
  return api.post('/api/v1/course-proposals', { baseReservationId, storeIds });
}

/**
 * 추천 거절 · 리롤 기록(3.11, E8). 누구나. 사유는 받지 않는다(FR-CRS-06). 순위에는 쓰이지 않는다.
 * type 'reject'는 숨긴 카드의 노출, 'reroll'은 넘긴 묶음의 노출들(1 ~ 3개).
 */
export function sendRecommendationFeedback(type, exposureIds) {
  return queueBrowsingRecord(() => api.post('/api/v1/recommendation-feedback', { type, exposureIds }));
}

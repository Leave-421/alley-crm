import { queueBrowsingRecord } from '@/api/browsing.js';
import { api } from '@/api/client.js';

// 오늘의 코스 — CONTRACTS_API.md 3.7(E10) 조회 · 3.3(E3) 노출 · 클릭 기록.

/**
 * 오늘의 코스(누구나, 기록 없음). 서버 지금 시각의 요일 구분 × 시간대 칸에서 고른 최대 3개.
 * @returns {Promise<{ dayType: 'weekday' | 'weekend', timeBand: string, items: { rank: number, stores: object[], badge: string, couponStoreCount: number }[] }>}
 */
export function getTodayCourses(regionId) {
  return api.get('/api/v1/today-courses', { query: { regionId } });
}

/**
 * 오늘의 코스 노출 · 클릭 기록(누구나, 응답 204). 카드를 그린 뒤 코스마다 impression 한 번, 누르면 click 한 번.
 * dayType · timeBand는 오늘의 코스 응답 값을 그대로. 정식 코스 제안 · 소개 연결은 만들지 않는다.
 */
export function recordCoursePreview({ type, storeIds, dayType, timeBand }) {
  return queueBrowsingRecord(() => api.post('/api/v1/course-previews', { type, storeIds, dayType, timeBand }));
}

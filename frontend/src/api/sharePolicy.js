import { api } from '@/api/client.js';

// 정보 공유 설정 — CONTRACTS_API.md 「1」 정보 공유 설정(C11). 권역은 서버가 상인회 세션 계정으로 정한다.

/**
 * 공유 항목 shareItem(CONTRACTS.md 「3」)과 쓰는 곳. 필수 항목의 쓰는 곳은 05-policy 「공유」(식별 · 추천 · 소개 판정),
 * 켜고 끄는 항목은 FR-CUS-05(추천과 집계 계산에만), 성별 · 연령대는 C11(끄면 추천이 쓰지 않음)을 따른다.
 */
export const SHARE_ITEMS = Object.freeze({
  name: { label: '이름', use: '손님 식별' },
  phone: { label: '연락처', use: '손님 식별' },
  visited_stores: { label: '방문한 가게 목록', use: '다음 방문 추천 · 소개 판정' },
  party_size: { label: '인원', use: '추천 · 집계 계산' },
  visit_datetime: { label: '방문 일시', use: '추천 · 집계 계산' },
  gender_age_group: { label: '성별 · 연령대', use: '추천 · 집계 계산. 끄면 추천이 손님의 성별 · 연령대를 쓰지 않아요' },
});

/** 공유 설정 보기(상인회). 응답 { items: [{ item, enabled, required }] } — 6개, 정해진 순서 */
export function getSharePolicy() {
  return api.get('/api/v1/association/share-policy');
}

/** 항목 하나 켜기 · 끄기. 필수 항목을 끄면 409 conflict. 응답은 GET과 같은 전체 목록 */
export function updateSharePolicyItem(item, enabled) {
  return api.put(`/api/v1/association/share-policy/${encodeURIComponent(item)}`, { enabled });
}

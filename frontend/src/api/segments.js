import { api } from '@/api/client.js';

// 사장님 세그먼트 분석 — CONTRACTS_API.md 「1」 사장님 세그먼트 분석(C16). 가게는 서버가 세션 계정으로 정한다.

/** segment 값 → 글자와 비율 구간(위 계약 표 순서) */
export const SEGMENTS = Object.freeze([
  { value: 'exclusive', label: '우리 가게만', range: '100%' },
  { value: 'mostly', label: '주로 우리 가게', range: '50% 이상 100% 미만' },
  { value: 'sometimes', label: '가끔', range: '25% 이상 50% 미만' },
  { value: 'rarely', label: '드물게', range: '25% 미만' },
]);

/**
 * 우리 가게 세그먼트(O-06, 전체 기간). 우리 가게를 방문 처리한 손님을 '이용한 전체 가게 중 우리 가게 비율'로 네 묶음에 나눈다.
 * 5명 미만 숨김을 적용하지 않는다(11-23 (2)). 묶음 숫자만, 손님 단위 값은 없다.
 * @returns {Promise<{ totalCustomers: number, segments: { segment: string, customerCount: number, visitCount: number }[] }>}
 */
export function getSegments() {
  return api.get('/api/v1/owner/segments');
}

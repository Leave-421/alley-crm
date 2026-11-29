import { api } from '@/api/client.js';

// 사장님 분석 — CONTRACTS_API.md 「1」 사장님 손님 흐름(C17).

/**
 * 우리 가게 손님 흐름(O-07, 기간 전체). inbound: 다른 가게 → 같은 날 이어서 우리 가게, outbound: 우리 가게 → 같은 날 이어서 다른 가게.
 * 항목 `{ storeId, storeName, moves: { count, belowMinimum } }` — 보이는 묶음을 많은 순으로, 숨긴(1 ~ 4명) 묶음은 뒤에 가게 ID 순.
 * @returns {Promise<{ inbound: object[], outbound: object[] }>}
 */
export function getCustomerFlows() {
  return api.get('/api/v1/owner/customer-flows');
}

import { ALLEYS } from './storeCatalog.js';

// 추천 가게를 따라 옮겨 다닐 때 지나온 가게들(A37, #570): [{ storeId, alley }], 마지막이 바로 앞 가게.
// 다른 골목으로 옮겨 갈 때는 주소의 `trail=골목:가게ID,골목:가게ID`로 넘긴다.
// ponytail: 주소 길이를 위해 최근 20곳만 둔다
const MAX_TRAIL = 20;

export function parseTrail(value) {
  if (!value) return [];
  return value
    .split(',')
    .map((part) => {
      const [alley, storeId] = part.split(':');
      return ALLEYS.includes(alley) && storeId ? { storeId, alley } : null;
    })
    .filter(Boolean)
    .slice(-MAX_TRAIL);
}

export function pushTrail(trail, entry) {
  return [...trail, entry].slice(-MAX_TRAIL);
}

/** trail을 담아 그 골목의 가게를 여는 주소 */
export function storeLink(alley, storeId, trail) {
  const query = new URLSearchParams({ focus: storeId });
  if (trail.length) query.set('trail', trail.map((entry) => `${entry.alley}:${entry.storeId}`).join(','));
  return `/alleys/${alley}?${query}`;
}

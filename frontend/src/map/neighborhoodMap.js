import { MOCK_STORES } from './storeCatalog.js';

// 확정 목업(AssocFlow · OwnerAlley)의 동네 그림 위 가게 점 15곳. 그림 폭 · 높이에 대한 비율(0 ~ 1)이고,
// 목업 순서(정문 앞 5 → 중앙 5 → 뒷길 5)대로 시드 가게(storeCatalog 순서)에 붙인다.
const DOTS = [
  [0.62, 0.82], [0.62, 0.71], [0.39, 0.75], [0.62, 0.6], [0.39, 0.62],
  [0.13, 0.44], [0.21, 0.56], [0.78, 0.44], [0.88, 0.56], [0.58, 0.44],
  [0.12, 0.05], [0.29, 0.17], [0.66, 0.05], [0.77, 0.17], [0.89, 0.05],
];

// 시드에 없는 가게는 소속 골목 자리에 둔다(홈 동네 그림의 골목 핀 위치와 같다)
const ALLEY_ANCHORS = Object.freeze({ front_gate: [0.494, 0.8], center: [0.14, 0.527], back_street: [0.62, 0.13] });

/**
 * 동네 그림 위 가게 위치 [u, v](0 ~ 1). 시드 가게 ID → 이름 순으로 찾고, 없으면 소속 골목 자리, 그것도 없으면 null.
 * @param {{ id?: string, name?: string, alley?: string }} store
 */
export function neighborhoodPosition(store) {
  const index = MOCK_STORES.findIndex((seed) => seed.id === store.id || (store.name && seed.name === store.name));
  if (index >= 0 && DOTS[index]) return DOTS[index];
  return ALLEY_ANCHORS[store.alley] ?? null;
}

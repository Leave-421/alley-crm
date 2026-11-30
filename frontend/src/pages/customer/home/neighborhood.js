import neighborhoodPhoto from './assets/neighborhood.webp';

/** 동네 항공 사진(홈 G-14 · 길찾기 G-06이 같이 쓴다) */
export const NEIGHBORHOOD_PHOTO = neighborhoodPhoto;

/**
 * 동네 그림 위 골목 이름표 자리(그림 폭 · 높이 대비 %). 확정 목업 GuestHome의 값 그대로 —
 * 캠퍼스 뒤가 뒷길, 앞을 가로지르는 길이 중앙, 정문에서 아래로 뻗은 길이 정문 앞 골목이다.
 */
export const ALLEY_PINS = Object.freeze([
  { alley: 'back_street', left: 62, top: 13 },
  { alley: 'center', left: 14, top: 52.7 },
  { alley: 'front_gate', left: 49.4, top: 80 },
]);

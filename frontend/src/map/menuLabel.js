/**
 * 가게 시트 메뉴 영역의 이름(FR-STO-02 #10 '대표 메뉴 · 상품 · 서비스'). 업종에 맞춰 부른다 —
 * 문구점 · 서점 · 소품샵은 파는 물건이라 '상품', 공방은 체험과 만든 물건을 함께 팔아서 '체험 · 상품', 나머지(음식점 · 카페 · 디저트 · 주점)와 모르는 업종은 '메뉴'.
 * 받침에 따라 조사가 달라서(메뉴를 · 상품을) 목적격 · 주격 조사를 붙인 문구도 함께 준다.
 */
const MENU = Object.freeze({ label: '대표 메뉴', object: '대표 메뉴를', subject: '대표 메뉴가' });
const GOODS = Object.freeze({ label: '대표 상품', object: '대표 상품을', subject: '대표 상품이' });
const EXPERIENCE = Object.freeze({ label: '대표 체험 · 상품', object: '대표 체험 · 상품을', subject: '대표 체험 · 상품이' });

const BY_CATEGORY = Object.freeze({ stationery: GOODS, bookstore: GOODS, gift_shop: GOODS, workshop: EXPERIENCE });

export function menuLabel(category) {
  return BY_CATEGORY[category] ?? MENU;
}

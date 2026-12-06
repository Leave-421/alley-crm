import { http, HttpResponse } from 'msw/http';
import { errorResponse } from '../responses.js';
import { MOCK_STORES } from '@/map/storeCatalog.js';

// C27(#508) 공개 메뉴 조회 계약의 목: GET /api/v1/stores/{storeId}/menu-items — 회원 · 비회원 동일한 공개 조회.
// 메뉴가 없으면 200 + items [], 없는 가게(비공개 · 탈퇴 포함)는 404 not_found. price null = 가격 생략, 0 = 0원. imageUrl null = 사진 없음.
// 응답에 메뉴 ID는 없다. 사진 주소는 프론트 기준 경로라 그대로 src에 쓴다(E31이 준비한 WebP).

const AMERICANO = '/images/menus/americano-v1.webp';
const LATTE = '/images/menus/caffe-latte-v1.webp';

// 키는 목 가게 ID(MOCK_STORES, 1 ~ 15). 책갈피 서점(4) · 실과 바늘(15)은 메뉴 미등록 예시
const MENU_ITEMS = {
  1: [
    { name: '아이스 아메리카노', price: 4000, imageUrl: AMERICANO },
    { name: '카페라테', price: 4500, imageUrl: LATTE },
    { name: '미니 버터 쿠키 시식', price: 0, imageUrl: null },
  ],
  2: [
    { name: '손글씨 노트', price: 6500, imageUrl: null },
    { name: '연필 세트', price: 12000, imageUrl: null },
    { name: '이름 새기기', price: null, imageUrl: null },
  ],
  3: [
    { name: '제육 백반', price: 9000, imageUrl: null },
    { name: '생선구이 백반', price: 10000, imageUrl: null },
    { name: '된장찌개', price: 8000, imageUrl: null },
  ],
  4: [],
  5: [
    { name: '핸드드립', price: 5500, imageUrl: null },
    { name: '콜드브루', price: 5000, imageUrl: null },
    { name: '원두 200g', price: 16000, imageUrl: null },
  ],
  6: [
    { name: '잔치국수', price: 7000, imageUrl: null },
    { name: '비빔국수', price: 7500, imageUrl: null },
    { name: '왕만두', price: 6000, imageUrl: null },
  ],
  7: [
    { name: '오늘의 브런치', price: 12000, imageUrl: null },
    { name: '플랫화이트', price: 4800, imageUrl: null },
  ],
  8: [
    { name: '생크림 케이크 한 조각', price: 6500, imageUrl: null },
    { name: '마카롱 3개', price: 7000, imageUrl: null },
    { name: '시즌 푸딩', price: 5500, imageUrl: null },
  ],
  9: [
    { name: '마르게리타', price: 14000, imageUrl: null },
    { name: '고르곤졸라', price: 15000, imageUrl: null },
  ],
  10: [
    { name: '손뜨개 키링', price: 8000, imageUrl: null },
    { name: '엽서 세트', price: null, imageUrl: null },
  ],
  11: [
    { name: '어묵탕', price: 12000, imageUrl: null },
    { name: '감자전', price: 9000, imageUrl: null },
    { name: '모둠 안주', price: 18000, imageUrl: null },
  ],
  12: [
    { name: '삼겹살 1인분', price: 14000, imageUrl: null },
    { name: '갈비살 1인분', price: 18000, imageUrl: null },
  ],
  13: [
    { name: '원데이 클래스', price: 35000, imageUrl: null },
    { name: '머그컵 만들기 체험', price: null, imageUrl: null },
  ],
  14: [
    { name: '생맥주 500cc', price: 4500, imageUrl: null },
    { name: '감자튀김', price: 6000, imageUrl: null },
  ],
  15: [],
};

export const storeMenuHandlers = [
  http.get('/api/v1/stores/:storeId/menu-items', ({ params }) => {
    if (!MOCK_STORES.some((store) => store.id === params.storeId)) return errorResponse(404, 'not_found', '가게를 찾을 수 없어요.');
    return HttpResponse.json({ items: MENU_ITEMS[params.storeId] ?? [] });
  }),
];

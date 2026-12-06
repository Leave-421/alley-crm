import { api } from '@/api/client.js';

// 가게 가입(C5) · 가게 목록 · 위치(C6) — CONTRACTS_API.md 「1. 계정 · 가게 · 손님 · 알림 · 분석」.
// 상인회 API는 서버가 로그인 계정의 권역으로 범위를 정한다(다른 권역 가게는 404).

/** 업종 enum(CONTRACTS.md 「3」 store.category)과 화면 글자 */
export const STORE_CATEGORY_LABELS = Object.freeze({
  restaurant: '음식점',
  cafe: '카페',
  dessert: '디저트',
  pub: '주점',
  workshop: '공방',
  bookstore: '서점',
  gift_shop: '소품샵',
  stationery: '문구점',
});

/** 소속 골목 enum(store.alley) */
export const STORE_ALLEY_LABELS = Object.freeze({
  front_gate: '정문 앞',
  center: '중앙',
  back_street: '뒷길',
});

/** 영업 상태 enum(store.businessStatus). 사장님이 바꾼다 */
export const BUSINESS_STATUS_LABELS = Object.freeze({
  open: '영업',
  paused: '휴업',
  closed: '운영 중단',
});

/** 가입 상태 enum(store.joinStatus) */
export const JOIN_STATUS_LABELS = Object.freeze({
  requested: '신청',
  approved: '승인',
  rejected: '거절',
  withdraw_requested: '탈퇴 신청',
  withdrawn: '탈퇴',
});

/** 휴무일 enum(store.closedDays) 순서대로 */
export const WEEKDAY_LABELS = Object.freeze({ mon: '월', tue: '화', wed: '수', thu: '목', fri: '금', sat: '토', sun: '일' });

/** 위치 수정 입력 범위(C6). 서버가 다시 검사하고, 화면은 미리 알려 주는 데만 쓴다. */
export const LOCATION_LIMITS = Object.freeze({ addressMaxLength: 200, mapMin: -999.9999, mapMax: 999.9999, mapScale: 4 });

/** 권역의 참여 가게 목록(승인 · 탈퇴 신청). 페이지 없이 전부. @returns {Promise<{ items: object[] }>} */
export function getStores(regionId) {
  return api.get('/api/v1/stores', { query: { regionId } });
}

/** 가게 위치 · 주소 수정(상인회). 응답은 고친 Store. */
export function updateStoreLocation(storeId, { address, alley, mapX, mapY }) {
  return api.put(`/api/v1/stores/${encodeURIComponent(storeId)}/location`, { address, alley, mapX, mapY });
}

/** 내 권역의 가게 가입 목록(상인회). 오래된 신청부터, 공통 페이지. */
export function getStoreJoins({ status = 'requested', page = 0, size = 20 } = {}) {
  return api.get('/api/v1/store-joins', { query: { status, page, size } });
}

/** 가입 승인. 응답은 StoreJoin. */
export function approveStoreJoin(storeId) {
  return api.post(`/api/v1/store-joins/${encodeURIComponent(storeId)}/approve`);
}

/** 가입 거절. 응답은 StoreJoin. */
export function rejectStoreJoin(storeId) {
  return api.post(`/api/v1/store-joins/${encodeURIComponent(storeId)}/reject`);
}

/** 탈퇴 처리(C7, 상인회): withdraw_requested → withdrawn. 최종 탈퇴 조건(남은 예약 없음 · 관련 달 정산 확정, #401)이 하나라도 안 맞으면 409 conflict. 응답은 StoreJoin. */
export function withdrawStore(storeId) {
  return api.post(`/api/v1/store-joins/${encodeURIComponent(storeId)}/withdraw`);
}

/** 탈퇴 신청(C7, 사장님 내 가게): approved → withdraw_requested. 승인된 가게면 언제나 받는다(남은 예약 · 정산은 처리 때만 확인, #401). 응답은 StoreJoin. */
export function requestStoreWithdrawal() {
  return api.post('/api/v1/owner/store/withdrawal');
}

/**
 * 남은 예약 · 달별 소개 수수료(C7 후속 #380 → C7 후속 2 #401). openReservationCount: 남은 신청 · 확정 예약 수(0보다 크면 탈퇴 처리 409).
 * items: 그 가게 예약이 있는 달 · 소개 수수료를 낸 달마다 한 줄, 달 순. 수수료가 없는 달은 fee 0. fee는 정정 차액을 포함해 월 정산(A-04)과 같은 금액.
 * confirmed: false인 달(확정을 기다리는 달)이 있으면 탈퇴 처리가 409로 거절된다. 예약도 수수료도 없으면 빈 목록.
 * @returns {Promise<{ openReservationCount: number, items: { month: string, fee: number, confirmed: boolean }[] }>}
 */
export function getMyWithdrawalFees() {
  return api.get('/api/v1/owner/store/withdrawal/fees');
}

/** 상인회: 자기 권역 가게의 달별 소개 수수료(다른 권역 404). 모양은 getMyWithdrawalFees와 같다. */
export function getStoreWithdrawalFees(storeId) {
  return api.get(`/api/v1/store-joins/${encodeURIComponent(storeId)}/fees`);
}

// ── 사장님 쪽 가게 가입(C5) · 공개 권역 조회(C6) ──

/** 가게 가입 신청 입력 규칙(C5 StoreJoinInfo). 아이디 · 비밀번호 규칙은 회원가입(SIGNUP_RULES)과 같다. */
export const STORE_JOIN_RULES = Object.freeze({ nameMax: 50 });

/** 권역 목록(로그인 불필요). v1은 권역이 1개라 items[0].id를 쓴다(권역 선택 없음). */
export function getRegions() {
  return api.get('/api/v1/regions');
}

/**
 * 가게 가입 신청: 가게(requested)와 사장님 계정을 같이 만든다. 로그인 세션은 만들지 않는다.
 * 실패: invalid · not_found(없는 권역) · conflict(이미 쓰는 아이디).
 */
export function applyStoreJoin({ loginId, password, regionId, name, category, alley, openTime, closeTime, closedDays }) {
  return api.post('/api/v1/store-joins', { loginId, password, regionId, name, category, alley, openTime, closeTime, closedDays });
}

/** 내 가게 가입 상태(사장님, 승인 전 · 거절 포함). */
export function getMyStoreJoin() {
  return api.get('/api/v1/store-joins/mine');
}

/** 거절된 가입을 고친 가게 정보로 다시 신청. 거절 상태가 아니면 409 conflict. */
export function reapplyStoreJoin({ name, category, alley, openTime, closeTime, closedDays }) {
  return api.post('/api/v1/store-joins/mine/reapply', { name, category, alley, openTime, closeTime, closedDays });
}

/**
 * 가게 대표 메뉴 · 상품 · 서비스(C27 #508 확정 계약, 회원 · 비회원 누구나). 서버 순서 그대로.
 * price null = 가격 생략 · 0 = 0원, imageUrl null = 사진 없음(프론트 기준 경로라 src에 그대로). 메뉴 미등록은 200 + items [].
 * 비공개 · 최종 탈퇴 · 없는 가게는 404 not_found.
 * @returns {Promise<{ items: { name: string, price: number | null, imageUrl: string | null }[] }>}
 */
export function getStoreMenuItems(storeId) {
  return api.get(`/api/v1/stores/${encodeURIComponent(storeId)}/menu-items`);
}

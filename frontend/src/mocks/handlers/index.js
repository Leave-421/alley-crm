import { commonHandlers } from './common.js';
import { accountHandlers } from './account.js';
import { storeHandlers } from './store.js';
import { storeMenuHandlers } from './storeMenu.js'; // C27 가게 대표 메뉴 공개 조회(#508)
import { storeJoinHandlers } from './storeJoin.js'; // 1의 권역 조회 · 사장님 쪽 가게 가입(C5)
import { sharePolicyHandlers } from './sharePolicy.js'; // 1의 정보 공유 설정(C11)
import { visitReportHandlers } from './visitReport.js'; // 1의 방문 신고(C23) 상인회 쪽
import { reservationHandlers } from './reservation.js';
import { ownerNotificationStreamHandlers } from './ownerNotificationStream.js'; // 1의 사장님 실시간 알림(C15, SSE)
import { customerFlowHandlers } from './customerFlow.js'; // 1의 사장님 손님 흐름(C17)
import { customerHandlers } from './customer.js'; // 1의 사장님 고객 목록(C10)
import { segmentHandlers } from './segment.js'; // 1의 사장님 세그먼트 분석(C16)
import { settlementHandlers } from './settlement.js'; // 2의 상인회 월 정산(D17)
import { walletHandlers } from './wallet.js'; // 2의 가상 잔액 · 충전 · 소개 수수료 내역(D9 · D10 · D16)
import { recommendationHandlers } from './recommendation.js';
import { todayCourseHandlers } from './todayCourse.js'; // 3.7 오늘의 코스 · 3.3 코스 노출 · 클릭 기록
import { couponHandlers } from './coupon.js';
import { associationCouponHandlers } from './associationCoupon.js'; // 3.8 상인회 쿠폰 행사(E18)
import { reservationSettingsHandlers } from './reservationSettings.js'; // 2의 D5 예약 운영 설정
import { notificationHandlers } from './notification.js'; // 1의 알림함(C14)
import { guestHandlers } from './guest.js'; // 1의 비회원 예약 조회(C13)
import { analyticsHandlers } from './analytics.js'; // 1의 상인회 방문 흐름(C20)
import { storePerformanceHandlers } from './storePerformance.js'; // 1의 상인회 가게 성과 비교(C19)
import { extraMetricsHandlers } from './extraMetrics.js'; // 1의 추가 지표 · 쿠폰 지표(C21)
import { reservationStatsHandlers } from './reservationStats.js'; // 1의 사장님 예약 · 취소 분석(#394)
import { ownerClosureHandlers } from './ownerClosure.js'; // 사장님 휴업 API(C26 #490, 12-04 최종 계약 1-5)

// 목 핸들러는 CONTRACTS_API.md 절(담당)별 파일로 나눈다. 이 파일은 합치기만 한다.
// account.js = 1의 계정(C2), store.js = 1의 가게 가입 · 목록 · 위치(C5 · C6).
// recommendation.js = 3.1 다음 방문 추천, coupon.js = 3.2 쿠폰 행사 설정(둘 다 담당 E).
export const handlers = [
  ...commonHandlers,
  ...accountHandlers,
  ...storeHandlers,
  ...storeMenuHandlers,
  ...storeJoinHandlers,
  ...sharePolicyHandlers,
  ...visitReportHandlers,
  ...reservationHandlers,
  ...ownerNotificationStreamHandlers,
  ...customerFlowHandlers,
  ...customerHandlers,
  ...segmentHandlers,
  ...walletHandlers,
  ...settlementHandlers,
  ...recommendationHandlers,
  ...todayCourseHandlers,
  ...couponHandlers,
  ...associationCouponHandlers,
  ...reservationSettingsHandlers,
  ...notificationHandlers,
  ...guestHandlers,
  ...analyticsHandlers,
  ...storePerformanceHandlers,
  ...extraMetricsHandlers,
  ...reservationStatsHandlers,
  ...ownerClosureHandlers,
];

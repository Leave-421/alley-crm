import AppLayout from '@/layouts/AppLayout.jsx';
import { CUSTOMER_MENU } from '@/layouts/menus.js';
import AlleyScreen from '@/pages/customer/alley/AlleyScreen.jsx';
import CouponOfferPage from '@/pages/customer/coupon/CouponOfferPage.jsx';
import MyCouponsPage from '@/pages/customer/coupon/MyCouponsPage.jsx';
import ActivityPage from '@/pages/customer/my/ActivityPage.jsx';
import GuestReservationPage from '@/pages/customer/guest/GuestReservationPage.jsx';
import AlleyPickPage from '@/pages/customer/alleys/AlleyPickPage.jsx';
import HomePage from '@/pages/customer/home/HomePage.jsx';
import MyPage from '@/pages/customer/my/MyPage.jsx';
import PolicyPage from '@/pages/customer/policy/PolicyPage.jsx';
import ChangeReservationPage from '@/pages/customer/reserve/ChangeReservationPage.jsx';
import DelayPage from '@/pages/customer/trips/DelayPage.jsx';
import RoutePage from '@/pages/customer/trips/RoutePage.jsx';
import NextCoursePage from '@/pages/customer/reserve/NextCoursePage.jsx';
import ReservePage from '@/pages/customer/reserve/ReservePage.jsx';
import MyReservationsPage from '@/pages/customer/trips/MyReservationsPage.jsx';
import NotificationsPage from '@/pages/notifications/NotificationsPage.jsx';

// 손님 영역(/). 담당 A가 children에 화면 경로를 더하고, 자리표시를 실제 화면으로 바꾼다.
// 비회원도 둘러볼 수 있어서 영역 전체에는 가드를 걸지 않는다.
// 회원만 여는 화면(마이 등)은 그 화면 이슈에서 <RequireRole allow={[ROLES.CUSTOMER]} />로 감싼다.
// 하단 탭이 가리키는 주소는 layouts/menus.js와 같게 둔다. 머리말 제목은 handle.title(없으면 LOCORI).
export const customerRoutes = [
  {
    path: '/',
    element: <AppLayout menu={CUSTOMER_MENU} />,
    children: [
      { index: true, element: <HomePage /> }, // G-14 A24
      { path: 'alleys', handle: { title: '골목 고르기' }, element: <AlleyPickPage /> }, // G-15 A25
      { path: 'alleys/:alley/reserve', handle: { title: '예약하기' }, element: <ReservePage /> }, // G-02 A8 (가게 시트 '예약하기' → ?store=가게ID)
      // 예약 혜택(G-01 쿠폰 상세, A6 · A32): 가게 시트의 '예약 혜택'(?store=가게) · 추천 카드의 '쿠폰 보기'(?store=대상가게&base=기준가게)
      { path: 'alleys/:alley/coupon', handle: { title: '예약 혜택' }, element: <CouponOfferPage /> },
      // 다음 코스 예약(G-03): G-02 완료 화면의 '다음 코스로 예약하기' → ?store=추천가게ID&proposal=정식제안ID
      { path: 'reservations/:reservationId/next', handle: { title: '다음 코스 예약' }, element: <NextCoursePage /> }, // G-03 A10
      { path: 'reservations', handle: { title: '내 예약', headerHeading: true }, element: <MyReservationsPage /> }, // G-04 A11
      { path: 'reservations/:reservationId/change', handle: { title: '예약 변경' }, element: <ChangeReservationPage /> }, // G-05 A12
      { path: 'reservations/route', handle: { title: '길찾기', headerHeading: true }, element: <RoutePage /> }, // G-06 A18
      { path: 'reservations/:reservationId/delay', handle: { title: '늦을 것 같아요' }, element: <DelayPage /> }, // G-07 A19
      // 마이(G-10)는 비회원에게도 '로그인하고 쿠폰 받기'를 보여줘서 가드를 걸지 않는다(회원 부분은 화면이 나눈다)
      { path: 'my', handle: { title: '마이', headerHeading: true }, element: <MyPage /> }, // G-10 A14
      { path: 'my/coupons', handle: { title: '내 쿠폰', headerHeading: true }, element: <MyCouponsPage /> }, // G-10 쿠폰함 A17
      { path: 'my/activity', handle: { title: '활동 기록', headerHeading: true }, element: <ActivityPage /> }, // G-16 A26
      { path: 'policy', handle: { title: '정책 · 개인정보', headerHeading: true }, element: <PolicyPage /> }, // G-12 A16
      { path: 'notifications', handle: { title: '알림함', headerHeading: true }, element: <NotificationsPage /> }, // G-11 A15(사장님 O-10과 같은 화면)
      // 비회원 예약 조회(G-13): 로그인 화면(G-08) · G-02 완료 화면에서 진입. 알림은 같은 알림함을 비회원 모드로 연다
      { path: 'guest-reservation', handle: { title: '비회원 예약 조회' }, element: <GuestReservationPage /> }, // G-13 A13
      { path: 'guest-reservation/notifications', handle: { title: '알림함', headerHeading: true }, element: <NotificationsPage guest /> },
      { path: 'guest-reservation/:reservationId/change', handle: { title: '예약 변경' }, element: <ChangeReservationPage guest /> }, // G-13 → G-05(비회원)
      { path: 'guest-reservation/:reservationId/delay', handle: { title: '늦을 것 같아요' }, element: <DelayPage guest /> }, // G-13 · 리마인드 → G-07(비회원, #573)
    ],
  },
  // 골목(G-01, A1 · A4)은 확정 목업처럼 화면 전체를 3D 골목으로 쓰고 자체 머리말을 둔다(공통 머리말 · 하단 탭 없음)
  { path: '/alleys/:alley', element: <AlleyScreen /> },
];

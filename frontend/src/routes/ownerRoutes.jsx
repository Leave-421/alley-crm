import RequireApprovedStore from '@/auth/RequireApprovedStore.jsx';
import RequireRole from '@/auth/RequireRole.jsx';
import { ROLES } from '@/auth/roles.js';
import AppLayout from '@/layouts/AppLayout.jsx';
import { OWNER_MENU } from '@/layouts/menus.js';
import ReservationSettingsPage from '@/pages/owner/settings/ReservationSettingsPage.jsx';
import StoreInfoPage from '@/pages/owner/store/StoreInfoPage.jsx';
import PlaceholderPage from '@/pages/PlaceholderPage.jsx';
import CouponSettingsPage from '@/pages/owner/coupon/CouponSettingsPage.jsx';
import CustomerCardPage from '@/pages/owner/customers/CustomerCardPage.jsx';
import CustomersPage from '@/pages/owner/customers/CustomersPage.jsx';
import SegmentsPage from '@/pages/owner/customers/SegmentsPage.jsx';
import ReservationStatsPage from '@/pages/owner/customers/ReservationStatsPage.jsx';
import OwnerReportsPage from '@/pages/owner/reports/OwnerReportsPage.jsx';
import OwnerReservationsPage from '@/pages/owner/reservations/OwnerReservationsPage.jsx';
import OwnerReservationDetailPage from '@/pages/owner/reservation-detail/OwnerReservationDetailPage.jsx';
import SettlementPage from '@/pages/owner/settlement/SettlementPage.jsx';
import StoreWithdrawalPage from '@/pages/owner/withdrawal/StoreWithdrawalPage.jsx';
import NotificationsPage from '@/pages/notifications/NotificationsPage.jsx';
import CustomerFlowPage from '@/pages/owner/flow/CustomerFlowPage.jsx';
import ReferralFeesPage from '@/pages/owner/fees/ReferralFeesPage.jsx';

// 사장님 영역(/owner). 담당 B가 children에 화면 경로를 더하고, 자리표시를 실제 화면으로 바꾼다.
// A가 만드는 화면(알림함 O-10, 손님 흐름 O-07)은 A가 그 줄의 element만 바꾼다.
// 하단 탭이 가리키는 주소는 layouts/menus.js와 같게 둔다.
export const ownerRoutes = [
  {
    path: '/owner',
    element: <RequireRole allow={[ROLES.OWNER]} />,
    children: [
      {
        // 승인 전 · 거절 가게의 사장님은 가게 가입 상태(O-11)로 보낸다(B5, FR-AUTH-04)
        element: (
          <RequireApprovedStore>
            <AppLayout menu={OWNER_MENU} />
          </RequireApprovedStore>
        ),
        children: [
          { index: true, handle: { title: '예약 관리' }, element: <OwnerReservationsPage /> }, // O-01 B6
          // O-13 예약 상세(A27). O-01 예약 카드의 '상세 보기'에서 진입
          { path: 'reservations/:reservationId', handle: { title: '예약 상세', headerHeading: true }, element: <OwnerReservationDetailPage /> },
          { path: 'customers/:customerId', handle: { title: '고객 카드' }, element: <CustomerCardPage /> }, // O-05 B12, 진입은 O-04
          { path: 'customers', handle: { title: '고객 목록' }, element: <CustomersPage /> }, // O-04 B11
          { path: 'customers/segments', handle: { title: '세그먼트 분석' }, element: <SegmentsPage /> }, // O-06 B13(O-04와 같은 화면의 탭)
          { path: 'customers/reservation-stats', handle: { title: '예약 · 취소 분석' }, element: <ReservationStatsPage /> }, // O-14 B25(같은 화면의 탭)
          { path: 'flow', element: <CustomerFlowPage /> }, // O-07 A22
          { path: 'settlement', handle: { title: '소개 · 정산' }, element: <SettlementPage /> }, // O-08 B14
          // O-15 건별 수수료 내역(A29). O-08 '건별 수수료 내역'의 진입 주소. A가 element만 바꾼다
          { path: 'settlement/fees', handle: { title: '건별 수수료 내역', headerHeading: true }, element: <ReferralFeesPage /> }, // O-15 A29
          { path: 'coupons', handle: { title: '쿠폰 설정' }, element: <CouponSettingsPage /> }, // O-09 B15
          { path: 'settings', handle: { title: '가게 · 예약 설정' }, element: <ReservationSettingsPage /> }, // O-03 B10, 진입은 O-01 '예약 운영 설정'
          { path: 'store', handle: { title: '가게 정보' }, element: <StoreInfoPage /> }, // O-12 B24, 진입은 O-01 · O-03 '가게 정보'
          // B29 신고 확인 · 금액 정정 · 늦은 방문 처리(O-10 · O-13 요소, 위치는 임시로 B가 정함). '예약' 탭 안, O-01에서 진입
          { path: 'reports', handle: { title: '신고 확인' }, element: <OwnerReportsPage /> },
          { path: 'settlement/withdrawal', handle: { title: '가게 탈퇴 신청' }, element: <StoreWithdrawalPage /> }, // O-16 B21, 진입은 O-08 '가게 탈퇴 신청'
          { path: 'notifications', handle: { title: '알림함', headerHeading: true }, element: <NotificationsPage /> }, // O-10 A15(손님 G-11과 같은 화면)
        ],
      },
    ],
  },
];

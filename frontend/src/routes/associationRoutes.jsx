import RequireRole from '@/auth/RequireRole.jsx';
import { ROLES } from '@/auth/roles.js';
import AppLayout from '@/layouts/AppLayout.jsx';
import { ASSOCIATION_MENU } from '@/layouts/menus.js';
import AssociationCouponsPage from '@/pages/association/coupons/AssociationCouponsPage.jsx';
import DashboardPage from '@/pages/association/dashboard/DashboardPage.jsx';
import DesktopDashboardPage from '@/pages/association/desktop/DesktopDashboardPage.jsx';
import VisitFlowPage from '@/pages/association/flow/VisitFlowPage.jsx';
import FundLedgerPage from '@/pages/association/fund/FundLedgerPage.jsx';
import FundSettlementPage from '@/pages/association/settlement/FundSettlementPage.jsx';
import StorePerformancePage from '@/pages/association/performance/StorePerformancePage.jsx';
import VisitReportsPage from '@/pages/association/reports/VisitReportsPage.jsx';
import StoreManagementPage from '@/pages/association/stores/StoreManagementPage.jsx';
import SharePolicyPage from '@/pages/association/stores/SharePolicyPage.jsx';
import StoreWithdrawalsPage from '@/pages/association/stores/StoreWithdrawalsPage.jsx';

// 상인회 영역(/association). 담당 B가 children에 화면 경로를 더하고, 자리표시를 실제 화면으로 바꾼다.
// A가 만드는 화면(방문 흐름 A-03)은 A가 그 줄의 element만 바꾼다.
// 하단 탭이 가리키는 주소는 layouts/menus.js와 같게 둔다.
export const associationRoutes = [
  {
    path: '/association',
    element: <RequireRole allow={[ROLES.ASSOCIATION]} />,
    children: [
      // A-06 데스크톱 대시보드(B23). 1440px 한 화면이라 하단 탭 레이아웃(최대 폭 1120px) 밖에 둔다. 진입은 A-01(배치는 B가 정함)
      { path: 'desktop', element: <DesktopDashboardPage /> },
      {
        element: <AppLayout menu={ASSOCIATION_MENU} />,
        children: [
          { index: true, handle: { title: '대시보드' }, element: <DashboardPage /> }, // A-01 B16
          { path: 'stores', handle: { title: '가게 성과 비교' }, element: <StorePerformancePage /> }, // A-02 B17 ('가게 관리' A-05는 이 탭 안)
          { path: 'stores/manage', handle: { title: '가게 관리' }, element: <StoreManagementPage /> }, // A-05 B19
          { path: 'flow', element: <VisitFlowPage /> }, // A-03 A21
          { path: 'settlement', handle: { title: '공동 기금 · 정산' }, element: <FundSettlementPage /> }, // A-04 B18
          // A-07 공동 기금 적립 내역(A28). A-04 '공동 기금 적립 내역'의 진입 주소. A가 element만 바꾼다
          // A-10 상인회 쿠폰 관리(B27, 번호 임시). 기금이 부담해서 '정산' 탭 안, A-04에서 진입(배치는 B가 정함, 11-25 (5))
          { path: 'settlement/coupons', handle: { title: '상인회 쿠폰' }, element: <AssociationCouponsPage /> },
          // A-11 신고 처리(B28, 번호 임시). 처리 안 된 신고가 있으면 정산을 확정할 수 없어 '정산' 탭 안, A-04에서 진입(배치는 B가 정함)
          { path: 'settlement/reports', handle: { title: '신고 처리' }, element: <VisitReportsPage /> },
          { path: 'settlement/fund', handle: { title: '공동 기금 적립 내역', headerHeading: true }, element: <FundLedgerPage /> }, // A-07 A28
          // A-08 정보 공유 설정 · A-09 탈퇴 처리(B21). A-05 가게 관리에서 진입('가게 성과' 탭 안)
          { path: 'stores/manage/share', handle: { title: '정보 공유 설정' }, element: <SharePolicyPage /> },
          { path: 'stores/manage/withdrawals', handle: { title: '탈퇴 처리' }, element: <StoreWithdrawalsPage /> },
        ],
      },
    ],
  },
];

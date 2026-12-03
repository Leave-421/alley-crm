// 하단 탭과 위쪽 머리말. 탭 구성은 07-screens 「메뉴 (하단 탭)」(11-24 (4) 확정), 아이콘은 확정 목업을 따른다.
// end: true면 하위 주소에서는 켜지지 않는다(영역 첫 화면 탭). also: 그래도 같이 켜질 하위 주소(그 탭 안의 화면).
// defaultTitle: 화면이 route handle.title을 주지 않을 때 머리말 제목. areaChip: 제목 옆 역할 표시.
// sidebar: 넓은 화면(1024px~)의 왼쪽 메뉴. 묶음(label · icon) 아래 그 묶음의 화면을 모두 늘어놓는다 — 하단 탭 안에 숨어 있던 하위 화면을
// 한곳에서 바로 고른다. 폰은 하단 탭을 그대로 쓴다(넓은 화면에서 하단 탭 대신 사이드바를 쓰는 것은 11-24 (7) 결정을 바꾼 것, #이슈 참고).

export const CUSTOMER_MENU = Object.freeze({
  defaultTitle: 'LOCORI',
  areaChip: null,
  notificationsTo: '/notifications', // G-11 알림함(A)
  tabs: [
    { to: '/', label: '홈', icon: 'home', end: true }, // G-14
    { to: '/reservations', label: '내 예약', icon: 'calendar' }, // G-04
    { to: '/my', label: '마이', icon: 'person' }, // G-10 (내 쿠폰 · 알림함 · 활동 기록 · 정책 · 역할 전환은 마이 안)
  ],
  // 넓은 화면(1024px~)은 가로로 3칸뿐인 하단 탭이 휑해 보여서 왼쪽 사이드바로 바꾼다. 마이 안의 화면도 한곳에 늘어놓는다
  sidebar: [
    { label: '홈', icon: 'home', items: [{ to: '/', label: '홈', end: true }] },
    { label: '골목 고르기', icon: 'flow', items: [{ to: '/alleys', label: '골목 고르기', end: true }] }, // G-15
    { label: '내 예약', icon: 'calendar', items: [{ to: '/reservations', label: '내 예약' }] },
    {
      label: '마이',
      icon: 'person',
      items: [
        { to: '/my', label: '마이', end: true },
        { to: '/my/coupons', label: '내 쿠폰' },
        { to: '/my/activity', label: '활동 기록' },
        { to: '/policy', label: '정책 · 개인정보' },
      ],
    },
  ],
});

export const OWNER_MENU = Object.freeze({
  defaultTitle: 'LOCORI', // 목업은 가게 이름. 가게 정보를 읽는 화면 이슈에서 handle.title 대신 바꾼다
  areaChip: '사장님',
  notificationsTo: '/owner/notifications', // O-10 알림함(A)
  tabs: [
    { to: '/owner', label: '예약', icon: 'calendar', end: true, also: ['/owner/reservations', '/owner/settings', '/owner/store', '/owner/reports'] }, // O-01 (예약 상세 O-13 · 운영 설정 O-03 · 변경 요청 O-02 · 가게 정보 O-12 · 신고 확인은 예약 안)
    { to: '/owner/customers', label: '고객', icon: 'people' }, // O-04 · O-06
    { to: '/owner/flow', label: '손님 흐름', icon: 'flow' }, // O-07(A)
    { to: '/owner/settlement', label: '소개·정산', icon: 'money' }, // O-08
    { to: '/owner/coupons', label: '쿠폰', icon: 'gift' }, // O-09
  ],
  sidebar: [
    {
      label: '예약',
      icon: 'calendar',
      items: [
        { to: '/owner', label: '오늘 예약', end: true, also: ['/owner/reservations'] }, // O-01 · O-13
        { to: '/owner/reports', label: '신고 확인' },
        { to: '/owner/settings', label: '예약 운영 설정' }, // O-03
        { to: '/owner/store', label: '가게 정보' }, // O-12
      ],
    },
    {
      label: '고객',
      icon: 'people',
      items: [
        { to: '/owner/customers', label: '고객 목록', end: true }, // O-04
        { to: '/owner/customers/segments', label: '세그먼트 분석' }, // O-06
        { to: '/owner/customers/reservation-stats', label: '예약 · 취소 분석' }, // O-14
      ],
    },
    { label: '손님 흐름', icon: 'flow', items: [{ to: '/owner/flow', label: '손님 흐름' }] }, // O-07
    {
      label: '소개 · 정산',
      icon: 'money',
      items: [
        { to: '/owner/settlement', label: '정산 · 잔액', end: true }, // O-08
        { to: '/owner/settlement/fees', label: '건별 수수료 내역' }, // O-15
        { to: '/owner/settlement/withdrawal', label: '가게 탈퇴 신청' }, // O-16
      ],
    },
    { label: '쿠폰', icon: 'gift', items: [{ to: '/owner/coupons', label: '쿠폰 설정' }] }, // O-09
  ],
});

export const ASSOCIATION_MENU = Object.freeze({
  defaultTitle: 'LOCORI', // 목업은 '대학가 상인회'(권역 이름). 상인회 정보를 읽는 화면 이슈에서 바꾼다
  areaChip: '상인회',
  notificationsTo: null, // 상인회 알림함은 07-screens에 없다(목업의 종은 정산으로 이어짐)
  tabs: [
    { to: '/association', label: '대시보드', icon: 'chart', end: true }, // A-01
    { to: '/association/stores', label: '가게 성과', icon: 'store' }, // A-02 (가게 관리 A-05는 가게 성과 안)
    { to: '/association/flow', label: '방문 흐름', icon: 'flow' }, // A-03(A)
    { to: '/association/settlement', label: '정산', icon: 'money' }, // A-04
  ],
  sidebar: [
    {
      label: '대시보드',
      icon: 'chart',
      items: [
        { to: '/association', label: '대시보드', end: true }, // A-01
        { to: '/association/desktop', label: '한눈에 보기(데스크톱)' }, // A-06
      ],
    },
    {
      label: '가게',
      icon: 'store',
      items: [
        { to: '/association/stores', label: '가게 성과 비교', end: true }, // A-02
        { to: '/association/stores/manage', label: '가게 관리', end: true }, // A-05
        { to: '/association/stores/manage/share', label: '정보 공유 설정' },
        { to: '/association/stores/manage/withdrawals', label: '탈퇴 처리' },
      ],
    },
    { label: '방문 흐름', icon: 'flow', items: [{ to: '/association/flow', label: '방문 흐름' }] }, // A-03
    {
      label: '정산 · 운영',
      icon: 'money',
      items: [
        { to: '/association/settlement', label: '공동 기금 · 정산', end: true }, // A-04
        { to: '/association/settlement/fund', label: '공동 기금 적립 내역' }, // A-07
        { to: '/association/settlement/coupons', label: '상인회 쿠폰' },
        { to: '/association/settlement/reports', label: '신고 처리' },
      ],
    },
  ],
});

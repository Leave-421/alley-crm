import { http, HttpResponse } from 'msw/http';
import { errorResponse, rejectAnonymous, rejectInvalidCsrf } from '../responses.js';
import { getMockAccount } from '../session.js';

// CONTRACTS_API.md 「1」 알림(C14)의 목. 받는 쪽은 로그인 계정의 역할로 정한다(회원 · 사장님 · 상인회).
// 계약이 main에 머지된 엔드포인트만 더한다. 상태 변경 API는 rejectInvalidCsrf로 CSRF를 먼저 검사한다.
// 읽음 상태는 메모리에만 있어서 새로고침하면 처음으로 돌아간다.

const minutesAgo = (minutes) => new Date(Date.now() - minutes * 60_000).toISOString();
const at = (minutesFromNow) => new Date(Date.now() + minutesFromNow * 60_000).toISOString();

// 역할별 목 알림(최근 것부터). payload에는 ID와 화면에 쓰는 값만 넣는다(손님 이름 · 전화번호 · 보낸 가게 없음, FR-CUS-05)
const NOTIFICATIONS = {
  customer: [
    // 시연 회원(계정 '1')의 곧 시작하는 확정 예약(reservation.js 시드 m-1-21) — 누르면 G-07이 그 예약으로 열린다
    { id: 'n-c1', type: 'reminder', payload: { reservationId: 'm-1-21' }, readAt: null, createdAt: minutesAgo(3) },
    { id: 'n-c2', type: 'coupon_status', payload: { couponId: 'cp-11', status: 'expired' }, readAt: null, createdAt: minutesAgo(80) },
    { id: 'n-c3', type: 'reservation_confirmed', payload: { reservationId: 'r-201' }, readAt: minutesAgo(70), createdAt: minutesAgo(95) },
    { id: 'n-c4', type: 'reservation_rejected', payload: { reservationId: 'r-198', nextCourseReservationIds: ['r-199'] }, readAt: null, createdAt: minutesAgo(60 * 20) },
    { id: 'n-c11', type: 'association_coupon_opened', payload: { associationCouponEventId: '2' }, readAt: null, createdAt: minutesAgo(30) },
    { id: 'n-c12', type: 'association_coupon_opened', payload: { associationCouponEventId: '1' }, readAt: minutesAgo(60 * 24 * 20), createdAt: minutesAgo(60 * 24 * 29) },
    // C24: 신고 판정 · 조치 완료. 예약은 시연 회원(계정 '1')의 자동 취소 예약 시드(reservation.js m-1-32, visitReport.js 인정 신고)
    { id: 'n-c13', type: 'visit_report_updated', payload: { visitReportId: 'mr-seed-1', reservationId: 'm-1-32', status: 'action_pending', result: 'valid' }, readAt: null, createdAt: minutesAgo(60 * 24) },
    { id: 'n-c10', type: 'visit_amount_recorded', payload: { reservationId: 'r-150', storeId: '7', storeName: '느린 오후', visitedAt: minutesAgo(60 * 5), visitAmount: 32000, couponDiscount: 3000, amountAfterDiscount: 29000 }, readAt: null, createdAt: minutesAgo(60 * 5) },
    { id: 'n-c9', type: 'next_store_recommended', payload: { reservationId: 'm-1-20', baseStoreId: '11' }, readAt: minutesAgo(60 * 22), createdAt: minutesAgo(60 * 24) },
    { id: 'n-c5', type: 'change_approved', payload: { reservationId: 'r-190' }, readAt: minutesAgo(60 * 30), createdAt: minutesAgo(60 * 50) },
    { id: 'n-c6', type: 'change_rejected', payload: { reservationId: 'r-188' }, readAt: minutesAgo(60 * 60), createdAt: minutesAgo(60 * 70) },
    // #587: 휴업 취소(cancelDetail 'closure') · 사장님 취소(cancelDetail null) — 가게 측 취소 payload(CONTRACTS_API 알림 표)
    { id: 'n-c14', type: 'reservation_canceled', payload: { reservationId: 'r-182', cancelNote: null, nextCourseReservationIds: [], cancelDetail: 'closure', storeId: '7', storeName: '느린 오후' }, readAt: null, createdAt: minutesAgo(60 * 3) },
    { id: 'n-c15', type: 'reservation_canceled', payload: { reservationId: 'r-181', cancelNote: '재료 소진', nextCourseReservationIds: [], cancelDetail: null, storeId: '7', storeName: '느린 오후' }, readAt: minutesAgo(60 * 70), createdAt: minutesAgo(60 * 80) },
    { id: 'n-c7', type: 'reservation_canceled', payload: { reservationId: 'r-180' }, readAt: minutesAgo(60 * 90), createdAt: minutesAgo(60 * 96) },
    { id: 'n-c8', type: 'coupon_status', payload: { couponId: 'cp-09', status: 'used' }, readAt: minutesAgo(60 * 100), createdAt: minutesAgo(60 * 120) },
  ],
  owner: [
    { id: 'n-o1', type: 'delay_reported', payload: { reservationId: 'r-301', startAt: at(30), expectedArrivalAt: at(40) }, readAt: null, createdAt: minutesAgo(1) },
    { id: 'n-o2', type: 'reservation_changed', payload: { reservationId: 'r-302' }, readAt: null, createdAt: minutesAgo(50) },
    { id: 'n-o3', type: 'reservation_booked', payload: { reservationId: 'r-303' }, readAt: minutesAgo(30), createdAt: minutesAgo(120) },
    { id: 'n-o4', type: 'reservation_canceled', payload: { reservationId: 'r-295' }, readAt: minutesAgo(60 * 20), createdAt: minutesAgo(60 * 26) },
  ],
  association: [],
  // 비회원 제한 세션(C13): 그 전화번호 비회원 예약들의 알림. 쿠폰 알림은 없다(FR-NTF-03)
  guest: [
    { id: 'n-g0', type: 'reminder', payload: { reservationId: 'g-1' }, readAt: null, createdAt: minutesAgo(5) }, // 리마인드 → 비회원 지연 입력(#573)
    { id: 'n-g1', type: 'reservation_confirmed', payload: { reservationId: 'g-1' }, readAt: null, createdAt: minutesAgo(40) },
    { id: 'n-g3', type: 'reservation_canceled', payload: { reservationId: 'g-2', cancelNote: null, nextCourseReservationIds: [], cancelDetail: 'closure', storeId: '12', storeName: '숯불 한 상' }, readAt: null, createdAt: minutesAgo(60 * 2) }, // #587 휴업 취소(비회원)
    { id: 'n-g2', type: 'next_store_recommended', payload: { reservationId: 'g-2', baseStoreId: '12' }, readAt: minutesAgo(60 * 20), createdAt: minutesAgo(60 * 22) },
  ],
};

const listFor = (role) => NOTIFICATIONS[role] ?? [];

export const notificationHandlers = [
  // GET /api/v1/notifications (C14) — 로그인한 계정, 최근 것부터, 공통 페이지 + unreadCount
  http.get('/api/v1/notifications', ({ request }) => {
    const blocked = rejectAnonymous();
    if (blocked) return blocked;
    const params = new URL(request.url).searchParams;
    const page = Number(params.get('page') ?? 0);
    const size = Number(params.get('size') ?? 20);
    if (!Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100) {
      return errorResponse(400, 'invalid', '조회 조건을 확인해 주세요.');
    }
    const all = listFor(getMockAccount().role);
    return HttpResponse.json({
      items: all.slice(page * size, (page + 1) * size),
      page,
      size,
      totalElements: all.length,
      totalPages: Math.ceil(all.length / size),
      unreadCount: all.filter((item) => !item.readAt).length,
    });
  }),

  // POST /api/v1/notifications/{id}/read (C14) — 내 알림만, 이미 읽었으면 처음 읽은 시각 유지
  http.post('/api/v1/notifications/:notificationId/read', (info) => {
    const blocked = rejectInvalidCsrf(info) ?? rejectAnonymous();
    if (blocked) return blocked;
    const found = listFor(getMockAccount().role).find((item) => item.id === info.params.notificationId);
    if (!found) return errorResponse(404, 'not_found', '알림을 찾을 수 없어요.');
    found.readAt ??= new Date().toISOString();
    return new HttpResponse(null, { status: 204 });
  }),
];

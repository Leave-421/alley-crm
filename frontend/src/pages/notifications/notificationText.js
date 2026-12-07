// 알림 종류(CONTRACTS.md 「3」 notification.type) → 화면 문구 · 배지 · 이동할 곳. 문구는 프론트가 정한다(C14).
// payload에는 ID와 몇 가지 값만 있고 가게 이름 · 손님 이름은 없다(FR-CUS-05) — 문구도 그 안에서 만든다.

const TIME = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const hhmm = (iso) => (iso ? TIME.format(new Date(iso)) : '');

/** 배지 색(목업): 기본 · 쿠폰 · 안내 */
export const BADGE_TONES = Object.freeze({ DEFAULT: 'default', COUPON: 'coupon', INFO: 'info' });

const won = (amount) => `${(amount ?? 0).toLocaleString('ko-KR')}원`;

/**
 * 방문 금액 알림(D21, 회원만): 가게 · 방문 일시 · 결제 금액 · 쿠폰 할인 · 할인 후 금액. 수수료는 없다(FR-STL-07).
 * 누르면 내 예약(G-04)에서 '금액이 달라요'로 신고할 수 있다(FR-STL-08).
 */
function visitAmountText(payload) {
  const store = payload?.storeName ? `${payload.storeName} ` : '';
  const when = payload?.visitedAt ? `${DATE.format(new Date(payload.visitedAt))} ${hhmm(payload.visitedAt)} 방문 · ` : '';
  const discount = payload?.couponDiscount ? ` − 쿠폰 할인 ${won(payload.couponDiscount)} = ${won(payload.amountAfterDiscount)}` : '';
  return {
    badge: '방문 금액',
    title: `${store}방문 금액이 기록됐어요.`,
    caption: `${when}결제 ${won(payload?.visitAmount)}${discount}. 금액이 다르면 내 예약에서 '금액이 달라요'로 알려 주세요.`,
    to: '/reservations',
  };
}

/** 손님(회원 · 비회원) 알림 — G-11 */
function customerText(type, payload, stores) {
  switch (type) {
    case 'reservation_confirmed':
      return { badge: '확정', title: '예약이 확정됐어요.', to: '/reservations' };
    case 'change_approved':
      return { badge: '변경', title: '예약 변경 요청이 승인됐어요.', to: '/reservations' };
    case 'change_rejected':
      return { badge: '변경', title: '예약 변경 요청이 거절됐어요.', caption: '원래 예약은 그대로예요.', to: '/reservations' };
    case 'reservation_rejected': {
      // 기준 가게 예약이 거절돼도 다음 코스 예약은 그대로다(FR-RSV-12, FR-NTF-03 #2)
      const kept = payload?.nextCourseReservationIds?.length ?? 0;
      return {
        badge: '거절',
        title: '가게가 예약을 받지 못했어요.',
        // 가게 거절은 예약금 100% 환불(CONTRACTS_API 환불 표) — 손님이 먼저 걱정하는 것을 먼저 말한다
        caption: `예약금을 냈다면 모두 돌려드렸어요.${kept > 0 ? ` 이 예약에 이어 잡은 다음 코스 예약 ${kept}건은 그대로예요.` : ''}`,
        to: '/reservations',
      };
    }
    case 'reservation_canceled': {
      const focusTo = payload?.reservationId ? `/reservations?focus=${encodeURIComponent(payload.reservationId)}` : '/reservations';
      // 가게 측 취소(store_rejected: 사장님 확정 취소 · 휴업 중 자동 취소)는 payload에 cancelNote · nextCourseReservationIds가 온다
      // (CONTRACTS_API 「reservation_canceled」, D28 #460). 미방문 자동 취소는 reservationId만 온다.
      // #586부터 cancelDetail('closure' = 휴업 취소, 그 밖 null) · storeId · storeName이 더 온다. 그 전 알림에는 없으니 없으면 기존 문구
      const storeSide = payload != null && ('cancelNote' in payload || 'cancelDetail' in payload || Array.isArray(payload.nextCourseReservationIds));
      if (storeSide) {
        const note = typeof payload.cancelNote === 'string' && payload.cancelNote.trim() ? payload.cancelNote.trim() : null;
        const kept = payload.nextCourseReservationIds?.length ?? 0;
        const storeName = typeof payload.storeName === 'string' && payload.storeName.trim() ? payload.storeName.trim() : null;
        const keptText = kept > 0 ? ` 이 예약에 이어 잡은 다음 코스 예약 ${kept}건은 그대로예요.` : '';
        if (payload.cancelDetail === 'closure') {
          // 휴업 취소는 사장님이 적은 사유가 없다 — 휴업이라는 사실과 환불을 먼저 말한다
          const caption = `예약금을 냈다면 모두 돌려드렸어요.${keptText}`;
          return { badge: '취소', title: `${storeName ?? '가게'} 휴업으로 예약이 취소됐어요.`, caption, guestCaption: caption, to: focusTo };
        }
        // 가게 측 취소는 예약금 100% 환불이고 방문 신고 대상이 아니다 — 사장님이 적은 사유를 먼저 보여 준다
        const caption = `${note ? `취소 사유: ${note}. ` : ''}예약금을 냈다면 모두 돌려드렸어요.${keptText}`;
        return { badge: '취소', title: `${storeName ?? '가게'} 사정으로 예약이 취소됐어요.`, caption, guestCaption: caption, to: focusTo };
      }
      // 미방문 자동 취소: 방문했는데 처리되지 않았다면 내 예약(G-04)의 그 예약에서 미처리 신고를 할 수 있다(C24) — 다음에 할 일을 알려 준다
      return {
        badge: '취소',
        title: '예약이 자동으로 취소됐어요.',
        caption: '방문 처리가 되지 않은 예약이에요. 방문했다면 내 예약에서 신고할 수 있어요.',
        guestCaption: '방문 처리가 되지 않은 예약이에요.', // 비회원은 신고할 수 없다(회원만, FR-STL-08)
        to: focusTo,
      };
    }
    case 'reminder':
      // 리마인드 → G-07 늦을 것 같아요(화면 명세 G-11 이동)
      return {
        badge: '리마인드',
        title: '30분 안에 방문할 예약이 있어요.',
        caption: '늦을 것 같으면 눌러서 가게에 알려 주세요.',
        to: payload?.reservationId ? `/reservations/${encodeURIComponent(payload.reservationId)}/delay` : '/reservations',
        // 비회원 알림함은 비회원 지연 화면으로(#573)
        guestTo: payload?.reservationId ? `/guest-reservation/${encodeURIComponent(payload.reservationId)}/delay` : undefined,
      };
    case 'next_store_recommended':
    {
      // 기준 가게를 띄운 골목으로. 기준 예약을 붙여 그 가게 시트가 정식 코스 제안을 연다(FR-CRS-02 #3, #425). 가게 목록을 아직 못 받았으면 골목 목록
      const focus = storeFocusLink(stores, payload?.baseStoreId);
      const reservation = payload?.reservationId ? `&reservation=${encodeURIComponent(payload.reservationId)}` : '';
      return { badge: '추천', title: '다음에 들르기 좋은 가게를 추천해요.', to: focus ? `${focus}${reservation}` : '/alleys' };
    }
    case 'coupon_status':
      return payload?.status === 'used'
        ? { badge: '쿠폰', tone: BADGE_TONES.COUPON, title: '쿠폰을 사용했어요.', to: '/my/coupons' }
        : { badge: '쿠폰', tone: BADGE_TONES.COUPON, title: '쿠폰 사용 기간이 끝났어요.', to: '/my/coupons' };
    case 'association_coupon_opened':
      // 알림함이 이 알림 안에 행사 카드 · 선착순 받기를 붙인다(AssociationCouponOffer)
      return { badge: '상인회 쿠폰', tone: BADGE_TONES.COUPON, title: '상인회 쿠폰 행사가 열렸어요.', caption: '선착순이에요. 다 나가면 마감돼요.', to: null };
    case 'visit_amount_recorded':
      return visitAmountText(payload);
    case 'visit_report_updated': {
      // C24: 판정 · 조치 완료 때. 누르면 내 예약(G-04)의 그 예약으로
      let title = '신고 처리 상태가 바뀌었어요.';
      if (payload?.status === 'action_pending') title = '신고가 인정됐어요. 반영을 기다리고 있어요.';
      else if (payload?.status === 'done' && payload?.result === 'valid') title = '신고가 인정돼 반영됐어요.';
      else if (payload?.status === 'done' && payload?.result === 'invalid') title = '신고를 확인했어요. 기록과 같았어요.';
      return {
        badge: '신고',
        title,
        caption: '내 예약에서 처리 상태를 볼 수 있어요.',
        to: payload?.reservationId ? `/reservations?focus=${encodeURIComponent(payload.reservationId)}` : '/reservations',
      };
    }
    default:
      return null;
  }
}

/** 사장님 알림 — O-10 */
function ownerText(type, payload) {
  // D28(#460): 새 예약 · 변경은 바로 확정된 뒤 알림이 온다. 누르면 그 예약 상세(O-13)로
  const detail = payload?.reservationId ? `/owner/reservations/${encodeURIComponent(payload.reservationId)}` : '/owner';
  switch (type) {
    case 'reservation_booked':
      return { badge: '새 예약', title: '새 예약이 들어왔어요(바로 확정).', to: detail };
    case 'reservation_changed':
      return { badge: '예약 변경', title: '손님이 예약을 바꿨어요(바로 반영).', to: detail };
    // D28 전에 쌓인 옛 알림
    case 'reservation_requested':
      return { badge: '새 예약', title: '새 예약이 들어왔어요.', to: '/owner' };
    case 'change_requested':
      return { badge: '예약 변경', title: '예약 변경이 들어왔어요.', to: '/owner' };
    case 'reservation_canceled':
      return { badge: '취소', title: '손님이 예약을 취소했어요.', to: '/owner' };
    case 'delay_reported':
      return {
        badge: '지연 안내',
        tone: BADGE_TONES.INFO,
        title: `${hhmm(payload?.startAt)} 예약 손님이 늦는다고 알렸어요 · 예상 도착 ${hhmm(payload?.expectedArrivalAt)}`,
        caption: '예약 시간은 그대로예요.',
        to: '/owner',
      };
    case 'store_join_result':
      return { badge: '가입', title: payload?.joinStatus === 'approved' ? '가게 가입이 승인됐어요.' : '가게 가입 결과가 나왔어요.', to: '/owner' };
    case 'visit_report_check_requested':
      return { badge: '신고 확인', tone: BADGE_TONES.INFO, title: '상인회가 방문 신고 확인을 요청했어요.', to: '/owner' };
    default:
      return null;
  }
}

/** 알림 한 건의 화면 문구. 모르는 종류는 일반 문구로 보여준다(새 종류가 추가돼도 목록이 깨지지 않게) */
/** 가게 ID → 그 가게를 띄운 골목 화면. 목록에 없으면 null */
function storeFocusLink(stores, storeId) {
  const store = storeId ? stores?.find((item) => item.id === storeId) : null;
  return store ? `/alleys/${store.alley}?focus=${encodeURIComponent(store.id)}` : null;
}

/** stores: 가게 목록(useStores) — 추천 알림이 기준 가게의 골목을 찾는 데 쓴다 */
export function describeNotification(notification, role, stores = []) {
  const text = role === 'owner' ? ownerText(notification.type, notification.payload) : customerText(notification.type, notification.payload, stores);
  return { tone: BADGE_TONES.DEFAULT, caption: null, to: null, ...(text ?? { badge: '알림', title: '새 알림이 있어요.' }) };
}

const DATE = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric' });
const DAY_KEY = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' });

/** 목업처럼 '방금' · '오늘 17:40' · '어제 21:10' · '11월 24일' */
export function formatNotificationTime(iso, nowMs = Date.now()) {
  const ms = Date.parse(iso);
  if (nowMs - ms < 60_000) return '방금';
  const day = DAY_KEY.format(ms);
  if (day === DAY_KEY.format(nowMs)) return `오늘 ${hhmm(iso)}`;
  if (day === DAY_KEY.format(nowMs - 86_400_000)) return `어제 ${hhmm(iso)}`;
  return DATE.format(ms);
}

import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { recordStoreClick } from '@/api/browsing.js';
import { couponBenefitText, getCouponOffer } from '@/api/coupons.js';
import { RECOMMENDATION_BADGE_LABELS } from '@/api/recommendations.js';
import { ApiError } from '@/api/client.js';
import { getGuestReservations } from '@/api/guest.js';
import { getMyReservations } from '@/api/reservations.js';
import ClosureNotice from '@/components/ClosureNotice/ClosureNotice.jsx';
import { reserveBlockedReason, storeStatusTag } from '@/components/ClosureNotice/closureNotice.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { loadServerNowMs } from '@/auth/useServerNow.js';
import { groupRecommendationCards, nextCourseLink } from '@/pages/customer/reserve/recommendationCards.js';
import { formatSlotTime } from '@/pages/customer/reserve/reserveTime.js';
import { ALLEY_LABELS, CATEGORY_LABELS, formatClosedDays, formatHours } from './storeCatalog.js';
import { buildingMetrics } from './alleyIllustrations.js';
import BuildingFace from './BuildingFace.jsx';
import SheetSlotPicker from './SheetSlotPicker.jsx';
import StoreMenuSection from './StoreMenuSection.jsx';
import { useStoreMenuItems } from './useStoreMenuItems.js';
import styles from './StoreSheet.module.css';

const ctaDate = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'numeric', day: 'numeric', weekday: 'short' });

const SHEET_HEIGHT = 600;
const PEEK = 336; // 접힘: 이름 · 다음 코스 타일 · 예약하기까지 보이게
// 가게 시트 3단(FR-MAP-06): 접힘(이름 · 다음 코스 · 예약하기) · 중간(가게 정보까지) · 전체. 값은 시트 위쪽의 내려간 정도
const SHEET_STOPS = Object.freeze({ full: 0, half: 200, peek: PEEK });
// 손잡이를 누르면 접힘 → 중간 → 전체 → 접힘
const NEXT_STOP = Object.freeze({ peek: 'half', half: 'full', full: 'peek' });
const SHEET_TOGGLE_LABELS = Object.freeze({ peek: '가게 정보 펼치기', half: '가게 정보 전체 보기', full: '가게 정보 접기' });
const RANKS = [1, 2, 3];
const TAB_WIDTH = 236; // 접힌 탭의 최대 폭(CSS .panelTab과 맞춘다)

/**
 * 가게 확대 시트(A4, #11). 확정 목업 GuestAlley*.dc.html의 아래 시트(손잡이 · 접힘/펼침 · 끌어내리면 닫힘)를
 * 그대로 옮겼다. 값은 목업 좌표계라, 끈 거리는 화면 배율(scale)로 나눠 목업 px로 바꾼다.
 *
 * 목업에 있지만 계약(Store) · 시드에 아직 필드가 없는 것 — 한 줄 태그 · 소개 · 대표 메뉴 · 편의 정보 · 가격대 —
 * 은 지어내지 않고 뺐다(B24에서 필드가 생기면 더한다). 목업의 '도보 N분'은 거리를 응답에 넣지 않아(FR-MAP-08) 뺐다.
 *
 * '다음 코스' 칩 · '다음에 많이 찾은 곳 3곳' 카드(A5, #22)는 지도 추천(3.1 GET /recommendations)으로 채우고,
 * 그린 뒤 탐색 노출을 한 번 기록한다(POST /recommendation-exposures). 기록이 부족한 가게는 '지역 인기 3곳(공공데이터 기반 추정)'.
 * 누르면 같은 골목 가게는 바로 그 가게를 열고, 다른 골목 가게는 그 골목으로 가서 연다(목업).
 *
 * '예약 시간'(A7, #27)에서 바로 날짜 · 시간을 고르면 예약하기 바가 그 시각으로 예약 화면(G-02)을 연다. 앞 일정은 다른 가게의
 * 내 예약. 추천 카드의 '다음 코스로 예약하기'는 이 가게에 내 예약(신청 · 확정)이 있을 때만 열리고(G-03), 없으면 잠그고 이유를 보인다.
 * G-01 카드는 탐색 노출만 기록해서(3.1 R-18) 정식 제안 ID 없이 간다 — 코스로는 묶이지만 소개 후보는 아니다.
 */
const PHOTO_WIDTH = 358; // 시트 폭 390 - 좌우 16
const PHOTO_HEIGHT = 150; // 목업 사진 높이

/** 시트 사진 — 골목에서 본 것과 같은 건물(실제 이름 간판)을 폭에 맞추고, 큰 간판이 위쪽 1/5쯤 오게 자른다 */
function StorePhoto({ store, building }) {
  const { scaleY, height } = buildingMetrics(building, PHOTO_WIDTH);
  const mainSign = building.signs?.find((box) => !box.vertical);
  const wanted = mainSign ? PHOTO_HEIGHT * 0.2 - mainSign.y * scaleY : PHOTO_HEIGHT - height;
  const top = Math.min(0, Math.max(PHOTO_HEIGHT - height, wanted));
  return (
    <div className={styles.photo} role="img" aria-label={`${store.name} 가게 정면`}>
      <BuildingFace building={building} name={store.name} width={PHOTO_WIDTH} className={styles.photoInner} style={{ top }} />
    </div>
  );
}

/** 연 가게의 쿠폰 상세(3.4, 누구나). 행사가 없거나 못 불러오면 null — 시트는 그대로 쓴다 */
function useCouponOffer(storeId) {
  const [loaded, setLoaded] = useState(null); // { storeId, offer }

  useEffect(() => {
    if (!storeId) return undefined;
    let active = true;
    getCouponOffer(storeId)
      .then((offer) => active && setLoaded({ storeId, offer }))
      .catch((error) => {
        console.warn('쿠폰 정보를 불러오지 못했어요.', error);
        if (active) setLoaded({ storeId, offer: null });
      });
    return () => {
      active = false;
    };
  }, [storeId]);

  return loaded?.storeId === storeId ? loaded.offer : null;
}

/**
 * 회원의 앞으로 갈 예약(신청 · 확정, 시작 전) — 가까운 것부터. '다음 코스로 예약하기'의 기준 가게 예약과
 * 시트 '예약 시간'의 앞 일정을 여기서 찾는다(FR-RSV-11). 비회원 · 로그인 안 함은 알 수 없어 빈 목록.
 */
function useMyUpcomingReservations() {
  const { status, role } = useSession();
  const isMember = status === SESSION_STATUS.AUTHENTICATED && role === 'customer';
  // 계정 세션이 없으면 비회원 제한 세션(C13)일 수 있다 — 그 전화번호의 비회원 예약도 기준 예약이 된다(#425)
  const mayBeGuest = status === SESSION_STATUS.ANONYMOUS;
  const [loaded, setLoaded] = useState(null); // { items } — 불러오지 못하면 빈 목록으로 둔다(시트는 그대로 쓸 수 있게)

  useEffect(() => {
    if (!isMember && !mayBeGuest) return undefined;
    let active = true;
    const reservations = isMember
      ? getMyReservations().then((data) => data.items.flatMap((group) => group.reservations))
      : getGuestReservations()
          .then((data) => data.items)
          .catch((error) => {
            // 제한 세션이 없으면 401 · 403 — 비회원 조회를 하지 않은 손님이라 기준 예약이 없다
            if (error instanceof ApiError && (error.status === 401 || error.status === 403)) return [];
            throw error;
          });
    // 앞으로 갈 예약은 서버(시연) 시각 기준 — G-04와 같은 판단
    Promise.all([reservations, loadServerNowMs()])
      .then(([all, nowMs]) => {
        const items = all
          .filter((r) => (r.status === 'requested' || r.status === 'confirmed') && Date.parse(r.startAt) > nowMs)
          .sort((a, b) => Date.parse(a.startAt) - Date.parse(b.startAt));
        if (active) setLoaded({ isMember, items });
      })
      .catch((error) => {
        console.warn('내 예약을 불러오지 못해 다음 코스를 잠가 둬요.', error);
        if (active) setLoaded({ isMember, items: [] });
      });
    return () => {
      active = false;
    };
  }, [isMember, mayBeGuest]);

  // 세션 종류가 바뀌면 앞 세션의 예약을 쓰지 않는다
  return (isMember || mayBeGuest) && loaded?.isMember === isMember ? loaded.items : [];
}

/** '예약 혜택' 카드 밑의 쿠폰 상세 진입(FR-CPN-02). 가게를 누를 때마다 팝업을 띄우지 않고, 손님이 이 줄을 눌렀을 때만 연다 */
function couponLink(card, alley, baseStoreId) {
  const query = new URLSearchParams({ store: card.store.id, base: baseStoreId });
  return `/alleys/${alley}/coupon?${query}`;
}

/** 추천 가게로 가는 버튼 · 링크. 같은 골목이면 그 자리에서 열고, 다른 골목이면 그 골목으로 가서 연다 */
// fromStoreId: 지금 연 가게 — 이동한 뒤 '이전 가게 다시 보기'(A37)로 돌아올 곳
function RecommendationTarget({ card, alley, fromStoreId, onOpenStore, className, children }) {
  if (card.store.alley === alley) {
    return (
      <button type="button" className={className} onClick={() => onOpenStore(card.store.id, fromStoreId)}>
        {children}
      </button>
    );
  }
  // 다른 골목 가게도 지도에서 누른 것이라 클릭 기록(3.3). 같은 골목은 onOpenStore(AlleyScroll)가 기록한다
  return (
    <Link
      to={`/alleys/${card.store.alley}?focus=${encodeURIComponent(card.store.id)}&from=${encodeURIComponent(fromStoreId)}&fromAlley=${encodeURIComponent(alley)}`}
      className={className}
      onClick={() => recordStoreClick(card.store.id).catch((error) => console.warn('가게 클릭 기록 실패', error))}
    >
      {children}
    </Link>
  );
}

/**
 * 넓은 화면(layout = 'panel', 발표 피드백 — 네이버 지도처럼): 아래 시트 대신 골목 장면 옆(가게 반대쪽)에 가게 정보 패널을 세워 둔다.
 * 3D 골목을 가리지 않게 접기 버튼이 있고, 접으면 가장자리에 작은 탭만 남는다. 패널은 항상 펼친 상태(3단 · 끌기 없음)라 정보를 스크롤로 본다.
 * panelSide: 패널이 서는 쪽('left' | 'right'). panelOpen · onPanelToggle: 접기 · 펼치기.
 * tabAnchor: 접힌 탭을 붙일 자리({ x, y } 목업 px) — 고른 가게 건물의 패널 쪽 가장자리. 없으면 화면 가장자리에 둔다.
 */
export default function StoreSheet({
  store,
  alley,
  alleyLabel,
  building,
  scale,
  mode,
  onModeChange,
  onClose,
  onOpenStore,
  recommendation,
  layout = 'sheet',
  panelSide = 'right',
  panelOpen = true,
  tabAnchor = null,
  onPanelToggle,
}) {
  const panel = layout === 'panel';
  // recommendation: 골목 화면(AlleyScroll)이 불러 시트와 Spotlight에 나눠 준다(useStoreRecommendations)
  const couponOffer = useCouponOffer(store?.id ?? null);
  const menuItems = useStoreMenuItems(store?.id ?? null); // 대표 메뉴(A35): 실패하면 빈 목록이라 메뉴 영역만 숨는다
  const recItems = recommendation?.items ?? []; // 숨긴 카드를 뺀 것
  // 기록 부족 가게: 첫 묶음부터 지역 인기뿐일 때. 리롤로 넘긴 묶음은 지역 인기만 나와도 기록 부족이 아니다
  const thin = recommendation?.data?.page === 0 && recItems.length > 0 && recItems.every((card) => card.badge === 'local_popular');
  const publicData = recommendation?.data?.publicData;
  const groups = groupRecommendationCards(recItems);
  const orderedCards = groups.flatMap((group) => group.items); // 칩 · 표시 기록과 같은 화면 순서
  const statusTag = storeStatusTag(store); // 휴업 예정 · 휴업 중 · 운영 중단 · 예약 잠시 멈춤
  const blockedReason = reserveBlockedReason(store); // 서버 reservable=false일 때만(날짜를 직접 비교하지 않는다)

  // 기준 가게 예약: 지금 연 가게의 내 예약(가장 가까운 것). 있으면 추천 카드의 '다음 코스로 예약하기'가 열린다(FR-RSV-11)
  const upcoming = useMyUpcomingReservations();
  // 정식 코스 제안(추천 알림으로 연 기준 예약)이면 그 예약을 기준으로, 아니면 이 가게의 가장 가까운 예약
  const formalReservationId = recommendation?.formal ? recommendation.proposalReservationId : null;
  const baseReservation = store
    ? ((formalReservationId && upcoming.find((r) => r.id === formalReservationId)) || upcoming.find((r) => r.storeId === store.id))
    : null;
  // 정식 제안 ID는 그 제안의 기준 예약으로 갈 때만 싣는다. 탐색 추천 카드는 proposalId 없이 간다(#425, 계약 R-18 그대로)
  const proposalIdFor = (card) => (baseReservation?.id === formalReservationId ? card.proposalId : null);
  // 앞 일정: 다른 가게의 가장 가까운 내 예약. '앞 일정 지우기'를 누르면 이 골목 화면에 있는 동안 앞 일정 없이 고른다(목업)
  const [planCleared, setPlanCleared] = useState(false);
  const priorPlan = store && !planCleared ? (upcoming.find((r) => r.storeId !== store.id) ?? null) : null;
  const [pickedSlot, setPickedSlot] = useState(null); // { storeId, startAt } — 시트에서 고른 시각
  // 가게를 고르지 않은 골목(store 없음)에서는 고른 시각도 없다 — 둘 다 없을 때 같다고 보면 안 된다
  const picked = store && pickedSlot?.storeId === store.id ? pickedSlot.startAt : null;

  const [dragY, setDragY] = useState(null);
  const dragRef = useRef(null);
  const base = SHEET_STOPS[mode] ?? PEEK;
  const y = !store ? SHEET_HEIGHT + 40 : (dragY ?? base);

  function handlePointerDown(event) {
    if (!store || event.target.closest('a, button:not([data-sheet-toggle])')) return;
    dragRef.current = { y0: event.clientY, base, moved: false };
  }

  function handlePointerMove(event) {
    const drag = dragRef.current;
    if (!drag) return;
    const dy = (event.clientY - drag.y0) / scale;
    if (!drag.moved && Math.abs(dy) > 5) {
      drag.moved = true;
      // 끌기 시작한 뒤에만 포인터를 잡는다 — 누르자마자 잡으면 손잡이 버튼의 클릭이 먹힌다
      event.currentTarget.setPointerCapture?.(event.pointerId);
    }
    if (drag.moved) setDragY(Math.max(0, Math.min(SHEET_HEIGHT, drag.base + dy)));
  }

  function handlePointerUp() {
    const drag = dragRef.current;
    dragRef.current = null;
    if (!drag?.moved) return;
    const finalY = dragY ?? drag.base;
    setDragY(null);
    if (finalY > PEEK + 90) {
      onClose();
      return;
    }
    // 놓은 자리에서 가장 가까운 단계로
    const nearest = Object.entries(SHEET_STOPS).reduce((best, entry) => (Math.abs(entry[1] - finalY) < Math.abs(best[1] - finalY) ? entry : best));
    onModeChange(nearest[0]);
  }

  // 접힌 탭: 가게 건물 옆(패널이 설 쪽)에 붙인다. 화면 밖으로 나가지 않게 가장자리에서 탭 폭만큼은 남긴다
  const tabStyle = tabAnchor
    ? panelSide === 'left'
      ? { top: tabAnchor.y, right: 'auto', left: `max(${tabAnchor.x - 14}px, ${TAB_WIDTH + 8}px)`, translate: '-100% 0' }
      : { top: tabAnchor.y, right: 'auto', left: `min(${tabAnchor.x + 14}px, calc(100% - ${TAB_WIDTH + 8}px))` }
    : undefined;
  const panelVisible = panel && Boolean(store) && panelOpen;
  const sheetClass = panel ? [styles.sheet, styles.panel, panelSide === 'left' ? styles.panelLeft : styles.panelRight, panelVisible ? styles.panelOn : styles.panelOff].join(' ') : styles.sheet;
  const sheetStyle = panel ? undefined : { transform: `translate(-50%, ${y}px)`, transitionDuration: dragY != null ? '0s' : '0.42s' };

  return (
    <>
      {/* 패널을 접었을 때 가장자리에 남는 탭: 누르면 다시 펼친다 */}
      {panel && store && !panelOpen && (
        <button type="button" className={`${styles.panelTab} ${panelSide === 'left' ? styles.panelTabLeft : styles.panelTabRight}`} onClick={onPanelToggle} aria-expanded="false" style={tabStyle} aria-label={`${store.name} 정보 펼치기`}>
          <span className={styles.panelTabText}>
            <strong>{store.name}</strong>
            <small>가게 정보 펼치기</small>
          </span>
          <span className={styles.panelTabIcon} aria-hidden="true">
            {panelSide === 'left' ? '‹' : '›'}
          </span>
        </button>
      )}
    <div className={sheetClass} role="region" aria-label="가게 정보" inert={!store || (panel && !panelOpen)} style={sheetStyle}>
      <div
        className={styles.grip}
        onPointerDown={panel ? undefined : handlePointerDown}
        onPointerMove={panel ? undefined : handlePointerMove}
        onPointerUp={panel ? undefined : handlePointerUp}
        onPointerCancel={panel ? undefined : handlePointerUp}
      >
        {panel ? (
          <div className={styles.panelBar}>
            <button type="button" className={styles.panelClose} onClick={onPanelToggle} aria-expanded="true">
              접기 <span aria-hidden="true">{panelSide === 'left' ? '‹' : '›'}</span>
            </button>
          </div>
        ) : (
          <button
            type="button"
            data-sheet-toggle
            className={styles.toggle}
            onClick={() => onModeChange(NEXT_STOP[mode] ?? 'half')}
            aria-label={SHEET_TOGGLE_LABELS[mode] ?? SHEET_TOGGLE_LABELS.peek}
          >
            <span className={styles.handle} />
          </button>
        )}

        <div key={`n-${store?.id}`} className={`${styles.name} ui-swap`}>{store?.name}</div>
        {store && (
          <div key={`s-${store.id}`} className={`${styles.sub} ui-swap`}>
            {CATEGORY_LABELS[store.category] ?? store.category} · {alleyLabel} 골목
            {/* 일반 가게 화면의 쿠폰 진입(A32, 11-29 정책 1): 쿠폰 행사가 있는 가게만, 팝업 없이 한 줄(FR-CPN-02) */}
            {statusTag && <span className={styles.statusChip}>{statusTag}</span>}
            {couponOffer?.event && (
              <Link to={`/alleys/${alley}/coupon?store=${encodeURIComponent(store.id)}`} className={styles.couponChip}>
                예약 혜택 · {couponOffer.downloadStatus === 'unavailable' ? '마감' : couponBenefitText(couponOffer.event)} ›
              </Link>
            )}
          </div>
        )}

        <div key={`r-${store?.id}`} className={`${styles.nextRow} ui-swap`}>
          {/* '다음 코스'를 타일 위 줄에 두어 타일 3개가 시트 폭을 나눠 쓴다(가로로 넘쳐 잘리지 않게) */}
          <div className={styles.nextHead}>
            <span className={styles.nextLabel}>다음 코스</span>
            {recommendation && recItems.length === 0 && (
              <span className={styles.cap}>{recommendation.error ? '추천을 불러오지 못했어요' : recommendation.allRejected ? '추천을 모두 숨겼어요' : '추천할 가게가 없어요'}</span>
            )}
          </div>
          {!recommendation && (
            <div className={styles.nextChips} aria-hidden="true">
              {RANKS.map((rank) => (
                <span key={rank} className={styles.nextChip}>
                  <span className={styles.skeleton} style={{ width: 60 }} />
                  <span className={styles.skeleton} style={{ width: 38, height: 8 }} />
                </span>
              ))}
            </div>
          )}
          {recItems.length > 0 && (
            <div className={styles.nextChips}>
              {/* 통합 순위 숫자 없이 유형 순서(방문 데이터 기반 → 지역 인기)대로. 다른 골목 가게는 골목 이름을 함께 보인다 */}
              {orderedCards.map((card) => (
                <RecommendationTarget key={card.store.id} card={card} alley={alley} fromStoreId={store.id} onOpenStore={onOpenStore} className={styles.nextChip}>
                  <span className={styles.nextChipName}>{card.store.name}</span>
                  <span className={styles.nextChipSub}>
                    {CATEGORY_LABELS[card.store.category] ?? card.store.category}
                    {card.store.alley !== alley && ` · ${ALLEY_LABELS[card.store.alley] ?? '다른'} 골목`}
                  </span>
                </RecommendationTarget>
              ))}
            </div>
          )}
        </div>

        <div className={styles.ctaRow}>
          {store && blockedReason && (
            <button type="button" className={`${buttonStyles.button} ${buttonStyles.primary} ${styles.cta}`} disabled>
              예약할 수 없어요 · {blockedReason}
            </button>
          )}
          {store && !blockedReason && (
            <Link
              to={`/alleys/${alley}/reserve?store=${encodeURIComponent(store.id)}${picked ? `&at=${encodeURIComponent(picked)}` : ''}`}
              className={`${buttonStyles.button} ${buttonStyles.primary} ${styles.cta}`}
            >
              {/* 목업: 시간을 고르면 '11. 29. (일) 19:30 예약하기' */}
              {picked ? `${ctaDate.format(Date.parse(picked))} ${formatSlotTime(picked)} 예약하기` : `${store.name} 예약하기`}
            </Link>
          )}
        </div>
      </div>

      <div className={styles.body}>
        {store && (
          <>
            <div className={styles.divider} />
            <div className={styles.closureBox}>
              <ClosureNotice businessStatus={store.businessStatus} closure={store.closure} />
            </div>
            {building ? <StorePhoto store={store} building={building} /> : <div className={styles.photo} />}

            <div className={styles.sectionTitle}>가게 정보</div>
            <dl className={styles.info}>
              <div className={styles.infoRow}>
                <dt>영업시간</dt>
                <dd className={styles.num}>{formatHours(store.openTime, store.closeTime)}</dd>
              </div>
              <div className={styles.infoRow}>
                <dt>휴무일</dt>
                <dd>{formatClosedDays(store.closedDays)}</dd>
              </div>
              <div className={styles.infoRow}>
                <dt>주소</dt>
                <dd>{store.address ?? '-'} (가상)</dd>
              </div>
            </dl>

            <StoreMenuSection items={menuItems} />

            <SheetSlotPicker
              key={store.id}
              store={store}
              priorPlan={priorPlan}
              onClearPlan={() => setPlanCleared(true)}
              picked={picked}
              onPick={(startAt) => setPickedSlot(startAt ? { storeId: store.id, startAt } : null)}
            />

            {/* 제목의 개수는 실제로 보여주는 카드 수(후보가 모자라면 1 ~ 2곳일 수 있다) */}
            <div className={styles.recHead}>
              <div className={styles.recTitle}>{/* 개수는 보이는 카드가 있을 때만(불러오는 중 · 후보 없음 · 모두 숨김이면 개수 없이) */}
                {thin ? `지역 인기 ${recItems.length}곳 (공공데이터 기반 추정)` : `다음에 많이 찾은 곳${recItems.length > 0 ? ` ${recItems.length}곳` : ''}`}</div>
              {/* 리롤(FR-CRS-06): 다음 묶음, 끝까지 보면 처음으로. 묶음이 하나뿐이면 숨긴다 */}
              {recommendation?.canReroll && (
                <button type="button" className={styles.recReroll} onClick={recommendation.reroll} disabled={recommendation.rerolling}>
                  {recommendation.rerolling ? '불러오는 중…' : '다른 가게 보기'}
                </button>
              )}
            </div>
            {thin && <div className={styles.cap}>이 가게는 아직 연계 방문 기록이 부족해서, 공공데이터로 추정한 지역 인기 가게를 보여드려요.</div>}
            {recItems.length > 0 && (
              <>
                <div className={styles.cap}>누르면 그 가게 정면으로 바로 이동해요.</div>
              </>
            )}
            {!recommendation &&
              RANKS.map((rank) => (
                <div key={rank} className={styles.recCard} aria-hidden="true">
                  <span className={styles.recText}>
                    <span className={styles.skeleton} style={{ width: 96, height: 14 }} />
                    <span className={styles.skeleton} style={{ width: 64, height: 10 }} />
                  </span>
                </div>
              ))}
            {recommendation?.error && <div className={styles.cap}>추천을 불러오지 못했어요.</div>}
            {recommendation?.data && recItems.length === 0 && (
              <div className={styles.cap}>
                {recommendation.allRejected
                  ? `추천을 모두 숨겼어요.${recommendation.canReroll ? " '다른 가게 보기'로 새 추천을 볼 수 있어요." : ''}`
                  : '지금은 추천할 가게가 없어요.'}
              </div>
            )}
            {recItems.length > 0 && !baseReservation && (
              <div id="next-course-lock" className={styles.lockNote}>
                {store.name} 예약을 신청하면 '다음 코스로 예약하기'가 열려요. 지금은 추천 가게를 새 기준 가게로 골라 따로 예약할 수 있어요.
              </div>
            )}
            {groups.map((group) => (
              // 묶음(displayId)이 바뀌면 다시 그려 페이드업한다. 숨기기는 같은 묶음이라 움직이지 않는다
              <section key={`${recommendation?.displayId ?? ''}:${group.badge}`} className={styles.recBatch} aria-label={`${group.title} ${group.items.length}곳`}>
                {/* 유형별 그룹 제목(11-29 정책 2). 지역 인기만 있는 가게는 위 제목이 같은 말이라 생략 */}
                {!thin && (
                  <div className={styles.recGroupTitle}>
                    {group.title} <span className={styles.num}>{group.items.length}곳</span>
                  </div>
                )}
            {group.items.map((card) => (
              <div key={card.store.id} className={styles.recItem}>
              {/* 거절(FR-CRS-06): 이 묶음에서만 숨기고 채우지 않는다, 사유는 묻지 않는다 */}
              <button type="button" className={styles.recHide} onClick={() => recommendation.reject(card.store.id)} aria-label={`${card.store.name} 추천 숨기기`}>
                숨기기
              </button>
              <RecommendationTarget card={card} alley={alley} fromStoreId={store.id} onOpenStore={onOpenStore} className={styles.recCard}>
                <span className={styles.recText}>
                  <span className={styles.recName}>{card.store.name}</span>
                  <span className={styles.recWhere}>
                    {CATEGORY_LABELS[card.store.category] ?? card.store.category} · {card.store.alley === alley ? '같은 골목' : `${ALLEY_LABELS[card.store.alley] ?? '다른'} 골목으로 이동`}
                  </span>
                  {/* 도보 거리 · 시간(FR-MAP-08)은 경로 API가 없어 보이지 않는다. 직선거리를 걷는 거리처럼 보여주지 않는다 */}
                  <span className={styles.recBadges}>
                    <span className={card.badge === 'local_popular' ? `${styles.recBadge} ${styles.recBadgeLocal}` : styles.recBadge}>{RECOMMENDATION_BADGE_LABELS[card.badge] ?? card.badge}</span>
                    {card.couponBenefit && <span className={`${styles.recBadge} ${styles.recBadgeBenefit}`}>예약 혜택</span>}
                  </span>
                  <span className={styles.recReason}>{card.reasonText}</span>
                </span>
              </RecommendationTarget>
              <div className={styles.recNext}>
                {baseReservation ? (
                  <Link {...nextCourseLink(baseReservation, { ...card, proposalId: proposalIdFor(card) })} className={styles.recNextButton}>
                    다음 코스로 예약하기
                  </Link>
                ) : (
                  <button type="button" className={styles.recNextButton} disabled aria-describedby="next-course-lock">
                    다음 코스로 예약하기 · 잠김
                  </button>
                )}
              </div>
              {card.couponBenefit && (
                <Link to={couponLink(card, alley, store.id)} className={styles.recCoupon}>
                  <span>{card.store.name} 예약 혜택 · 쿠폰 보기</span>
                  <span aria-hidden="true">›</span>
                </Link>
              )}
              </div>
            ))}
              </section>
            ))}
            {recItems.some((card) => card.badge === 'local_popular') && (
              <p className={styles.recNotice}>
                '지역 인기 가게'는 이 가게와 이어진 방문 기록이 부족해 공공데이터로 추정한 가게예요.
                {publicData && ` 출처: ${publicData.source} · 기준: ${publicData.period}`}
              </p>
            )}
          </>
        )}
      </div>
    </div>
    </>
  );
}

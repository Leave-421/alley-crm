import { Fragment, useEffect, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { ApiError } from '@/api/client.js';
import { RECOMMENDATION_BADGE_LABELS } from '@/api/recommendations.js';
import { RESERVATION_STATUS_LABELS, cancelReservation, describeCancel, getMyReservations } from '@/api/reservations.js';
import { SESSION_STATUS, useSession } from '@/auth/session.js';
import { useServerNow } from '@/auth/useServerNow.js';
import { ALLEY_LABELS, CATEGORY_LABELS } from '@/map/storeCatalog.js';
import { useStores } from '@/map/useStores.js';
import { groupRecommendationCards, loadRecommendationCards, nextCourseLink } from '../reserve/recommendationCards.js';
import { formatDateKey, formatSlotTime, serviceDateKey } from '../reserve/reserveTime.js';
import { getMyVisitReports } from '@/api/visitReports.js';
import ReservationActions from './ReservationActions.jsx';
import { WalkIcon } from './RoutePage.jsx';
import StoreDetailPanel from './StoreDetailPanel.jsx';
import StoreNameButton from './StoreNameButton.jsx';
import { StoreDetailContext } from './storeDetailContext.js';
import VisitReportBox from './VisitReportBox.jsx';
import styles from './MyReservationsPage.module.css';

const TABS = Object.freeze([
  { key: 'upcoming', label: '예정' },
  { key: 'past', label: '지난' },
]);

const isActive = (reservation) => reservation.status === 'requested' || reservation.status === 'confirmed';
/** 앞으로 갈 예약: 신청 · 확정이고 시작 시각이 지나지 않음 */
const isUpcoming = (reservation, nowMs) => isActive(reservation) && Date.parse(reservation.startAt) > nowMs;
/** 시작 시각이 지났는데 아직 확정(방문 처리 전)인 예약(B34 #562). 상태는 서버 그대로, 안내만 더한다 */
const isAwaitingVisit = (reservation, nowMs) => reservation.status === 'confirmed' && nowMs !== null && Date.parse(reservation.startAt) <= nowMs;

/** 내 예약 조용히 새로 받기(B34): 열어 둔 동안 간격 · 포커스 연달아 올 때 최소 간격 */
const REFRESH_EVERY_MS = 60_000;
const REFRESH_MIN_GAP_MS = 10_000;

const DATE_PARTS = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', year: 'numeric', month: 'numeric', day: 'numeric', weekday: 'short' });
/**
 * 'M월 D일 (요일)', withYear면 'YYYY년 M월 D일 (요일)'(KST). Intl은 연도를 넣으면 요일 괄호를 빼서('2026년 12월 31일 목')
 * 같은 해 · 다른 해 모양이 달라지므로 조각을 받아 직접 맞춘다.
 */
function formatShortDate(dateOrMs, withYear = false) {
  const part = Object.fromEntries(DATE_PARTS.formatToParts(dateOrMs).map(({ type, value }) => [type, value]));
  return `${withYear ? `${part.year}년 ` : ''}${part.month}월 ${part.day}일 (${part.weekday})`;
}
const keyToDate = (key) => new Date(`${key}T12:00:00+09:00`);

/**
 * 묶음 날짜 제목(B34 #562): 예약들의 운영 시간대(KST) 날짜가 하나면 기존 제목('12월 5일 금요일'),
 * 여러 날이면 가장 이른 날 ~ 가장 늦은 날('12월 5일 (금) ~ 12월 6일 (토)'), 해가 다르면 연도까지 붙인다.
 */
function groupDateLabel(reservations) {
  const keys = [...new Set(reservations.map((reservation) => serviceDateKey(Date.parse(reservation.startAt))))].sort();
  if (keys.length === 1) return formatDateKey(keys[0]);
  const first = keys[0];
  const last = keys[keys.length - 1];
  const withYear = first.slice(0, 4) !== last.slice(0, 4);
  return `${formatShortDate(keyToDate(first), withYear)} ~ ${formatShortDate(keyToDate(last), withYear)}`;
}

/**
 * 내 예약(G-04, 회원). 예정 · 지난으로 나누고, '다음 코스로 예약하기'로 만든 예약은 기준 가게 예약과 한 묶음(시간순 코스),
 * 따로 한 예약은 혼자 한 묶음. 상태(신청 · 확정 · 방문 완료 · 취소 + 사유), 기준 가게 예약이 취소 · 거절되면 '취소됨'과
 * '다음 코스는 그대로' 안내. 예약마다 그 가게 다음에 많이 찾은 곳(지도 추천과 같은 기준).
 * 비회원은 이 화면 대신 비회원 예약 조회(G-13)를 쓴다.
 */
export default function MyReservationsPage() {
  const { status, role } = useSession();
  const isMember = status === SESSION_STATUS.AUTHENTICATED && role === 'customer';
  const [chosenTab, setTab] = useState(null); // 손님이 고른 탭. 고르기 전에는 알림에서 연 예약(?focus=)이 있는 탭
  const focusId = useSearchParams()[0].get('focus');
  const [mine, setMine] = useState(null); // { data } | { error }
  const nowMs = useServerNow(isMember); // 예정 · 지난은 서버(시연) 시각 기준
  const [reloadCount, setReloadCount] = useState(0);
  const reload = () => setReloadCount((count) => count + 1);
  const loadSeq = useRef(0); // 내 예약 요청 순번: 가장 나중에 보낸 요청의 응답만 쓴다
  // 읽기 전용 가게 상세(B35): { target, opener } — 닫으면 연 단추로 포커스를 돌려 탭 · 스크롤 위치를 그대로 둔다
  // 열 때마다 번호(token)를 붙인다: 브라우저의 dialog close 이벤트는 늦게(다음 작업에서) 오기도 해서, 빨리 다시 열면
  // 앞 패널의 늦은 close가 새 패널을 닫지 않게 지금 열린 번호와 같을 때만 닫는다
  const [storeDetail, setStoreDetail] = useState(null); // { target, opener, token }
  const detailToken = useRef(0); // 지금 열린 패널 번호(0 = 닫힘)
  const detailSeq = useRef(0);
  const openStoreDetail = (target, opener) => {
    detailSeq.current += 1;
    detailToken.current = detailSeq.current;
    setStoreDetail({ target, opener, token: detailSeq.current });
  };
  const closeStoreDetail = (token, opener) => {
    if (detailToken.current !== token) return;
    detailToken.current = 0;
    setStoreDetail(null);
    if (opener?.isConnected) opener.focus({ preventScroll: true });
  };
  const [reports, setReports] = useState([]); // MyVisitReport[] — 예약마다 신고 여부 · 처리 상태(C23)

  useEffect(() => {
    if (!isMember) return undefined;
    let active = true;
    getMyVisitReports()
      .then((data) => active && setReports(data.items ?? []))
      .catch((error) => console.warn('내 신고를 불러오지 못했어요.', error)); // 신고 버튼은 그대로, 중복은 서버가 막는다
    return () => {
      active = false;
    };
  }, [isMember]);

  useEffect(() => {
    if (!isMember) return undefined;
    let active = true;
    const seq = ++loadSeq.current;
    getMyReservations()
      .then((data) => active && seq === loadSeq.current && setMine({ data }))
      .catch((error) => active && seq === loadSeq.current && setMine({ error }));
    return () => {
      active = false;
    };
  }, [isMember, reloadCount]);

  // 열어 둔 동안 · 다시 볼 때 조용히 새로 받기(B34 #562): 취소 가능 여부(cancelable) · 지금 취소하면 받는 환불(refundIfCanceled)은
  // 서버가 시각으로 정해서, 마감을 넘기면 화면 값이 낡는다. 실패하면 보던 목록을 그대로 둔다(첫 불러오기 오류만 화면에 보인다).
  useEffect(() => {
    if (!isMember) return undefined;
    let active = true;
    let lastAt = Date.now();
    const refresh = () => {
      if (document.visibilityState !== 'visible' || Date.now() - lastAt < REFRESH_MIN_GAP_MS) return;
      lastAt = Date.now();
      const seq = ++loadSeq.current; // 그사이 취소 · 변경 뒤 다시 불러오기가 시작되면 이 응답(더 낡음)은 버린다
      getMyReservations()
        .then((data) => active && seq === loadSeq.current && setMine((prev) => (prev?.error ? prev : { data })))
        .catch((error) => {
          console.warn('내 예약을 새로 받지 못했어요.', error);
          // 첫 불러오기 응답을 이 요청이 밀어냈는데 실패했으면, 불러오는 중에 멈추지 않게 오류로 보인다
          if (active && seq === loadSeq.current) setMine((prev) => prev ?? { error });
        });
    };
    const timer = setInterval(refresh, REFRESH_EVERY_MS);
    document.addEventListener('visibilitychange', refresh);
    window.addEventListener('focus', refresh);
    return () => {
      active = false;
      clearInterval(timer);
      document.removeEventListener('visibilitychange', refresh);
      window.removeEventListener('focus', refresh);
    };
  }, [isMember]);

  if (status === SESSION_STATUS.LOADING) return <main className={styles.page} />;
  if (!isMember) {
    return (
      <main className={styles.page}>
        <section className={styles.card}>
          <p className={styles.empty}>{status === SESSION_STATUS.AUTHENTICATED ? '손님 계정의 예약을 보여주는 화면이에요.' : '로그인하면 내 예약을 모아 볼 수 있어요.'}</p>
          <p className={styles.cap}>
            <Link to="/login">로그인</Link> · 비회원 예약은 <Link to="/guest-reservation">비회원 예약 조회</Link>에서 확인해요.
          </p>
        </section>
      </main>
    );
  }

  const ready = Boolean(mine?.data) && nowMs !== null; // 예약과 서버 시각을 둘 다 받아야 예정 · 지난을 나눈다
  const groups = ready ? mine.data.items : [];
  // 묶음에 앞으로 갈 예약이 하나라도 있으면 '예정'(기준 예약이 취소돼도 다음 코스가 남아 있으면 예정에 보인다)
  const upcoming = groups.filter((group) => group.reservations.some((r) => isUpcoming(r, nowMs)));
  const past = groups.filter((group) => !upcoming.includes(group)).reverse(); // 지난 예약은 최근 것부터
  const focusInPast = Boolean(focusId) && past.some((group) => group.reservations.some((r) => r.id === focusId));
  const tab = chosenTab ?? (focusInPast ? 'past' : 'upcoming');
  const shown = tab === 'upcoming' ? upcoming : past;

  return (
    <main className={styles.page}>
      <div className={styles.tabs} role="tablist" aria-label="예약 구분">
        {TABS.map((item) => (
          <button
            key={item.key}
            type="button"
            role="tab"
            aria-selected={tab === item.key}
            className={tab === item.key ? `${styles.tab} ${styles.tabOn}` : styles.tab}
            onClick={() => setTab(item.key)}
          >
            {item.label} <span className={styles.num}>{item.key === 'upcoming' ? upcoming.length : past.length}</span>
          </button>
        ))}
      </div>

      {!mine?.error && !ready && <p className={styles.cap}>내 예약을 불러오는 중이에요…</p>}
      {mine?.error && (
        <p className={styles.cap} role="alert">
          {mine.error instanceof ApiError && mine.error.status === 403 ? '손님 계정의 예약만 볼 수 있어요.' : '내 예약을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.'}
        </p>
      )}
      {ready && shown.length === 0 && (
        <section className={styles.card}>
          <p className={styles.empty}>{tab === 'upcoming' ? '예정된 예약이 없어요.' : '지난 예약이 없어요.'}</p>
          {tab === 'upcoming' && (
            <p className={styles.cap}>
              <Link to="/alleys">골목 고르기</Link>에서 가게를 골라 예약해 보세요.
            </p>
          )}
        </section>
      )}

      <StoreDetailContext.Provider value={openStoreDetail}>
        {shown.map((group) => (
          <ReservationGroup
            key={group.courseRootId ?? group.reservations[0].id}
            group={group}
            nowMs={nowMs}
            onChanged={reload}
            reports={reports}
            onReported={(report) => setReports((prev) => [report, ...prev])}
            focusId={focusId}
          />
        ))}
      </StoreDetailContext.Provider>
      {storeDetail && (
        <StoreDetailPanel key={storeDetail.token} target={storeDetail.target} onClose={() => closeStoreDetail(storeDetail.token, storeDetail.opener)} />
      )}
    </main>
  );
}

/** 한 묶음: 날짜 머리 + (코스면 '방문 코스 N곳') + 시간순 예약 */
function ReservationGroup({ group, nowMs, onChanged, reports, onReported, focusId }) {
  const isCourse = Boolean(group.courseRootId);
  const root = isCourse ? group.reservations.find((r) => r.id === group.courseRootId) : null;
  const rootCanceled = root?.status === 'canceled';
  const dateLabel = groupDateLabel(group.reservations);
  return (
    <section className={styles.group} aria-label={`${dateLabel} 예약`}>
      <div className={styles.groupHead}>
        <h2 className={styles.groupDate}>
          {/* 좁은 화면에서 날짜 중간이 아니라 날짜 사이에서 줄이 바뀌게 날짜마다 묶는다. '~'는 묶음 밖에 둬야 그 앞뒤 빈칸에서 줄이 바뀐다 */}
          {dateLabel.split(' ~ ').map((part, index) => (
            <Fragment key={part}>
              {index > 0 && ' ~ '}
              <span className={styles.dateNoWrap}>{part}</span>
            </Fragment>
          ))}
        </h2>
        {isCourse && <span className={styles.badge}>방문 코스 {group.reservations.length}곳</span>}
      </div>
      {group.reservations.map((reservation, index) => (
        <div key={reservation.id}>
          {index > 0 && (
            <div className={styles.legRow}>
              <div className={styles.connector} aria-hidden="true" />
              {/* 코스 사이 길찾기(G-06). 경로 API가 없어 도보 거리 · 시간은 보이지 않는다(FR-MAP-08) */}
              <Link
                to={`/reservations/route?from=${encodeURIComponent(group.reservations[index - 1].storeId)}&to=${encodeURIComponent(reservation.storeId)}`}
                className={styles.leg}
                aria-label={`${group.reservations[index - 1].storeName}에서 ${reservation.storeName}까지 길찾기`}
              >
                <WalkIcon /> 길찾기
              </Link>
            </div>
          )}
          <ReservationCard
            reservation={reservation}
            isRoot={reservation.id === group.courseRootId}
            hasNextCourse={reservation.id === group.courseRootId && group.reservations.length > 1}
            nowMs={nowMs}
            onChanged={onChanged}
            reports={reports}
            onReported={onReported}
            focused={reservation.id === focusId}
          />
          {reservation.id === group.courseRootId && rootCanceled && group.reservations.length > 1 && (
            <p className={styles.note}>{reservation.storeName} 예약이 취소돼도 다음 코스 예약은 그대로예요.</p>
          )}
        </div>
      ))}
    </section>
  );
}

const isChangePending = (reservation) => Boolean(reservation.pendingStartAt || reservation.pendingPartySize);

function statusText(reservation, isRoot) {
  if (isChangePending(reservation)) return '변경 승인 대기';
  if (reservation.status !== 'canceled') return RESERVATION_STATUS_LABELS[reservation.status] ?? reservation.status;
  const { closure, reason } = describeCancel(reservation);
  if (closure) return reason; // '가게 휴업으로 취소'
  // 코스의 기준 가게 예약은 '취소됨'으로 표시(FR-RSV-12)
  return `${isRoot ? '취소됨' : '취소'}${reason ? ` · ${reason}` : ''}`;
}

/** 예약 한 건: 시각 · 가게 · 업종 · 인원 · 상태, 그리고 그 가게 다음에 많이 찾은 곳 */
function ReservationCard({ reservation, isRoot, hasNextCourse, nowMs, onChanged, reports, onReported, focused }) {
  const cardRef = useRef(null);
  // 알림에서 연 예약(?focus=)으로 한 번 스크롤
  useEffect(() => {
    if (focused) cardRef.current?.scrollIntoView({ block: 'center' });
  }, [focused]);
  const { stores } = useStores(); // 업종 표시용(가게 이름은 응답의 storeName)
  const store = stores.find((item) => item.id === reservation.storeId);
  const upcoming = isUpcoming(reservation, nowMs);
  const awaitingVisit = isAwaitingVisit(reservation, nowMs);
  const badgeClass = [styles.status, reservation.status === 'canceled' && styles.statusCanceled, reservation.status === 'visited' && styles.statusVisited]
    .filter(Boolean)
    .join(' ');
  return (
    <article ref={cardRef} className={[styles.card, styles.ticket, styles[`rail_${reservation.status}`], focused && styles.focused].filter(Boolean).join(' ')}>
      <div className={styles.row}>
        {/* 실제 날짜와 시각(B34): 여러 날에 걸친 코스에서도 카드마다 그날이 보이게 */}
        <div className={`${styles.time} ${styles.num}`}>
          <span className={styles.cardDate}>{formatShortDate(new Date(reservation.startAt))}</span>
          {formatSlotTime(reservation.startAt)}
        </div>
        <div className={styles.main}>
          <div className={styles.storeName}>
            <StoreNameButton target={{ storeId: reservation.storeId, name: reservation.storeName || store?.name, category: store?.category }} />
          </div>
          <div className={styles.meta}>
            <span className={styles.num}>
              {store ? `${CATEGORY_LABELS[store.category] ?? store.category} · ` : ''}
              {reservation.partySize}명
            </span>
            <span className={badgeClass}>{statusText(reservation, isRoot)}</span>
            {awaitingVisit && <span className={styles.awaitBadge}>방문 처리 대기</span>}
          </div>
          {/* coupon.status: applied(예약에 적용됨) · used(사장님이 사용 확인함) — CONTRACTS_API 「예약 응답」 coupon */}
          {reservation.coupon && <div className={styles.cap}>쿠폰 · {reservation.coupon.status === 'used' ? '사용 완료' : '예약에 적용됨'}</div>}
        </div>
      </div>
      {awaitingVisit && (
        <p className={styles.note}>예약 시각이 지났어요. 가게에서 방문 처리를 하면 ‘방문 완료’로 바뀌어요. 예약일 다음 날이 끝날 때까지 처리되지 않으면 자동으로 취소돼요.</p>
      )}
      {/* 사장님 확정 취소 때 적은 사유(D28 cancelNote) */}
      {reservation.status === 'canceled' && reservation.cancelNote && <p className={styles.note}>가게가 남긴 취소 사유 · {reservation.cancelNote}</p>}
      {reservation.status === 'canceled' && describeCancel(reservation).refund && <p className={styles.note}>{describeCancel(reservation).refund}</p>}
      {isChangePending(reservation) && (
        <p className={styles.note}>
          변경 요청 중 · 원래 {formatSlotTime(reservation.startAt)} {reservation.partySize}명 → 바꾼{' '}
          {formatDateKey(serviceDateKey(Date.parse(reservation.pendingStartAt ?? reservation.startAt)))} {formatSlotTime(reservation.pendingStartAt ?? reservation.startAt)}{' '}
          {reservation.pendingPartySize ?? reservation.partySize}명 · 사장님 승인을 기다려요. 거절되면 원래 예약이 유지돼요.
        </p>
      )}
      {upcoming && (
        <ReservationActions
          reservation={reservation}
          storeName={reservation.storeName}
          hasNextCourse={hasNextCourse}
          onChanged={onChanged}
          cancel={cancelReservation}
          changeTo={`/reservations/${encodeURIComponent(reservation.id)}/change`}
          delayTo={reservation.status === 'confirmed' ? `/reservations/${encodeURIComponent(reservation.id)}/delay` : null}
        />
      )}
      <VisitReportBox reservation={reservation} reports={reports} onReported={onReported} />
      {reservation.expectedArrivalAt && reservation.status === 'confirmed' && (
        <p className={styles.note}>가게에 늦는다고 알렸어요 · 예상 도착 {formatSlotTime(reservation.expectedArrivalAt)}</p>
      )}
      <NextPlaces reservation={reservation} storeName={reservation.storeName || store?.name} autoLoad={upcoming && focused} canBookNext={upcoming} />
    </article>
  );
}

/**
 * 그 가게 다음에 많이 찾은 곳(FR-CRS-01 · 10). 앞으로 갈 예약은 바로 불러오고 정식 제안 ID를 붙여 '다음 코스로 예약하기'까지,
 * 지난 · 취소 예약은 눌렀을 때 지도 추천만 불러온다.
 */
export function NextPlaces({ reservation, storeName, autoLoad, canBookNext }) {
  const [open, setOpen] = useState(autoLoad);
  const [cards, setCards] = useState(null); // { data } | { error }

  useEffect(() => {
    if (!open) return undefined;
    let active = true;
    loadRecommendationCards({ reservationId: reservation.id, storeId: reservation.storeId, useProposals: canBookNext })
      .then((data) => active && setCards({ data }))
      .catch((error) => active && setCards({ error }));
    return () => {
      active = false;
    };
  }, [open, reservation.id, reservation.storeId, canBookNext]);

  if (!open) {
    return (
      <button type="button" className={styles.showNext} onClick={() => setOpen(true)}>
        {storeName} 다음에 많이 찾은 곳 보기
      </button>
    );
  }

  const items = cards?.data?.items ?? [];
  return (
    <div className={styles.next}>
      <div className={styles.nextHead}>{storeName} 다음에 많이 찾은 곳</div>
      {!cards && <p className={styles.cap}>불러오는 중이에요…</p>}
      {cards?.error && <p className={styles.cap}>추천을 불러오지 못했어요.</p>}
      {cards?.data && items.length === 0 && <p className={styles.cap}>지금은 추천할 가게가 없어요.</p>}
      {/* 유형별 그룹(방문 데이터 기반 → 지역 인기), 통합 순위 숫자 없음(11-29 정책 2) */}
      {groupRecommendationCards(items).map((group) => (
        <div key={group.badge}>
          <div className={styles.nextGroup}>
            {group.title} <span className={styles.num}>{group.items.length}곳</span>
          </div>
        <ul className={styles.nextList}>
          {group.items.map((card) => (
            <li key={card.store.id} className={styles.nextCard}>
              <span className={styles.nextBody}>
                <StoreNameButton className={styles.nextName} target={{ storeId: card.store.id, name: card.store.name, category: card.store.category }} />
                <span className={styles.cap}>
                  {CATEGORY_LABELS[card.store.category] ?? card.store.category} · {RECOMMENDATION_BADGE_LABELS[card.badge] ?? card.badge}
                  {card.couponBenefit ? ' · 예약 혜택' : ''}
                </span>
                <span className={styles.nextLinks}>
                  {canBookNext && (
                    <Link {...nextCourseLink(reservation, card)} className={styles.nextBook}>
                      다음 코스로 예약하기
                    </Link>
                  )}
                  <Link to={`/alleys/${card.store.alley}`} className={styles.nextAlley}>
                    {ALLEY_LABELS[card.store.alley] ?? ''} 골목에서 보기
                  </Link>
                </span>
              </span>
            </li>
          ))}
        </ul>
        </div>
      ))}
      {/* 지역 인기 가게의 공공데이터 출처 · 기준 기간(NFR-10, E2 #16) — 예약 완료 화면과 같은 문구 */}
      {items.some((card) => card.badge === 'local_popular') && (
        <p className={styles.cap}>
          '지역 인기 가게'는 방문 기록이 부족해 공공데이터로 추천한 가게예요.
          {cards.data.publicData && ` 출처: ${cards.data.publicData.source} · 기준: ${cards.data.publicData.period}`}
        </p>
      )}
    </div>
  );
}

import { formatDateKey } from '@/pages/customer/reserve/reserveTime.js';

/**
 * 손님에게 보이는 가게 영업 상태 안내(A34, FR-STO-02 #7~#9). 표시만 한다 —
 * 예약 가능 여부 · 자동 재개는 서버가 정하므로 날짜를 비교해 스스로 판단하지 않는다.
 *
 * 입력은 가게 응답의 businessStatus와 closure 초안이다(C26 #490 계약 확정 전, 이름이 바뀌면 이 파일만 고친다):
 *   closure = { phase: 'scheduled' | 'active' | 'overdue', startDate, expectedEndDate, notice }
 *   phase: 휴업 예정 · 휴업 중 · 종료 예정일 경과(직접 재개 전까지 휴업 유지). 운영 중단(closed)은 closure 없이 businessStatus로 안다.
 */
const PHASE = Object.freeze({ SCHEDULED: 'scheduled', ACTIVE: 'active', OVERDUE: 'overdue' });

/** 공지가 없을 때 쓰는 기본 안내 */
const DEFAULT_DETAIL = Object.freeze({
  [PHASE.SCHEDULED]: '휴업을 시작하기 전 날짜는 평소처럼 예약할 수 있어요.',
  [PHASE.ACTIVE]: '휴업 중에는 새 예약을 받지 않아요.',
  [PHASE.OVERDUE]: '사장님이 영업을 다시 시작하면 예약할 수 있어요.',
  closed: '다시 문을 열 일정은 아직 정해지지 않았어요.',
});

function periodText(startDate, expectedEndDate) {
  if (startDate && expectedEndDate) return `${formatDateKey(startDate)} ~ ${formatDateKey(expectedEndDate)}`;
  if (startDate) return `${formatDateKey(startDate)}부터`;
  if (expectedEndDate) return `${formatDateKey(expectedEndDate)}까지`;
  return null;
}

/**
 * 화면에 낼 안내 { key, label, period, detail, notice } — 안내할 게 없으면(정상 영업) null.
 * businessStatus가 paused인데 closure가 아직 안 오면(계약 전 응답) 날짜 없이 '휴업 중'만 낸다.
 */
export function resolveClosureNotice(businessStatus, closure) {
  if (businessStatus === 'closed') {
    return { key: 'closed', label: '운영 중단', period: null, detail: DEFAULT_DETAIL.closed, notice: closure?.notice ?? null };
  }
  const phase = closure?.phase;
  if (businessStatus !== 'paused' && phase !== PHASE.SCHEDULED) return null; // 휴업 예정은 영업 중(open)에도 온다
  const notice = closure?.notice ?? null;
  if (phase === PHASE.SCHEDULED) {
    return { key: phase, label: '휴업 예정', period: periodText(closure.startDate, closure.expectedEndDate), detail: DEFAULT_DETAIL[phase], notice };
  }
  if (phase === PHASE.OVERDUE) {
    const detail = closure.expectedEndDate ? `종료 예정일(${formatDateKey(closure.expectedEndDate)})이 지났지만 아직 쉬고 있어요. ${DEFAULT_DETAIL[phase]}` : DEFAULT_DETAIL[phase];
    return { key: phase, label: '휴업 중 · 종료 예정일 지남', period: periodText(closure.startDate, closure.expectedEndDate), detail, notice };
  }
  return { key: PHASE.ACTIVE, label: '휴업 중', period: periodText(closure?.startDate, closure?.expectedEndDate), detail: DEFAULT_DETAIL[PHASE.ACTIVE], notice };
}


/**
 * 가게 목록 · 시트 이름 옆에 붙일 짧은 상태 글자 — 안내할 게 없으면 null.
 * 정상 영업 중 예약 받기만 끈 가게는 '예약 잠시 멈춤'.
 */
export function storeStatusTag(store) {
  const view = resolveClosureNotice(store?.businessStatus, store?.closure);
  if (view) return view.key === 'scheduled' ? '휴업 예정' : view.key === 'closed' ? '운영 중단' : '휴업 중';
  return store?.reservationEnabled === false ? '예약 잠시 멈춤' : null;
}

/**
 * 예약 버튼을 끌 때 보일 이유(12-04 계약: closed → 운영 중단, 예약 받기 꺼짐 → 예약 잠시 멈춤, closure 있음 → 휴업, 그 밖 → 예약 가능한 날짜 없음).
 * 켤지는 서버 reservable로만 정한다(날짜를 비교해 스스로 판단하지 않는다). 예약할 수 있으면 null.
 */
export function reserveBlockedReason(store) {
  if (!store || store.reservable !== false) return null;
  if (store.businessStatus === 'closed') return '운영 중단';
  if (store.reservationEnabled === false) return '예약 잠시 멈춤';
  if (store.closure) return '휴업';
  return '예약 가능한 날짜 없음';
}

/** 날짜 하나가 예약을 안 받을 때(available-slots acceptingReservations false) 그 날짜 아래에 보일 문구 */
export function dayClosedText(store) {
  if (store?.businessStatus === 'closed') return '운영을 멈춘 가게라 예약을 받지 않아요.';
  if (store?.reservationEnabled === false) return '예약을 잠시 멈춘 가게예요.';
  if (store?.closure) return '이 날은 휴업이라 예약을 받지 않아요.';
  return '이 날은 예약을 받지 않아요.';
}

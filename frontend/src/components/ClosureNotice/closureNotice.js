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


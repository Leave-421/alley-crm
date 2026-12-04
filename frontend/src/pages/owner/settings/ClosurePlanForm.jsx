import { useId, useState } from 'react';
import { Link } from 'react-router';
import Button from '@/components/Button/Button.jsx';
import styles from './ReservationSettings.module.css';

/*
 * O-03 휴업 기간 · 공지(B32 #494) — 화면 틀(계약 전 초안).
 * C26 #490 · D30 #491 계약이 확정되기 전이라 API 호출 · 목 · 필드 이름을 만들지 않고, 화면 안의 임시 값(plan)으로만 그린다.
 * 계약이 나오면 plan 모양을 응답 필드에 맞추고 onSave · onCancel · onResume을 실제 API로 잇는다. 공지 필수 여부 · 최대 길이 · 공개 위치,
 * 재개 때 '예약 받기' 표현, 겹치는 예약을 얼마나 자세히 보일지는 아직 합의 전이라 검사하지 않는다(#494 「추가 합의」).
 * 정책: 종료 예정일은 자동 재개 시점이 아니다(지나도 사장님이 직접 재개). 운영 중단(closed)에는 기간이 없다. 예약 받기 설정과 따로다.
 */

const TODAY = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' }).format(new Date());
const LONG = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'short' });
const dateLabel = (key) => (key ? LONG.format(new Date(`${key}T00:00:00+09:00`)) : '정하지 않음');

/** 임시 plan { startDate, endDate, notice } → 상태. 휴업 예정 · 휴업 중 · 종료 예정일 지남 */
function phaseOf(plan, todayKey) {
  if (!plan) return null;
  if (todayKey < plan.startDate) return 'upcoming';
  if (plan.endDate && todayKey > plan.endDate) return 'overdue';
  return 'active';
}

const PHASE_LABELS = { upcoming: '휴업 예정', active: '휴업 중', overdue: '종료 예정일 지남' };

/**
 * @param businessStatus 지금 영업 상태(C22). 운영 중단(closed)이면 휴업 기간을 정하지 않는다.
 * @param conflicts 휴업 기간과 겹치는 확정 예약(계약 뒤 서버 값). 지금은 빈 목록.
 */
export default function ClosurePlanForm({ businessStatus, conflicts = [] }) {
  const id = useId();
  const todayKey = TODAY();
  const [plan, setPlan] = useState(null); // 계약 전 임시 값
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState({ startDate: todayKey, endDate: '', notice: '' });
  const [confirming, setConfirming] = useState(null); // 'cancel' | 'resume'
  const [error, setError] = useState(null);
  const [message, setMessage] = useState(null);
  const phase = phaseOf(plan, todayKey);
  const started = phase === 'active' || phase === 'overdue';

  if (businessStatus === 'closed') {
    return (
      <section className={styles.card} aria-labelledby={`${id}-title`}>
        <h2 id={`${id}-title`} className={styles.sectionTitle}>
          휴업 기간 · 공지
        </h2>
        <p className={styles.hint}>운영 중단 중에는 휴업 기간을 정하지 않아요. 운영 중단은 기간 없이 사장님이 영업으로 바꿀 때까지 이어져요.</p>
      </section>
    );
  }

  function startEdit() {
    setDraft(plan ? { ...plan, endDate: plan.endDate ?? '' } : { startDate: todayKey, endDate: '', notice: '' });
    setError(null);
    setMessage(null);
    setEditing(true);
  }

  function save(event) {
    event.preventDefault();
    // 날짜 순서만 미리 본다. 나머지 검사는 C26 계약 뒤 서버 기준으로 맞춘다
    if (!started && draft.startDate < todayKey) {
      setError('휴업 시작일은 오늘이나 그 뒤로 정해 주세요.');
      return;
    }
    if (draft.endDate && draft.endDate < (started ? todayKey : draft.startDate)) {
      setError(started ? '종료 예정일은 오늘이나 그 뒤로 정해 주세요.' : '종료 예정일은 시작일과 같거나 뒤여야 해요.');
      return;
    }
    const next = { startDate: started ? plan.startDate : draft.startDate, endDate: draft.endDate || null, notice: draft.notice.trim() };
    setPlan(next);
    setEditing(false);
    setError(null);
    setMessage(plan ? '휴업 일정을 고쳤어요.' : '휴업 일정을 저장했어요.');
  }

  function decide() {
    if (confirming === 'cancel') {
      setPlan(null);
      setMessage('휴업 일정을 취소했어요. 계속 영업해요.');
    } else {
      setPlan(null);
      setMessage(phase === 'overdue' ? '영업을 다시 시작했어요.' : '휴업을 일찍 끝내고 영업을 다시 시작했어요.');
    }
    setConfirming(null);
  }

  return (
    <section className={styles.card} aria-labelledby={`${id}-title`}>
      <div className={styles.cardHead}>
        <h2 id={`${id}-title`} className={styles.sectionTitle}>
          휴업 기간 · 공지
        </h2>
        <span className={phase ? styles.stateOff : styles.stateOn}>{phase ? PHASE_LABELS[phase] : '휴업 일정 없음'}</span>
      </div>

      {message && (
        <p className={styles.notice} role="status">
          {message}
        </p>
      )}

      {!editing && plan && (
        <dl className={styles.facts}>
          <div>
            <dt>휴업 시작일</dt>
            <dd>{dateLabel(plan.startDate)}</dd>
          </div>
          <div>
            <dt>종료 예정일</dt>
            <dd>{dateLabel(plan.endDate)}</dd>
          </div>
          <div>
            <dt>공지</dt>
            <dd>{plan.notice || '기본 안내만 보여요'}</dd>
          </div>
        </dl>
      )}

      {phase === 'overdue' && !editing && (
        <p className={styles.warning}>종료 예정일이 지났지만 자동으로 영업을 다시 시작하지 않아요. 영업할 준비가 되면 직접 재개해 주세요.</p>
      )}
      {phase === 'upcoming' && !editing && <p className={styles.hint}>휴업이 시작되기 전에는 일정을 고치거나 취소할 수 있어요.</p>}
      {phase === 'active' && !editing && <p className={styles.hint}>휴업 중에는 종료 예정일과 공지를 고칠 수 있고, 언제든 일찍 영업을 다시 시작할 수 있어요.</p>}

      {conflicts.length > 0 && !editing && (
        <div className={styles.warning} role="note">
          휴업 기간과 겹치는 확정 예약이 {conflicts.length}건 있어요. 휴업을 정해도 이미 받은 예약은 그대로라, 받을 수 없는 예약은 <Link to="/owner">오늘 예약</Link>에서 사유를 적어 취소해 주세요.
        </div>
      )}

      {editing ? (
        <form className={styles.fieldset} onSubmit={save} noValidate>
          <label className={styles.label} htmlFor={`${id}-start`}>
            휴업 시작일
          </label>
          <input
            id={`${id}-start`}
            type="date"
            value={draft.startDate}
            min={todayKey}
            disabled={started}
            onChange={(event) => setDraft((previous) => ({ ...previous, startDate: event.target.value }))}
          />
          {started && <p className={styles.hint}>휴업이 시작돼 시작일은 바꿀 수 없어요.</p>}
          <label className={styles.label} htmlFor={`${id}-end`}>
            종료 예정일(선택)
          </label>
          <input
            id={`${id}-end`}
            type="date"
            value={draft.endDate}
            min={started ? todayKey : draft.startDate}
            onChange={(event) => setDraft((previous) => ({ ...previous, endDate: event.target.value }))}
          />
          <p className={styles.hint}>종료 예정일이 지나도 자동으로 재개되지 않아요. 손님에게 다시 여는 날을 알리는 안내예요.</p>
          <label className={styles.label} htmlFor={`${id}-notice`}>
            공지
          </label>
          <textarea
            id={`${id}-notice`}
            rows={3}
            value={draft.notice}
            placeholder="예: 내부 공사로 잠시 쉬어요. 12월 20일에 다시 만나요."
            onChange={(event) => setDraft((previous) => ({ ...previous, notice: event.target.value }))}
          />
          <p className={styles.hint}>{draft.notice.trim().length}자 · 비우면 기본 안내만 보여요.</p>
          {error && (
            <p className={styles.error} role="alert">
              {error}
            </p>
          )}
          <div className={styles.actions}>
            <Button variant="secondary" onClick={() => setEditing(false)}>
              돌아가기
            </Button>
            <Button type="submit">{plan ? '고친 내용 저장' : '휴업 일정 저장'}</Button>
          </div>
        </form>
      ) : confirming ? (
        <div className={styles.confirmBox}>
          <p className={styles.warning}>
            {confirming === 'cancel' ? '휴업 일정을 취소할까요? 계속 영업하고 예약을 받아요.' : '지금 영업을 다시 시작할까요? 예약 받기 설정은 따로라 그대로예요.'}
          </p>
          <div className={styles.actions}>
            <Button variant="secondary" onClick={() => setConfirming(null)}>
              돌아가기
            </Button>
            <Button onClick={decide}>{confirming === 'cancel' ? '휴업 취소하기' : '영업 재개하기'}</Button>
          </div>
        </div>
      ) : (
        <div className={styles.actions}>
          {!plan && <Button onClick={startEdit}>휴업 일정 정하기</Button>}
          {phase === 'upcoming' && (
            <>
              <Button variant="secondary" onClick={() => setConfirming('cancel')}>
                휴업 취소
              </Button>
              <Button onClick={startEdit}>일정 수정</Button>
            </>
          )}
          {started && (
            <>
              <Button variant="secondary" onClick={startEdit}>
                종료 예정일 · 공지 수정
              </Button>
              <Button onClick={() => setConfirming('resume')}>{phase === 'overdue' ? '영업 재개' : '일찍 영업 재개'}</Button>
            </>
          )}
        </div>
      )}

      <p className={styles.hint}>휴업은 위의 &lsquo;예약 받기&rsquo; 설정과 따로 저장돼요. 운영 중단은 기간 없이 영업 상태에서 정해요.</p>
    </section>
  );
}

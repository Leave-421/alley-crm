import { useEffect, useId, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import { CLOSURE_NOTICE_MAX, CLOSURE_PHASE_LABELS, cancelClosure, getMyClosure, previewClosure, resumeClosure, saveClosure } from '@/api/ownerClosure.js';
import Button from '@/components/Button/Button.jsx';
import styles from './ReservationSettings.module.css';

/*
 * O-03 휴업 기간 · 공지(B32 #494). 기준: 12-04 최종 계약 1-5 ~ 1-7 · 3장, FR-STO-02 #5 · #6 · #15 · #16, FR-RSV-02 #6 · #8.
 * - 들어오면 GET으로 일정 · 실제 상태 · 겹치는 확정 예약을 보인다. 운영 중단이면 휴업을 정하지 않는다.
 * - 날짜를 정하거나 바꾸면 반드시 preview로 취소 대상(가린 이름 · 시각 · 인원 · 예약금 · 예상 환불)을 보여 주고 확인받은 뒤
 *   직전 preview의 targetsVersion으로 PUT한다. 공지만 바꿀 때는 GET의 targetsVersion을 쓴다.
 * - 409면 GET → preview를 다시 하고 바뀐 대상을 재확인받는다(409 응답에 새 대상이 있다고 가정하지 않음).
 *   결과를 모르는 네트워크 오류는 GET으로 저장 여부를 확인한다. 같은 요청 재전송(처리 0건)은 '이미 저장됨'으로 안내한다.
 * - 시작 전에만 휴업 취소(DELETE), 휴업 중 · 재개 지연에만 영업 재개(resume). 이미 취소된 예약은 복구되지 않는다.
 * 실제 발급 · 추천 · 날짜 판단은 서버가 하고, 화면은 서버의 phase를 그대로 보인다.
 */

const LONG = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'short' });
const DATE_TIME = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const won = (amount) => `${amount.toLocaleString('ko-KR')}원`;
const todayKey = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' }).format(new Date());
const dateLabel = (key) => (key ? LONG.format(new Date(`${key}T00:00:00+09:00`)) : '정하지 않음(무기한)');

const NOT_RESTORED = '휴업으로 이미 취소된 예약은 휴업을 취소하거나 영업을 다시 시작해도 복구되지 않아요.';

/** 같은 일정인지(공지는 서버처럼 앞뒤 공백을 빼고 빈 값은 null로 본다) */
function sameAsSaved(closure, request) {
  if (!closure) return false;
  const notice = request.notice.trim() || null;
  return closure.startDate === request.startDate && (closure.expectedEndDate ?? null) === (request.expectedEndDate || null) && (closure.notice ?? null) === notice;
}

/**
 * @param onChanged 저장 · 취소 · 재개 뒤 페이지의 영업 상태를 다시 읽게 한다
 * @param storeStatus 위 영업 상태 폼에서 바뀐 값. 바뀌면 휴업 일정도 다시 읽는다(예: 운영 중단으로 바꾸면 휴업 설정을 막음)
 */
export default function ClosurePlanForm({ onChanged, storeStatus }) {
  const id = useId();
  const [reloadCount, setReloadCount] = useState(0);
  const [loaded, setLoaded] = useState({ key: null, data: null, error: null });
  const [mode, setMode] = useState('view'); // view | edit | review | confirm-delete | confirm-resume
  const [draft, setDraft] = useState({ startDate: '', expectedEndDate: '', notice: '' });
  const [preview, setPreview] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const [message, setMessage] = useState(null);
  const data = loaded.data; // 다시 읽는 동안에도 앞 값을 보인다
  const loading = loaded.key !== reloadCount && !loaded.data;

  useEffect(() => {
    let active = true;
    getMyClosure()
      .then((response) => active && setLoaded({ key: reloadCount, data: response, error: null }))
      .catch((caught) => active && setLoaded({ key: reloadCount, data: null, error: caught }));
    return () => {
      active = false;
    };
  }, [reloadCount, storeStatus]);

  const closure = data?.closure ?? null;
  const phase = closure?.phase ?? null;
  const started = phase === 'active' || phase === 'overdue';
  const noticeLength = draft.notice.trim().length;

  function refresh() {
    setReloadCount((count) => count + 1);
    onChanged?.();
  }

  function startEdit() {
    setDraft(closure ? { startDate: closure.startDate, expectedEndDate: closure.expectedEndDate ?? '', notice: closure.notice ?? '' } : { startDate: todayKey(), expectedEndDate: '', notice: '' });
    setPreview(null);
    setError(null);
    setMessage(null);
    setMode('edit');
  }

  /** 입력 검사(미리 보기용, 최종은 서버) → 날짜가 바뀌면 preview, 공지만 바뀌면 바로 저장 */
  async function submitEdit(event) {
    event.preventDefault();
    if (busy) return;
    if (!started && draft.startDate < todayKey()) return setError('휴업 시작일은 오늘이나 그 뒤로 정해 주세요.');
    if (draft.expectedEndDate && draft.expectedEndDate < draft.startDate) return setError('종료 예정일은 시작일과 같거나 뒤여야 해요.');
    // 시작한 휴업의 종료 예정일을 오늘보다 앞으로 바꾸면 곧바로 재개 지연이라 서버도 400(저장된 값 그대로는 허용) — 영업 재개를 쓴다
    if (started && draft.expectedEndDate && draft.expectedEndDate < todayKey() && draft.expectedEndDate !== (closure.expectedEndDate ?? '')) {
      return setError('종료 예정일은 오늘이나 그 뒤로 정해 주세요. 지금 영업을 다시 시작하려면 ‘영업 재개’를 써 주세요.');
    }
    if (noticeLength > CLOSURE_NOTICE_MAX) return setError(`공지는 ${CLOSURE_NOTICE_MAX}자까지 쓸 수 있어요.`);
    setError(null);
    const datesSame = closure && closure.startDate === draft.startDate && (closure.expectedEndDate ?? '') === draft.expectedEndDate;
    if (datesSame) {
      await save(data.targetsVersion); // 공지만 수정: GET의 버전
      return;
    }
    await loadPreview(draft);
  }

  async function loadPreview(request, notice = null) {
    setBusy(true);
    try {
      const result = await previewClosure({ startDate: request.startDate, expectedEndDate: request.expectedEndDate });
      setPreview(result);
      setMode('review');
      if (notice) setMessage(notice);
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : '취소될 예약을 불러오지 못했어요.');
      if (caught instanceof ApiError && caught.code === 'conflict') refresh();
    } finally {
      setBusy(false);
    }
  }

  async function save(expectedTargetsVersion) {
    if (busy) return; // 연타 중복 저장 방지
    setBusy(true);
    setError(null);
    const request = { startDate: draft.startDate, expectedEndDate: draft.expectedEndDate || null, notice: draft.notice };
    try {
      const result = await saveClosure({ ...request, expectedTargetsVersion });
      if (result.canceledCount > 0) setMessage(`휴업 일정을 저장했어요 · 예약 ${result.canceledCount}건 취소 · ${won(result.totalRefund)} 환불. 손님에게 알림이 가요.`);
      else if (sameAsSaved(closure, request)) setMessage('이미 저장된 휴업 일정이에요. 바뀐 것이 없어요(앞서 취소된 예약은 예약 관리에서 볼 수 있어요).');
      else setMessage('휴업 일정을 저장했어요. 취소된 예약은 없어요.');
      setMode('view');
      setPreview(null);
      refresh();
    } catch (caught) {
      if (caught instanceof ApiError && caught.code === 'conflict') {
        // 그사이 예약 · 일정이 바뀜: 다시 읽고 같은 날짜로 다시 미리 본다
        setReloadCount((count) => count + 1);
        await new Promise((resolve) => setTimeout(resolve, 0));
        setBusy(false);
        await loadPreview(draft, '그사이 예약이나 휴업 일정이 바뀌었어요. 바뀐 취소 대상 · 환불액을 다시 확인해 주세요.');
        return;
      }
      // 서버가 답한 오류(400 등)만 그대로 보인다. 연결이 끊긴 오류(client.js가 status 0 ApiError로 바꿈)는 결과를 모른다
      if (caught instanceof ApiError && caught.status !== 0) {
        setError(caught.message);
        if (mode === 'review') setMode('edit');
      } else {
        // 결과를 모르는 네트워크 오류: 저장됐는지 서버에 다시 묻는다(서버는 이미 처리했을 수 있다)
        try {
          const now = await getMyClosure();
          setLoaded({ key: reloadCount, data: now, error: null });
          if (sameAsSaved(now.closure, request)) {
            setMessage('응답을 받지 못했지만 휴업 일정은 저장됐어요. 취소된 예약은 예약 관리에서 확인해 주세요.');
            setMode('view');
            onChanged?.();
          } else setError('저장하지 못했어요. 잠시 뒤 다시 시도해 주세요.');
        } catch {
          setError('연결이 끊겨 저장됐는지 확인하지 못했어요. 새로 고친 뒤 다시 확인해 주세요.');
        }
      }
    } finally {
      setBusy(false);
    }
  }

  async function decide() {
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      if (mode === 'confirm-delete') {
        await cancelClosure();
        setMessage('휴업 일정을 취소했어요. 계속 영업해요.');
      } else {
        await resumeClosure();
        setMessage('영업을 다시 시작했어요. 예약 받기 설정은 휴업 전 그대로예요.');
      }
      setMode('view');
      refresh();
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : '처리하지 못했어요.');
      if (caught instanceof ApiError && caught.code === 'conflict') {
        setMode('view');
        refresh();
      }
    } finally {
      setBusy(false);
    }
  }

  const head = (
    <div className={styles.cardHead}>
      <h2 id={`${id}-title`} className={styles.sectionTitle}>
        휴업 기간 · 공지
      </h2>
      {data && <span className={phase ? styles.stateOff : styles.stateOn}>{phase ? CLOSURE_PHASE_LABELS[phase] : data.businessStatus === 'closed' ? '운영 중단' : '휴업 일정 없음'}</span>}
    </div>
  );

  if (loading) {
    return (
      <section className={styles.card} aria-labelledby={`${id}-title`}>
        {head}
        <p role="status">휴업 일정을 불러오고 있어요.</p>
      </section>
    );
  }
  if (!data) {
    return (
      <section className={styles.card} aria-labelledby={`${id}-title`} role="alert">
        {head}
        <p>휴업 일정을 불러오지 못했어요. {loaded.error?.message}</p>
        <Button variant="secondary" onClick={() => setReloadCount((count) => count + 1)}>
          다시 불러오기
        </Button>
      </section>
    );
  }
  if (data.businessStatus === 'closed') {
    return (
      <section className={styles.card} aria-labelledby={`${id}-title`}>
        {head}
        <p className={styles.hint}>운영 중단 중에는 휴업 기간을 정하지 않아요. 운영 중단은 기간 없이 이어지고, 위의 영업 상태에서 직접 바꿔요.</p>
      </section>
    );
  }

  return (
    <section className={styles.card} aria-labelledby={`${id}-title`}>
      {head}

      {message && (
        <p className={styles.notice} role="status">
          {message}
        </p>
      )}

      {closure && mode !== 'edit' && mode !== 'review' && (
        <dl className={styles.facts}>
          <div>
            <dt>휴업 시작일</dt>
            <dd>{dateLabel(closure.startDate)}</dd>
          </div>
          <div>
            <dt>종료 예정일</dt>
            <dd>{dateLabel(closure.expectedEndDate)}</dd>
          </div>
          <div>
            <dt>공지</dt>
            <dd className={styles.preLine}>{closure.notice ?? '없음(손님에게는 기본 안내만 보여요)'}</dd>
          </div>
        </dl>
      )}

      {mode === 'view' && (
        <>
          {phase === 'scheduled' && <p className={styles.hint}>휴업이 시작되기 전에는 일정을 고치거나 취소할 수 있어요. 시작 전까지는 영업 중이라 예약 · 쿠폰 발급도 원래대로예요.</p>}
          {phase === 'active' && <p className={styles.hint}>휴업 중에는 종료 예정일과 공지를 고칠 수 있고, 언제든 직접 영업을 다시 시작할 수 있어요. 종료 예정일이 지나도 자동으로 재개되지 않아요.</p>}
          {phase === 'overdue' && <p className={styles.warning}>종료 예정일이 지났지만 자동으로 영업을 다시 시작하지 않아요. 지금은 새 예약을 받지 않으니, 영업할 준비가 되면 직접 재개해 주세요.</p>}
          {!closure && data.businessStatus === 'paused' && <p className={styles.warning}>기간 없이 휴업 중이에요(무기한). 영업할 준비가 되면 직접 재개해 주세요.</p>}
        </>
      )}

      {data.conflicts?.length > 0 && mode === 'view' && (
        <div className={styles.warning} role="note">
          <p>휴업 기간과 겹치는 확정 예약이 {data.conflicts.length}건 남아 있어요. 받을 수 없는 예약은 예약 관리에서 사유를 적어 취소해 주세요.</p>
          <ul>
            {data.conflicts.map((item) => (
              <li key={item.reservationId}>
                {DATE_TIME.format(new Date(item.startAt))} · {item.maskedName ?? '이름 없음'} · {item.partySize}명
              </li>
            ))}
          </ul>
          <Link to="/owner">예약 관리 ›</Link>
        </div>
      )}

      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}

      {mode === 'edit' && (
        <form className={styles.fieldset} onSubmit={submitEdit} noValidate>
          <label className={styles.label} htmlFor={`${id}-start`}>
            휴업 시작일
          </label>
          <input id={`${id}-start`} type="date" value={draft.startDate} min={started ? undefined : todayKey()} disabled={started} onChange={(event) => setDraft((previous) => ({ ...previous, startDate: event.target.value }))} />
          {started && <p className={styles.hint}>휴업이 시작돼 시작일은 바꿀 수 없어요.</p>}
          <label className={styles.label} htmlFor={`${id}-end`}>
            종료 예정일(선택)
          </label>
          <input id={`${id}-end`} type="date" value={draft.expectedEndDate} min={started ? todayKey() : draft.startDate} onChange={(event) => setDraft((previous) => ({ ...previous, expectedEndDate: event.target.value }))} />
          <p className={draft.expectedEndDate ? styles.hint : styles.warning}>
            {draft.expectedEndDate
              ? '종료 예정일이 지나도 자동으로 재개되지 않아요. 손님에게 다시 여는 날을 알리는 안내예요.'
              : '종료 예정일을 비우면 무기한 휴업이에요. 시작일 이후의 확정 예약이 모두 취소 대상이 돼요.'}
          </p>
          <label className={styles.label} htmlFor={`${id}-notice`}>
            공지(선택)
          </label>
          <textarea
            id={`${id}-notice`}
            rows={4}
            value={draft.notice}
            placeholder="예: 내부 공사로 잠시 쉬어요. 12월 20일에 다시 만나요."
            aria-describedby={`${id}-notice-hint`}
            onChange={(event) => setDraft((previous) => ({ ...previous, notice: event.target.value }))}
          />
          <p id={`${id}-notice-hint`} className={noticeLength > CLOSURE_NOTICE_MAX ? styles.error : styles.hint}>
            {noticeLength} / {CLOSURE_NOTICE_MAX}자 · 줄바꿈은 그대로 보여요. 비우면 손님에게 기본 안내만 보여요.
          </p>
          <div className={styles.actions}>
            <Button variant="secondary" onClick={() => setMode('view')} disabled={busy}>
              돌아가기
            </Button>
            <Button type="submit" disabled={busy}>
              {busy ? '확인 중' : '다음'}
            </Button>
          </div>
        </form>
      )}

      {mode === 'review' && preview && (
        <div className={styles.confirmBox}>
          <p>
            {dateLabel(draft.startDate)} ~ {draft.expectedEndDate ? dateLabel(draft.expectedEndDate) : '무기한'} 휴업
          </p>
          {preview.targetCount > 0 ? (
            <>
              <p className={styles.warning}>
                저장하면 확정 예약 {preview.targetCount}건이 가게 휴업으로 취소되고 예약금 {won(preview.totalRefund)}이 환불돼요. 취소 · 환불은 되돌릴 수 없어요.
                {!draft.expectedEndDate && ' 무기한 휴업이라 시작일 이후의 확정 예약이 모두 취소돼요.'}
              </p>
              <ul className={styles.targetList} aria-label="취소될 예약">
                {preview.targets.map((item) => (
                  <li key={item.reservationId}>
                    {DATE_TIME.format(new Date(item.startAt))} · {item.maskedName ?? '이름 없음'} · {item.partySize}명 · 예약금 {won(item.depositAmount)} · 예상 환불 {won(item.refundAmount)}
                  </li>
                ))}
              </ul>
            </>
          ) : (
            <p className={styles.hint}>휴업 기간에 취소될 확정 예약이 없어요.</p>
          )}
          <div className={styles.actions}>
            <Button variant="secondary" onClick={() => setMode('edit')} disabled={busy}>
              날짜 다시 고르기
            </Button>
            <Button variant={preview.targetCount > 0 ? 'danger' : 'primary'} onClick={() => save(preview.targetsVersion)} disabled={busy}>
              {busy ? '저장 중' : preview.targetCount > 0 ? `${preview.targetCount}건 취소하고 저장` : '휴업 일정 저장'}
            </Button>
          </div>
        </div>
      )}

      {(mode === 'confirm-delete' || mode === 'confirm-resume') && (
        <div className={styles.confirmBox}>
          <p className={styles.warning}>
            {mode === 'confirm-delete' ? '휴업 일정을 취소할까요? 계속 영업하고 예약을 받아요.' : '지금 영업을 다시 시작할까요? 예약 받기 설정은 휴업 전 그대로예요.'} {NOT_RESTORED}
          </p>
          <div className={styles.actions}>
            <Button variant="secondary" onClick={() => setMode('view')} disabled={busy}>
              돌아가기
            </Button>
            <Button onClick={decide} disabled={busy}>
              {busy ? '처리 중' : mode === 'confirm-delete' ? '휴업 취소하기' : '영업 재개하기'}
            </Button>
          </div>
        </div>
      )}

      {mode === 'view' && (
        <div className={styles.actions}>
          {!closure && data.businessStatus !== 'paused' && <Button onClick={startEdit}>휴업 일정 정하기</Button>}
          {phase === 'scheduled' && (
            <>
              <Button variant="secondary" onClick={() => setMode('confirm-delete')}>
                휴업 취소
              </Button>
              <Button onClick={startEdit}>일정 수정</Button>
            </>
          )}
          {started && (
            <Button variant="secondary" onClick={startEdit}>
              종료 예정일 · 공지 수정
            </Button>
          )}
          {(started || (!closure && data.businessStatus === 'paused')) && <Button onClick={() => setMode('confirm-resume')}>{phase === 'active' ? '일찍 영업 재개' : '영업 재개'}</Button>}
        </div>
      )}

      <p className={styles.hint}>휴업은 위의 &lsquo;예약 받기&rsquo; 설정과 따로예요. 휴업 중에는 새 예약 · 새 쿠폰 발급 · 추천이 멈추지만, 손님이 이미 받은 쿠폰은 그대로예요.</p>
    </section>
  );
}

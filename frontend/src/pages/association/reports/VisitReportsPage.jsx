import { useEffect, useId, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import {
  ACCEPTED_AMOUNT_MAX,
  getAssociationVisitReports,
  processVisitReportAction,
  REASON_MAX_LENGTH,
  recordVisitReportResult,
  requestOwnerCheck,
  VISIT_REPORT_RESULT_LABELS,
  VISIT_REPORT_STATUS_LABELS,
  VISIT_REPORT_TYPE_LABELS,
} from '@/api/visitReports.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import StatusMix from '@/components/StatusMix/StatusMix.jsx';
import TextField from '@/components/TextField/TextField.jsx';
import { formatDateTime, formatMonth, formatSignedWon, formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';

const PAGE_SIZE = 20;
// 상태 막대 색: 처리 전(접수 · 확인 요청 · 인정 대기)은 버건디 계열로 눈에 띄게, 처리 완료는 회색으로 물러나게
const STATUS_COLOR = { received: 'var(--color-pink-300)', owner_check_requested: 'var(--color-berry-500)', action_pending: 'var(--color-brand-700)', done: 'var(--color-gray-300)' };
// 상태별 건수: 상태마다 한 건짜리 페이지를 받아 totalElements만 쓴다(목록 API 그대로, C23)
const loadCounts = () =>
  Promise.all(FILTERS.slice(1).map((item) => getAssociationVisitReports({ status: item.value, page: 0, size: 1 }).then((page) => [item.value, page.totalElements ?? 0]))).then((pairs) => Object.fromEntries(pairs));
const FILTERS = [
  { value: null, label: '전체' },
  { value: 'received', label: '접수' },
  { value: 'owner_check_requested', label: '사장님 확인 요청' },
  { value: 'action_pending', label: '인정 · 처리 대기' },
  { value: 'done', label: '처리 완료' },
];

/**
 * A-11 신고 처리(B28, 번호 임시). 기준: 07-screens A-11, FR-STL-05 · 08 · 09, 결정 11-25 (5), CONTRACTS_API.md C23.
 * 배치는 B가 정한다(11-25 (5)): 처리되지 않은 신고가 있으면 월 정산을 확정할 수 없어 '정산' 탭 안, A-04에서 진입.
 * 신고 건마다 예약 정보만 보여 준다. 손님 이름 · 연락처는 응답에도 없다(FR-STL-08 #5).
 * B30(C24 계약 확정안, #334 댓글 11-30): 판정은 인정(인정 금액 필수) · 불인정. 인정되면 action_pending(정정 · 늦은 방문 처리 대기)이고,
 * 금액 신고를 지금 방문 금액 그대로 인정하면 바로 처리 완료. 그 달 정산이 확정되면(monthConfirmed) 읽기 전용.
 * 인정 · 처리 대기(action_pending) 신고는 상인회가 대리 처리한다(D25 POST …/action, 인정 금액으로 금액 정정 · 늦은 방문 처리).
 * 신고 없음 · 불인정 예약에는 처리 버튼이 없다(카드 자체가 action_pending일 때만). 실패(기금 부족 등)는 카드에 남기고 다시 처리할 수 있다.
 * 12-01 결정: 판정에 판단 근거(reason) 필수(인정 · 불인정 모두, 앞뒤 공백 뺀 1 ~ 1,000자). 화면 검사는 입력 편의용이고 서버(400 invalid)가 최종 기준.
 * 판단 근거(associationReason)는 상인회 응답에만 있어 이 화면에서만 보인다. 라벨은 '예약 일시'(startAt) · '정산 귀속 월'(month).
 */
export default function VisitReportsPage() {
  const [filter, setFilter] = useState(null);
  const [reloadCount, setReloadCount] = useState(0);
  const requestKey = `${filter ?? 'all'}#${reloadCount}`;
  const [result, setResult] = useState({ key: null, status: 'ready', items: [], total: 0, error: null });
  const [extra, setExtra] = useState([]);
  const [notice, setNotice] = useState(null);
  const [counts, setCounts] = useState(null); // { received, owner_check_requested, action_pending, done } | null(못 받음)
  const state = result.key === requestKey || (result.status === 'ready' && String(result.key).split('#')[0] === String(requestKey).split('#')[0]) ? result : { status: 'loading', items: [], total: 0, error: null };

  useEffect(() => {
    let active = true;
    loadCounts()
      .then((value) => active && setCounts(value))
      .catch(() => active && setCounts(null)); // 건수를 못 받아도 목록은 그대로 쓴다
    return () => {
      active = false;
    };
  }, [reloadCount]);

  useEffect(() => {
    let active = true;
    const status = requestKey.split('#')[0];
    getAssociationVisitReports({ status: status === 'all' ? undefined : status, page: 0, size: PAGE_SIZE })
      .then((page) => {
        if (active) {
          setExtra([]);
          setResult({ key: requestKey, status: 'ready', items: page.items, total: page.totalElements, error: null });
        }
      })
      .catch((error) => {
        if (active) setResult({ key: requestKey, status: 'error', items: [], total: 0, error });
      });
    return () => {
      active = false;
    };
  }, [requestKey]);

  const reload = () => setReloadCount((count) => count + 1);

  async function loadMore() {
    const shown = state.items.length + extra.length;
    const page = await getAssociationVisitReports({ status: filter ?? undefined, page: Math.floor(shown / PAGE_SIZE), size: PAGE_SIZE });
    setExtra((previous) => [...previous, ...page.items]);
  }

  const reports = [...state.items, ...extra];
  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>신고 처리</h1>
        <p className={styles.lead}>회원이 낸 '금액이 달라요' · '방문했어요' 신고를 사장님에게 확인하고 인정 여부와 인정 금액을 정해요. 허위 신고에 대한 불이익은 없어요.</p>
      </header>

      <p className={styles.warning}>
        신고는 정산 귀속 월의 월 정산을 확정하기 전에 처리해야 해요. 처리되지 않은 신고(인정 뒤 처리 대기 포함)가 있는 달은 확정할 수 없어요.{' '}
        <Link to="/association/settlement">월 정산 ›</Link>
      </p>

      {notice && (
        <p className={styles.notice} role="status">
          {notice}
        </p>
      )}

      {counts && <ReportMix counts={counts} />}

      <div className={styles.choices} role="group" aria-label="신고 상태">
        {FILTERS.map((item) => (
          <label key={item.label} className={styles.choice}>
            <input type="radio" name="report-filter" checked={filter === item.value} onChange={() => setFilter(item.value)} />
            {item.label}
            {counts && <span className={styles.chipCount}>{(item.value === null ? Object.values(counts).reduce((sum, n) => sum + n, 0) : (counts[item.value] ?? 0)).toLocaleString('ko-KR')}</span>}
          </label>
        ))}
      </div>

      {state.status === 'loading' && <p role="status">신고를 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>신고를 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={reload}>
            다시 불러오기
          </Button>
        </section>
      )}
      {state.status === 'ready' &&
        (reports.length === 0 ? (
          <p className={styles.hint}>이 상태의 신고가 없어요.</p>
        ) : (
          <ul className={styles.cards} aria-label="신고 목록(오래된 순)">
            {reports.map((report) => (
              <li key={report.id}>
                <ReportCard
                  report={report}
                  onChanged={(message) => {
                    setNotice(message);
                    reload();
                  }}
                />
              </li>
            ))}
          </ul>
        ))}
      {state.status === 'ready' && reports.length < state.total && (
        <Button variant="secondary" onClick={loadMore}>
          더 보기
        </Button>
      )}
    </main>
  );
}

/** 신고 상태별 건수 막대. 처리가 필요한 신고(접수 · 확인 요청 · 인정 대기)는 따로 한 줄로 알려 준다(월 정산 확정을 막는 것들) */
function ReportMix({ counts }) {
  const parts = FILTERS.slice(1).map((item) => ({ key: item.value, label: item.label, value: counts[item.value] ?? 0, color: STATUS_COLOR[item.value] }));
  const total = parts.reduce((sum, part) => sum + part.value, 0);
  const open = total - (counts.done ?? 0);
  return (
    <StatusMix id="report-mix" variant="donut" title="신고 상태" totalLabel="신고" total={total} unit="건" parts={parts}>
      <p className={open > 0 ? styles.mixOpen : styles.mixDone} role="status">
        {open > 0 ? `처리가 필요한 신고 ${open}건이 있어요. 모두 처리돼야 월 정산을 확정할 수 있어요.` : '처리가 필요한 신고가 없어요.'}
      </p>
    </StatusMix>
  );
}

const STATUS_TONE = { received: 'requested', owner_check_requested: 'confirmed', action_pending: 'confirmed', done: 'visited' };

/** 상태 배지: 판정 뒤에는 인정 · 불인정을 함께. 인정이어도 처리가 끝나기 전(action_pending)에는 '완료'가 아니다(C24) */
function statusLabel(report) {
  if (report.status === 'done') return `처리 완료 · ${VISIT_REPORT_RESULT_LABELS[report.result] ?? ''}`;
  return VISIT_REPORT_STATUS_LABELS[report.status] ?? report.status;
}

const parseAmount = (text) => {
  const trimmed = text.replaceAll(',', '').trim();
  if (!/^\d+$/.test(trimmed)) return null;
  const amount = Number(trimmed);
  return amount <= ACCEPTED_AMOUNT_MAX ? amount : null;
};

/** 신고 한 건: 예약 정보 · 사장님 답변과 근거, 사장님 확인 요청 · 판정(인정 + 인정 금액 / 불인정) */
function ReportCard({ report, onChanged }) {
  const id = useId();
  const [confirming, setConfirming] = useState(null); // 'valid' | 'invalid'
  const [amountText, setAmountText] = useState(report.visitAmount != null ? String(report.visitAmount) : '');
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const label = `${report.storeName} ${report.reservationNo}`;
  const trimmedReason = reason.trim();
  const action = report.type === 'amount' ? '금액 정정' : '늦은 방문 처리';
  const actionDone = report.type === 'amount' ? '금액 정정이' : '늦은 방문 처리가'; // 조사까지
  const amount = parseAmount(amountText);
  const sameAmount = report.type === 'amount' && amount !== null && amount === report.visitAmount;
  const readOnly = report.monthConfirmed;

  /** 판정 확인 단계로: 판단 근거는 인정 · 불인정 모두 필수, 인정은 금액도 */
  function start(kind) {
    if (trimmedReason.length < 1 || trimmedReason.length > REASON_MAX_LENGTH) {
      setError(`판단 근거를 1 ~ ${REASON_MAX_LENGTH.toLocaleString('ko-KR')}자로 넣어 주세요.`);
      return;
    }
    if (kind === 'valid' && amount === null) {
      setError(`인정 금액을 0 ~ ${formatWon(ACCEPTED_AMOUNT_MAX)} 사이로 넣어 주세요.`);
      return;
    }
    setError(null);
    setConfirming(kind);
  }

  async function run(kind) {
    if (busy) return; // 연타 중복 제출 방지
    setBusy(true);
    setError(null);
    try {
      if (kind === 'check') {
        await requestOwnerCheck(report.id);
        onChanged(`${label} 신고를 사장님에게 확인 요청했어요. 사장님에게 알림이 가요.`);
      } else if (kind === 'invalid') {
        await recordVisitReportResult(report.id, 'invalid', undefined, trimmedReason);
        onChanged(`${label} 신고를 불인정으로 판정했어요. 금액 · 예약은 그대로예요.`);
      } else {
        const saved = await recordVisitReportResult(report.id, 'valid', amount, trimmedReason);
        onChanged(
          saved.status === 'done'
            ? `${label} 신고를 지금 금액 그대로 인정했어요. 고칠 것이 없어 바로 처리 완료됐어요.`
            : `${label} 신고를 ${formatWon(amount)}으로 인정했어요. ${actionDone} 끝나야 처리 완료되고, 그 전에는 정산 귀속 월(${formatMonth(report.month)}) 정산을 확정할 수 없어요.`,
        );
      }
    } catch (caught) {
      if (caught instanceof ApiError && (caught.code === 'conflict' || caught.code === 'not_found')) {
        onChanged(`${label} 신고는 이미 처리됐거나 바뀌었어요. 목록을 다시 불러왔어요.`);
        return;
      }
      setError(caught instanceof ApiError ? caught.message : '처리하지 못했어요.');
      setBusy(false);
    }
  }

  return (
    <article className={styles.card}>
      <div className={styles.cardHead}>
        <h3 className={styles.cardTitle}>{VISIT_REPORT_TYPE_LABELS[report.type] ?? report.type}</h3>
        <Badge tone={STATUS_TONE[report.status] ?? 'neutral'}>{statusLabel(report)}</Badge>
      </div>
      <dl className={styles.facts}>
        <div>
          <dt>가게</dt>
          <dd>{report.storeName}</dd>
        </div>
        <div>
          <dt>예약 번호</dt>
          <dd>{report.reservationNo}</dd>
        </div>
        <div>
          <dt>예약 일시</dt>
          <dd>{formatDateTime(report.startAt)}</dd>
        </div>
        <div>
          <dt>정산 귀속 월</dt>
          <dd>
            {formatMonth(report.month)}
            {report.monthConfirmed ? ' · 확정됨' : ''}
          </dd>
        </div>
        <div>
          <dt>사장님 금액</dt>
          <dd>{report.visitAmount == null ? '방문 처리 안 됨' : formatWon(report.visitAmount)}</dd>
        </div>
        {report.acceptedAmount != null && (
          <div>
            <dt>인정 금액</dt>
            <dd>{formatWon(report.acceptedAmount)}(쿠폰 할인 전)</dd>
          </div>
        )}
        <div>
          <dt>사장님 답변</dt>
          <dd>{report.ownerReply ?? (report.status === 'received' ? '확인 요청 전' : '아직 없음')}</dd>
        </div>
        {report.ownerEvidence && (
          <div>
            <dt>사장님 근거</dt>
            <dd>{report.ownerEvidence}</dd>
          </div>
        )}
        {report.associationReason && (
          <div>
            <dt>판단 근거</dt>
            <dd>{report.associationReason}</dd>
          </div>
        )}
      </dl>

      {report.status === 'action_pending' && !readOnly && <ActionPanel report={report} label={label} action={action} actionDone={actionDone} onChanged={onChanged} />}
      {report.status === 'done' && report.result === 'valid' && (
        <p className={styles.hint}>
          {action}까지 끝났어요{report.actionCompletedAt ? `(${formatDateTime(report.actionCompletedAt)})` : ''}. 정산 귀속 월 {formatMonth(report.month)} 정산에 반영돼요.
        </p>
      )}
      {readOnly && <p className={styles.hint}>{formatMonth(report.month)} 정산이 확정돼 읽기 전용이에요.</p>}

      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      {!readOnly && report.status === 'received' && (
        <Button className={styles.cardBottom} onClick={() => run('check')} disabled={busy}>
          사장님에게 확인 요청
        </Button>
      )}
      {!readOnly &&
        report.status === 'owner_check_requested' &&
        (confirming ? (
          <div className={styles.confirmBox}>
            <p className={styles.warning}>
              {confirming === 'invalid'
                ? '불인정으로 판정할까요? 금액 · 예약은 그대로이고, 되돌릴 수 없어요.'
                : sameAmount
                  ? `지금 금액 ${formatWon(amount)} 그대로 인정할까요? 고칠 것이 없어 바로 처리 완료되고, 되돌릴 수 없어요.`
                  : `${formatWon(amount)}으로 인정할까요? 인정 뒤 ${actionDone} 끝나야 처리 완료돼요. 되돌릴 수 없어요.`}
            </p>
            <p className={styles.hint}>판단 근거: {trimmedReason}</p>
            <div className={styles.actions}>
              <Button variant="secondary" onClick={() => setConfirming(null)} disabled={busy}>
                돌아가기
              </Button>
              <Button onClick={() => run(confirming)} disabled={busy}>
                {busy ? '판정 중' : '판정하기'}
              </Button>
            </div>
          </div>
        ) : (
          <div className={styles.confirmBox}>
            <TextField
              id={`${id}-accepted`}
              label={report.type === 'amount' ? '인정 금액(원, 쿠폰 할인 전)' : '인정 금액 = 늦은 방문 처리 때 방문 금액(원, 쿠폰 할인 전)'}
              inputMode="numeric"
              value={amountText}
              onChange={(event) => setAmountText(event.target.value)}
              hint={
                report.type === 'amount'
                  ? '사장님 답변 · 근거를 보고 정해요. 지금 금액과 같으면 고칠 것 없이 바로 처리 완료돼요.'
                  : '사장님 답변 · 근거를 보고 손님이 실제로 낸 금액을 정해요.'
              }
            />
            <label htmlFor={`${id}-reason`} className={styles.label}>
              판단 근거(필수)
            </label>
            <textarea
              id={`${id}-reason`}
              rows={3}
              value={reason}
              maxLength={REASON_MAX_LENGTH}
              placeholder="예: 사장님이 보낸 카드 승인 내역으로 25,000원을 확인했어요."
              aria-describedby={`${id}-reason-hint`}
              onChange={(event) => setReason(event.target.value)}
            />
            <p id={`${id}-reason-hint`} className={styles.hint}>
              {trimmedReason.length} / {REASON_MAX_LENGTH.toLocaleString('ko-KR')}자 · 인정 · 불인정 모두 적어요. 상인회 화면에서만 보이고 사장님 · 손님에게는 보이지 않아요. 손님 이름 · 연락처는 적지 마세요.
            </p>
            <p className={styles.hint}>사장님 답변이 없어도 판정할 수 있어요. 답변이 없다고 자동으로 인정하지 않아요.</p>
            <div className={styles.actions}>
              <Button variant="secondary" onClick={() => start('invalid')}>
                불인정
              </Button>
              <Button onClick={() => start('valid')}>인정</Button>
            </div>
          </div>
        ))}
    </article>
  );
}

/**
 * 인정된 신고 대리 처리(D25): 확인 단계 → 처리. 성공하면 처리 결과(바뀐 금액 · 수수료 차액 · 정산 귀속 월)를 알리고 목록을 다시 읽는다.
 * 실패는 카드에 남긴다: 기금 부족(insufficient_balance)은 아무것도 반영되지 않아 그대로 다시 처리할 수 있고,
 * 이미 처리됐거나 상태가 바뀐 경우(conflict · not_found)는 목록을 다시 읽는다. 연타로 두 번 보내지 않는다.
 */
function ActionPanel({ report, label, action, actionDone, onChanged }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState(null);
  const amount = formatWon(report.acceptedAmount ?? 0);

  async function run() {
    if (busy) return;
    setBusy(true);
    setFailure(null);
    try {
      const result = await processVisitReportAction(report.id);
      const change =
        result.type === 'amount'
          ? result.beforeAmount === result.afterAmount
            ? `금액 ${formatWon(result.afterAmount)} 그대로(정정 없음)`
            : `금액 ${formatWon(result.beforeAmount)} → ${formatWon(result.afterAmount)}`
          : `방문 금액 ${formatWon(result.afterAmount)}으로 늦은 방문 처리`;
      const fee = result.feeDifference === 0 ? '수수료 차액 없음' : `수수료 차액 ${formatSignedWon(result.feeDifference)}`;
      onChanged(`${label} 신고 처리를 마쳤어요 · ${change} · ${fee} · 정산 귀속 월 ${formatMonth(result.settlementMonth)} 정산에 반영돼요.`);
    } catch (caught) {
      if (caught instanceof ApiError && caught.code === 'insufficient_balance') {
        setFailure(`처리하지 못했어요. ${caught.message} 아무것도 바뀌지 않았고, 기금을 채운 뒤 다시 처리할 수 있어요.`);
      } else if (caught instanceof ApiError && (caught.code === 'conflict' || caught.code === 'not_found')) {
        onChanged(`${label} 신고는 이미 처리됐거나 바뀌었어요(${caught.message}). 목록을 다시 불러왔어요.`);
        return;
      } else {
        setFailure(`처리하지 못했어요. ${caught instanceof ApiError ? caught.message : '잠시 뒤 다시 시도해 주세요.'}`);
      }
      setConfirming(false);
      setBusy(false);
    }
  }

  return (
    <div className={styles.confirmBox}>
      <p className={styles.warning}>
        인정 금액 {amount}으로 {actionDone} 끝나야 처리 완료돼요. 그 전에는 {formatMonth(report.month)} 정산을 확정할 수 없어요.
        {report.type === 'not_processed' && ' 늦은 방문 처리 때 적용 취소됐던 쿠폰은 다시 예약에 적용돼요.'}
      </p>
      {failure && (
        <p className={styles.error} role="alert">
          {failure}
        </p>
      )}
      {confirming ? (
        <>
          <p>
            {report.type === 'amount'
              ? `방문 금액을 ${formatWon(report.visitAmount ?? 0)}에서 ${amount}으로 정정할까요? 원래 기록은 두고 정정 기록과 수수료 차액이 정산 귀속 월 ${formatMonth(report.month)} 정산에 더해져요.`
              : `자동 취소된 예약을 방문 금액 ${amount}으로 늦은 방문 처리할까요? 정산 귀속 월 ${formatMonth(report.month)} 정산에 들어가요.`}{' '}
            되돌릴 수 없어요.
          </p>
          <div className={styles.actions}>
            <Button variant="secondary" onClick={() => setConfirming(false)} disabled={busy}>
              돌아가기
            </Button>
            <Button onClick={run} disabled={busy}>
              {busy ? '처리 중' : `${action} 하기`}
            </Button>
          </div>
        </>
      ) : (
        <Button onClick={() => setConfirming(true)}>{failure ? `${action} 다시 하기` : `${action} 하기`}</Button>
      )}
    </div>
  );
}

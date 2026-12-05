import { useEffect, useId, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import {
  EVIDENCE_MAX_LENGTH,
  getOwnerVisitReports,
  REPLY_MAX_LENGTH,
  replyToVisitReport,
  VISIT_REPORT_STATUS_LABELS,
  VISIT_REPORT_TYPE_LABELS,
} from '@/api/visitReports.js';
import Badge from '@/components/Badge/Badge.jsx';
import Button from '@/components/Button/Button.jsx';
import TextField from '@/components/TextField/TextField.jsx';
import { formatDateTime, formatMonth, formatWon } from '@/pages/owner/settlement/settlementFormat.js';
import styles from '@/pages/association/coupons/AssociationCoupons.module.css';
import ArrowLink from '@/components/ArrowLink/ArrowLink.jsx';

const PAGE_SIZE = 20;

/**
 * 신고 확인(B29 → B30, '예약' 탭 안, O-01에서 진입 · 11-27 (3)). 상인회의 확인 요청을 받은 신고에 답변과 근거를 남긴다.
 * 기준: 07-screens O-13, FR-STL-08 · 09, C24 계약 확정안(#334 댓글, 11-30).
 * C24 ①: 인정된 신고의 금액 정정 · 늦은 방문 처리는 상인회가 대신 한다(D25). 사장님 화면에는 처리 버튼이 없고, 진행 상태만 보여 준다.
 * 인정된 신고는 상인회 처리가 실제로 끝나야(done) '처리 완료'다. 그 달 정산이 확정되면(monthConfirmed) 읽기 전용이다.
 */
export default function OwnerReportsPage() {
  const [reloadCount, setReloadCount] = useState(0);
  const [result, setResult] = useState({ key: null, status: 'ready', items: [], total: 0, error: null });
  const [extra, setExtra] = useState([]);
  const [notice, setNotice] = useState(null);
  const state = result.key === reloadCount || (result.key != null && result.status === 'ready') ? result : { status: 'loading', items: [], total: 0, error: null };

  useEffect(() => {
    let active = true;
    getOwnerVisitReports({ page: 0, size: PAGE_SIZE })
      .then((page) => {
        if (active) {
          setExtra([]);
          setResult({ key: reloadCount, status: 'ready', items: page.items, total: page.totalElements, error: null });
        }
      })
      .catch((error) => {
        if (active) setResult({ key: reloadCount, status: 'error', items: [], total: 0, error });
      });
    return () => {
      active = false;
    };
  }, [reloadCount]);

  const changed = (message) => {
    setNotice(message);
    setReloadCount((count) => count + 1);
  };

  async function loadMore() {
    const shown = state.items.length + extra.length;
    const page = await getOwnerVisitReports({ page: Math.floor(shown / PAGE_SIZE), size: PAGE_SIZE });
    setExtra((previous) => [...previous, ...page.items]);
  }

  const reports = [...state.items, ...extra];
  return (
    <main className={styles.page}>
      <header className={styles.intro}>
        <h1 className={styles.title}>신고 확인</h1>
        <p className={styles.lead}>
          손님이 낸 신고를 상인회가 확인해 달라고 보낸 것이에요. 답변과 근거를 남기면 상인회가 보고 인정 여부를 정하고, 인정되면 금액 정정 · 늦은 방문 처리도 상인회가 해요.
        </p>
      </header>
      <nav className={styles.toolbar} aria-label="예약 관리 바로가기">
        <ArrowLink to="/owner">오늘 예약 보기</ArrowLink>
      </nav>

      {notice && (
        <p className={styles.notice} role="status">
          {notice}
        </p>
      )}

      {state.status === 'loading' && <p role="status">신고를 불러오고 있어요.</p>}
      {state.status === 'error' && (
        <section className={styles.card} role="alert">
          <p>신고를 불러오지 못했어요. {state.error?.message}</p>
          <Button variant="secondary" onClick={() => setReloadCount((count) => count + 1)}>
            다시 불러오기
          </Button>
        </section>
      )}
      {state.status === 'ready' &&
        (reports.length === 0 ? (
          <p className={styles.hint}>확인 요청을 받은 신고가 없어요.</p>
        ) : (
          <ul className={styles.cards} aria-label="확인 요청을 받은 신고(최근 순)">
            {reports.map((report) => (
              <li key={report.id}>
                <ReportCard report={report} onChanged={changed} />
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

const STATUS_TONE = { owner_check_requested: 'requested', action_pending: 'confirmed', done: 'visited' };

/** 상태 배지: 판정 뒤에는 인정 · 불인정을 함께. 인정이어도 상인회 처리가 끝나기 전(action_pending)에는 '완료'가 아니다 */
function statusLabel(report) {
  if (report.status === 'done') return report.result === 'invalid' ? '처리 완료 · 불인정' : '처리 완료 · 인정';
  return VISIT_REPORT_STATUS_LABELS[report.status] ?? report.status;
}

function ReportCard({ report, onChanged }) {
  // 조사까지 붙인 처리 이름(금액 정정을 / 늦은 방문 처리를)
  const action = report.type === 'amount' ? { object: '금액 정정을', subject: '금액 정정이' } : { object: '늦은 방문 처리를', subject: '늦은 방문 처리가' };
  return (
    <article className={styles.card}>
      <div className={styles.cardHead}>
        <h3 className={styles.cardTitle}>{VISIT_REPORT_TYPE_LABELS[report.type] ?? report.type}</h3>
        <Badge tone={STATUS_TONE[report.status] ?? 'neutral'}>{statusLabel(report)}</Badge>
      </div>
      <dl className={styles.facts}>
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
          <dt>내가 넣은 금액</dt>
          <dd>{report.visitAmount == null ? '방문 처리 안 됨(자동 취소)' : formatWon(report.visitAmount)}</dd>
        </div>
        {report.acceptedAmount != null && (
          <div>
            <dt>인정 금액</dt>
            <dd>{formatWon(report.acceptedAmount)}(쿠폰 할인 전)</dd>
          </div>
        )}
        <div>
          <dt>내 답변</dt>
          <dd>{report.ownerReply ?? '아직 없음'}</dd>
        </div>
        {report.ownerEvidence && (
          <div>
            <dt>내 근거</dt>
            <dd>{report.ownerEvidence}</dd>
          </div>
        )}
      </dl>

      {report.status === 'owner_check_requested' && !report.monthConfirmed && <ReplyForm report={report} onChanged={onChanged} />}
      {report.status === 'action_pending' && (
        <p className={styles.warning}>
          상인회가 인정했어요. 상인회가 인정 금액으로 {action.object} 하면 처리가 끝나고 정산 귀속 월 {formatMonth(report.month)} 정산에 반영돼요. 사장님이 따로 할 일은 없어요.
        </p>
      )}
      {report.status === 'done' && report.result === 'valid' && (
        <p className={styles.hint}>
          인정된 신고의 {action.subject} 끝났어요{report.actionCompletedAt ? `(${formatDateTime(report.actionCompletedAt)})` : ''}. 정산 귀속 월 {formatMonth(report.month)} 정산에 반영돼요.
        </p>
      )}
      {report.status === 'done' && report.result === 'invalid' && <p className={styles.hint}>상인회가 불인정으로 판정했어요. 금액 · 예약은 그대로예요.</p>}
      {report.monthConfirmed && <p className={styles.hint}>{formatMonth(report.month)} 정산이 확정돼 이 신고는 더 바꿀 수 없어요.</p>}
    </article>
  );
}

/** 사장님 답변(1 ~ 200자, 필수)과 근거(1000자까지, 선택). 확인 요청인 동안 다시 보내면 둘 다 고쳐 쓴다(C24). 상인회가 판정할 때 본다 */
function ReplyForm({ report, onChanged }) {
  const id = useId();
  const [reply, setReply] = useState(report.ownerReply ?? '');
  const [evidence, setEvidence] = useState(report.ownerEvidence ?? '');
  const [error, setError] = useState(null);
  const [busy, setBusy] = useState(false);
  const trimmedEvidence = evidence.trim();

  async function submit(event) {
    event.preventDefault();
    if (busy) return; // 연타 중복 제출 방지
    const trimmed = reply.trim();
    if (trimmed.length < 1 || trimmed.length > REPLY_MAX_LENGTH) {
      setError(`답변을 1 ~ ${REPLY_MAX_LENGTH}자로 넣어 주세요.`);
      return;
    }
    if (trimmedEvidence.length > EVIDENCE_MAX_LENGTH) {
      setError(`근거는 ${EVIDENCE_MAX_LENGTH}자까지 넣을 수 있어요.`);
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await replyToVisitReport(report.id, trimmed, trimmedEvidence);
      onChanged(`${report.reservationNo} 신고에 답변${trimmedEvidence ? '과 근거' : ''}를 남겼어요. 상인회가 보고 인정 여부를 정해요.`);
    } catch (caught) {
      if (caught instanceof ApiError && (caught.code === 'conflict' || caught.code === 'not_found')) {
        onChanged(`${report.reservationNo} 신고는 이미 판정됐어요. 목록을 다시 불러왔어요.`);
        return;
      }
      setError(caught instanceof ApiError ? caught.message : '답변을 남기지 못했어요.');
      setBusy(false);
    }
  }

  return (
    <form className={styles.confirmBox} onSubmit={submit} noValidate>
      <TextField
        id={`${id}-reply`}
        label={report.ownerReply ? '답변 고치기' : '답변'}
        value={reply}
        maxLength={REPLY_MAX_LENGTH}
        onChange={(event) => setReply(event.target.value)}
        hint={`상인회가 판정할 때 봐요. ${REPLY_MAX_LENGTH}자까지, 판정 전까지 고칠 수 있어요.`}
      />
      <label htmlFor={`${id}-evidence`} className={styles.label}>
        근거(선택)
      </label>
      <textarea
        id={`${id}-evidence`}
        rows={3}
        value={evidence}
        maxLength={EVIDENCE_MAX_LENGTH}
        placeholder="예: 카드 승인 내역 11/20 19:12 25,000원"
        aria-describedby={`${id}-evidence-hint`}
        onChange={(event) => setEvidence(event.target.value)}
      />
      <p id={`${id}-evidence-hint`} className={styles.hint}>
        {trimmedEvidence.length} / {EVIDENCE_MAX_LENGTH}자 · 영수증 · 승인 내역처럼 확인할 수 있는 내용을 적어 주세요. 손님 이름 · 연락처는 적지 마세요.
      </p>
      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      <Button type="submit" disabled={busy}>
        {busy ? '보내는 중' : report.ownerReply ? '답변 고치기' : '답변 보내기'}
      </Button>
    </form>
  );
}

import styles from './ClosureNotice.module.css';
import { resolveClosureNotice } from './closureNotice.js';

/**
 * variant: 'sheet'(가게 시트 · 예약 화면 위의 한 칸) | 'compact'(예약 상세 같은 좁은 곳, 라벨 + 기간만).
 * 공지는 글자 그대로 보이고(HTML로 해석하지 않는다) 줄바꿈만 살린다. 최대 500자.
 */
export default function ClosureNotice({ businessStatus, closure, variant = 'sheet' }) {
  const view = resolveClosureNotice(businessStatus, closure);
  if (!view) return null;
  const compact = variant === 'compact';
  return (
    <div className={`${styles.box} ${styles[`tone_${view.key}`] ?? ''} ${compact ? styles.compact : ''}`} role="status">
      <div className={styles.label}>{view.label}</div>
      {view.period && <div className={styles.period}>{view.period}</div>}
      {!compact && <div className={styles.detail}>{view.detail}</div>}
      {!compact && view.notice && (
        <div className={styles.notice}>
          <span className={styles.noticeHead}>사장님 공지</span>
          <p className={styles.noticeBody}>{view.notice}</p>
        </div>
      )}
    </div>
  );
}

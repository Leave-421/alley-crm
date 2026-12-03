import styles from './StatusMix.module.css';

/**
 * 구성 비율 카드: 제목 + 전체 수 + 한 줄 막대(칸 사이 2px 틈) + 범례(이름 · 수 · 비율).
 * 고객 등급 분포(O-04) · 신고 상태(A-11)처럼 '전체를 몇 가지로 나눈 수'를 한눈에 보여 줄 때 쓴다.
 * parts: [{ key, label, value, color }] — value가 0인 칸은 막대에서 빠지고 범례에만 남는다. total이 0이면 그리지 않는다.
 * 막대는 보조이고 숫자는 범례에 모두 있다(색만으로 읽지 않음, NFR-11).
 */
export default function StatusMix({ id, title, totalLabel, total, unit = '명', parts, children }) {
  if (!total) return null;
  return (
    <section className={styles.mix} aria-labelledby={id}>
      <div className={styles.head}>
        <h2 id={id} className={styles.title}>
          {title}
        </h2>
        <span className={styles.total}>
          {totalLabel} <strong>{total.toLocaleString('ko-KR')}</strong>
          {unit}
        </span>
      </div>
      <div className={styles.stack} aria-hidden="true">
        {parts
          .filter((part) => part.value > 0)
          .map((part) => (
            <span key={part.key} style={{ flexGrow: part.value, background: part.color }} />
          ))}
      </div>
      <ul className={styles.legend}>
        {parts.map((part) => (
          <li key={part.key}>
            <span className={styles.swatch} style={{ background: part.color }} aria-hidden="true" />
            {part.label}
            <strong>
              {part.value.toLocaleString('ko-KR')}
              {unit}
            </strong>
            <span className={styles.share}>{Math.round((part.value / total) * 100)}%</span>
          </li>
        ))}
      </ul>
      {children}
    </section>
  );
}

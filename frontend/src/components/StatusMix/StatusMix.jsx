import styles from './StatusMix.module.css';

/**
 * 구성 비율 카드: 제목 + 전체 수 + 그림 + 범례(이름 · 수 · 비율).
 * 고객 등급 분포(O-04) · 신고 상태(A-11)처럼 '전체를 몇 가지로 나눈 수'를 한눈에 보여 줄 때 쓴다.
 * parts: [{ key, label, value, color }]. total이 0이면 그리지 않는다.
 * variant: 'columns'(칸별 세로 막대, 막대 위에 수) | 'donut'(도넛 + 가운데 전체 수, 옆에 범례).
 * 그림은 보조이고 숫자는 늘 같이 적는다(색만으로 읽지 않음, NFR-11).
 */
export default function StatusMix({ id, title, totalLabel, total, unit = '명', parts, variant = 'columns', children }) {
  if (!total) return null;
  const count = (value) => `${value.toLocaleString('ko-KR')}${unit}`;
  const share = (value) => `${Math.round((value / total) * 100)}%`;
  return (
    <section className={styles.mix} aria-labelledby={id}>
      <div className={styles.head}>
        <h2 id={id} className={styles.title}>
          {title}
        </h2>
        {variant === 'columns' && (
          <span className={styles.total}>
            {totalLabel} <strong>{total.toLocaleString('ko-KR')}</strong>
            {unit}
          </span>
        )}
      </div>

      {variant === 'donut' ? (
        <div className={styles.donutRow}>
          <Donut parts={parts} total={total}>
            <strong>{total.toLocaleString('ko-KR')}</strong>
            <span>
              {totalLabel}({unit})
            </span>
          </Donut>
          <ul className={styles.legend}>
            {parts.map((part) => (
              <li key={part.key}>
                <span className={styles.swatch} style={{ background: part.color }} aria-hidden="true" />
                <span className={styles.legendName}>{part.label}</span>
                <strong>{count(part.value)}</strong>
                <span className={styles.share}>{part.shareText ?? share(part.value)}</span>
              </li>
            ))}
          </ul>
        </div>
      ) : (
        <ul className={styles.columns}>
          {parts.map((part) => (
            <li key={part.key}>
              <strong className={styles.columnValue}>{count(part.value)}</strong>
              <span className={styles.share}>{share(part.value)}</span>
              <span className={styles.columnTrack} aria-hidden="true">
                <span style={{ height: `${Math.max(part.value > 0 ? 4 : 0, (part.value / Math.max(...parts.map((item) => item.value))) * 100)}%`, background: part.color }} />
              </span>
              <span className={styles.columnLabel}>
                <span className={styles.swatch} style={{ background: part.color }} aria-hidden="true" />
                {part.label}
              </span>
            </li>
          ))}
        </ul>
      )}
      {children}
    </section>
  );
}

/** 도넛: 조각 사이 2px 틈(둘레 100 기준 1.2), 가운데에 children */
function Donut({ parts, total, children }) {
  const shown = parts.filter((part) => part.value > 0);
  const gap = shown.length > 1 ? 1.2 : 0;
  // 조각 시작 위치(둘레 100 기준) = 앞 조각들의 합
  const starts = parts.map((_, index) => (parts.slice(0, index).reduce((sum, part) => sum + part.value, 0) / total) * 100);
  return (
    <div className={styles.donut}>
      <svg viewBox="0 0 42 42" aria-hidden="true">
        <circle className={styles.donutTrack} cx="21" cy="21" r="15.915" />
        {parts.map((part, index) => {
          const length = (part.value / total) * 100;
          const offset = starts[index];
          if (part.value === 0) return null;
          const drawn = Math.max(0.5, length - gap);
          return <circle key={part.key} className={styles.donutPart} cx="21" cy="21" r="15.915" stroke={part.color} strokeDasharray={`${drawn} ${100 - drawn}`} strokeDashoffset={25 - offset} />;
        })}
      </svg>
      <p className={styles.donutCenter}>{children}</p>
    </div>
  );
}

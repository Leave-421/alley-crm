import dash from './Dashboard.module.css';

/**
 * 핵심 숫자 타일 하나(상인회 대시보드 A-01 · 사장님 예약 · 취소 분석 O-14 공용). <ul className={dash.kpis}> 안에 둔다.
 * value가 null이면 숨긴 · 없는 값(empty 문구, 예: '5명 미만')을 작게 흐리게 보여 준다. head는 라벨 옆 작은 조작(달 넘기기 등).
 * accent로 타일 모양을 바꿔 한 줄에 같은 칸만 늘어서 보이지 않게 한다:
 *   'hero' = 짙은 바탕 강조(돈) · 'count' = 옅은 바탕(건수) · 'alert' = 경고 톤(취소율). 없으면 기본.
 * visual은 숫자 아래 작은 보조 그림(KpiMeter · KpiPeople). 지표 성격에 맞을 때만 넣고, 숫자가 늘 같이 있다.
 */
export default function Kpi({ label, head, value, empty, note, accent, visual }) {
  return (
    <li className={accent ? `${dash.kpi} ${dash[`kpi_${accent}`] ?? ''}` : dash.kpi}>
      <div className={dash.kpiHead}>
        <span className={dash.kpiLabel}>{label}</span>
        {head}
      </div>
      <div className={dash.kpiMain}>
        <span className={value == null ? `${dash.kpiValue} ${dash.hidden}` : dash.kpiValue}>{value ?? empty}</span>
      </div>
      {value != null && visual}
      <span className={dash.kpiNote}>{note}</span>
    </li>
  );
}

/** 한 줄 막대: 전체 중 일부(0 ~ 1). 예: 표시된 제안 중 확정 */
export function KpiMeter({ rate, label }) {
  return (
    <span className={dash.kpiMeter} role="img" aria-label={label}>
      <span style={{ width: `${Math.max(1.5, Math.min(1, rate) * 100)}%` }} />
    </span>
  );
}

/** 사람 점 10개 + 옆에 '10명 중 N명이 다시 왔어요'(반올림). 글이 같이 있어 점만으로 읽지 않는다 */
export function KpiPeople({ rate }) {
  const filled = Math.round(Math.min(1, rate) * 10);
  return (
    <span className={dash.kpiPeople}>
      <span className={dash.kpiDots} aria-hidden="true">
        {Array.from({ length: 10 }, (_, index) => (
          <span key={index} className={index < filled ? dash.kpiPersonOn : undefined} />
        ))}
      </span>
      <small>10명 중 {filled}명이 다시 왔어요</small>
    </span>
  );
}

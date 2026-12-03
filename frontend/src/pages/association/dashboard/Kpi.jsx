import dash from './Dashboard.module.css';

/**
 * 핵심 숫자 타일 하나(상인회 대시보드 A-01 · 사장님 예약 · 취소 분석 O-14 공용). <ul className={dash.kpis}> 안에 둔다.
 * value가 null이면 숨긴 · 없는 값(empty 문구, 예: '5명 미만')을 작게 흐리게 보여 준다. head는 라벨 옆 작은 조작(달 넘기기 등).
 * meter(0 ~ 1)를 주면 비율을 값 아래 가는 게이지로도 보여 준다(숫자가 늘 같이 있어 게이지는 보조). tone='alert'는 낮을수록 좋은 비율(취소율)용.
 */
export default function Kpi({ label, head, value, empty, note, meter, tone }) {
  return (
    <li className={dash.kpi}>
      <div className={dash.kpiHead}>
        <span className={dash.kpiLabel}>{label}</span>
        {head}
      </div>
      <span className={value == null ? `${dash.kpiValue} ${dash.hidden}` : dash.kpiValue}>{value ?? empty}</span>
      {meter != null && value != null && (
        <span className={tone === 'alert' ? `${dash.kpiMeter} ${dash.kpiMeterAlert}` : dash.kpiMeter} aria-hidden="true">
          <span style={{ width: `${Math.max(2, Math.min(100, meter * 100))}%` }} />
        </span>
      )}
      <span className={dash.kpiNote}>{note}</span>
    </li>
  );
}

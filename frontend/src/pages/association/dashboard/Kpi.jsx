import dash from './Dashboard.module.css';

/**
 * 핵심 숫자 타일 하나(상인회 대시보드 A-01 · 사장님 예약 · 취소 분석 O-14 공용). <ul className={dash.kpis}> 안에 둔다.
 * value가 null이면 숨긴 · 없는 값(empty 문구, 예: '5명 미만')을 작게 흐리게 보여 준다. head는 라벨 옆 작은 조작(달 넘기기 등).
 */
export default function Kpi({ label, head, value, empty, note }) {
  return (
    <li className={dash.kpi}>
      <div className={dash.kpiHead}>
        <span className={dash.kpiLabel}>{label}</span>
        {head}
      </div>
      <span className={value == null ? `${dash.kpiValue} ${dash.hidden}` : dash.kpiValue}>{value ?? empty}</span>
      <span className={dash.kpiNote}>{note}</span>
    </li>
  );
}

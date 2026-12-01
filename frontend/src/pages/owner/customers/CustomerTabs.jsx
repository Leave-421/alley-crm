import { NavLink } from 'react-router';
import styles from './CustomerTabs.module.css';

/**
 * 하단 탭 '고객' 안의 화면 탭: O-04 고객 목록 · O-06 세그먼트 분석(07-screens O-04 · O-06 '같은 화면의 탭')
 * · O-14 예약 · 취소 분석(B25, O-04에서 진입 · O-04 · O-06으로 이동)
 */
export default function CustomerTabs() {
  const className = ({ isActive }) => (isActive ? `${styles.tab} ${styles.active}` : styles.tab);
  return (
    <nav className={styles.tabs} aria-label="고객 화면">
      <NavLink to="/owner/customers" end className={className}>
        고객 목록
      </NavLink>
      <NavLink to="/owner/customers/segments" className={className}>
        세그먼트 분석
      </NavLink>
      <NavLink to="/owner/customers/reservation-stats" className={className}>
        예약 · 취소 분석
      </NavLink>
    </nav>
  );
}

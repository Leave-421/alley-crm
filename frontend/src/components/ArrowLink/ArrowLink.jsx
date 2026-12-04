import { Link } from 'react-router';
import Chevron from '@/components/Chevron/Chevron.jsx';
import styles from './ArrowLink.module.css';

/**
 * 다른 화면으로 가는 바로가기(예: '가게 정보 ›'). 밑줄 글자 대신 알약 모양 + 끝의 동그란 화살표로 보여
 * 눌러도 되는 곳임이 바로 보이게 한다. 문장 속 링크가 아니라 줄로 늘어놓는 바로가기용이다.
 */
export default function ArrowLink({ to, children }) {
  return (
    <Link to={to} className={styles.link}>
      <span>{children}</span>
      <span className={styles.arrow}>
        <Chevron />
      </span>
    </Link>
  );
}

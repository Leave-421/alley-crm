import { useContext } from 'react';
import { StoreDetailContext } from './storeDetailContext.js';
import styles from './StoreDetailPanel.module.css';

/**
 * 가게 이름 — 내 예약에서는 눌러서 읽기 전용 가게 상세(B35)를 연다. 상세를 열 수 없는 화면에서는 글자 그대로.
 * target = { storeId, name, category }
 */
export default function StoreNameButton({ target, className }) {
  const open = useContext(StoreDetailContext);
  if (!open || !target.storeId) return <span className={className}>{target.name}</span>;
  return (
    <button type="button" className={`${styles.storeLink} ${className ?? ''}`} aria-haspopup="dialog" aria-label={`${target.name} 가게 정보 보기`} onClick={(event) => open(target, event.currentTarget)}>
      {target.name}
    </button>
  );
}

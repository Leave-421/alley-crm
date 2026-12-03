import BuildingFace from './BuildingFace.jsx';
import styles from './StoreThumb.module.css';

/**
 * 가게 썸네일: 골목에서 보이는 그 건물 정면(실제 가게 이름 간판)의 아래쪽(가게 입구)을 둥근 칸에 잘라 보여 준다.
 * facadeImages = useFacadeImages()의 Map. 그림이 없으면(목록 로딩 전) 가게 이름 첫 글자 자리표시.
 * size = 한 변(px). 그림 전체 폭은 size로 맞추고 아래(땅)에 붙여 위쪽이 잘린다.
 */
export default function StoreThumb({ store, facadeImages, size = 64, className }) {
  const building = facadeImages?.get(store.id);
  return (
    <span className={className ? `${styles.thumb} ${className}` : styles.thumb} style={{ width: size, height: size }} aria-hidden="true">
      {building ? <BuildingFace building={building} name={store.name} width={size} /> : <span className={styles.placeholder}>{[...store.name][0]}</span>}
    </span>
  );
}

import { useState } from 'react';
import styles from './StoreMenuSection.module.css';
import { menuLabel } from './menuLabel.js';

/** 안내 가격: null · undefined는 등록 안 한 것이라 생략하고, 0은 등록된 가격(무료)이다 */
function priceText(price) {
  if (price == null) return null;
  return `${Number(price).toLocaleString('ko-KR')}원`;
}

/** 메뉴 사진: 주소가 없거나 불러오기에 실패하면 사진 칸만 빼고 메뉴 글자는 그대로 둔다 */
function MenuPhoto({ url }) {
  const [failed, setFailed] = useState(false);
  if (!url || failed) return null;
  return <img className={styles.photo} src={url} alt="" loading="lazy" decoding="async" onError={() => setFailed(true)} />;
}

/**
 * 가게 시트의 대표 메뉴 · 상품 · 서비스(A35, FR-STO-02 #10~#11). 조회만 한다.
 * items = [{ name, price, imageUrl }](GET /stores/{storeId}/menu-items, 서버 순서 그대로). 비어 있으면 영역 전체를 숨긴다.
 * 제목은 업종에 맞춘다(category → menuLabel: 메뉴 · 상품 · 체험).
 * 가게 정면 사진(StorePhoto)과 달리 작은 사진을 메뉴 글자 옆에 둬서 구분한다. 사진이 없는 메뉴는 글자만 보인다.
 */
export default function StoreMenuSection({ items, category }) {
  if (!items?.length) return null;
  return (
    <section className={styles.section} aria-labelledby="sheet-menu-title">
      <div id="sheet-menu-title" className={styles.title}>
        {menuLabel(category).label}
      </div>
      <ul className={styles.list}>
        {items.map((item, index) => {
          const price = priceText(item.price);
          return (
            // 서버가 메뉴 ID를 주지 않아 순서 + 이름으로 구분한다(같은 이름이 둘이어도 겹치지 않게)
            <li key={`${index}:${item.name}`} className={styles.item}>
              <MenuPhoto url={item.imageUrl} />
              <span className={styles.name}>{item.name}</span>
              {price && <span className={styles.price}>{price}</span>}
            </li>
          );
        })}
      </ul>
      <p className={styles.note}>가격은 안내용이에요. 실제 가격은 가게에서 달라질 수 있어요.</p>
    </section>
  );
}

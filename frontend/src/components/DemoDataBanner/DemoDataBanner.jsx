import styles from './DemoDataBanner.module.css';

/**
 * 모든 화면 맨 위에 시연 데이터임을 표시한다(NFR-10, 07-screens 「모든 화면 공통」).
 * 화면 구역(랜드마크) 밖에 글이 남지 않게 이름 붙은 구역으로 둔다. header로 감싸면 화면 머리말과 머리말 구역이 두 개가 되어 region으로 둔다.
 */
export default function DemoDataBanner() {
  return (
    <div className={styles.banner} role="region" aria-label="시연 데이터 안내">
      시연 데이터 · 실제 가게·결제와 무관합니다
    </div>
  );
}

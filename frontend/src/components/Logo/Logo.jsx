import mark from '@/assets/brand/logo-mark.png';
import markLight from '@/assets/brand/logo-mark-light.png';
import wordmark from '@/assets/brand/logo-wordmark.png';
import wordmarkLight from '@/assets/brand/logo-wordmark-light.png';
import styles from './Logo.module.css';

/**
 * 로코리 로고(핀 + 글자). 크기는 CSS 변수 --logo-height(핀 높이) 한 값으로 정하고 글자는 비율로 따라간다.
 * tone: 'dark'(밝은 바탕 위, 기본) · 'light'(어두운 바탕 위 — 어두운 버건디 부분을 크림색으로 바꾼 사본).
 * stacked: 핀을 위에, 글자를 그 아래에 두는 세로 배치(기본은 핀 옆에 글자).
 * 이미지는 장식이라 alt를 비우고, 묶음에 '로코리'라는 이름을 단다.
 */
export default function Logo({ className = '', tone = 'dark', stacked = false }) {
  const onDark = tone === 'light';
  return (
    <span className={[styles.logo, stacked && styles.stacked, className].filter(Boolean).join(' ')} role="img" aria-label="로코리">
      <img src={onDark ? markLight : mark} alt="" className={styles.mark} />
      <img src={onDark ? wordmarkLight : wordmark} alt="" className={styles.wordmark} />
    </span>
  );
}

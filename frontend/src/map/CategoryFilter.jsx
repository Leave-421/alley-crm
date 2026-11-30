import { CATEGORY_LABELS } from './storeCatalog.js';
import chip from './chip.module.css';
import styles from './CategoryFilter.module.css';

const QUICK_CATEGORIES = Object.freeze(['restaurant', 'cafe', 'dessert']); // 빠른 칩(전체 · 음식점 · 카페 · 디저트)
const ALL_CATEGORIES = Object.keys(CATEGORY_LABELS); // 필터 시트의 8개 업종

/** 칩 클래스: 켜짐은 목업 chip.on, 꺼짐은 흰 바탕(건물 사진 위라 반투명이면 글자가 묻힌다) */
const chipClass = (on) => `${chip.chip} ${on ? chip.on : styles.plain}`;

/** 업종 하나를 켜고 끈다. 빈 목록 = '전체'(다른 선택과 배타적) */
const toggle = (selected, category) => (selected.includes(category) ? selected.filter((item) => item !== category) : [...selected, category]);

/**
 * 업종 빠른 칩 + 필터 버튼(FR-MAP-04, A2). 고른 업종(selected, 빈 목록이면 전체)만 바꾸고, 건물 표시(채도)는 골목 그림이 한다.
 * 필터를 적용해도 추천 후보 · 순위는 바꾸지 않는다(추천 요청에 업종을 넣지 않음).
 */
export function CategoryChips({ selected, onChange, onOpenFilter }) {
  const extra = selected.filter((category) => !QUICK_CATEGORIES.includes(category)).length;
  return (
    <div className={styles.chips} role="group" aria-label="업종">
      <button type="button" aria-pressed={selected.length === 0} className={chipClass(selected.length === 0)} onClick={() => onChange([])}>
        전체
      </button>
      {QUICK_CATEGORIES.map((category) => {
        const on = selected.includes(category);
        return (
          <button key={category} type="button" aria-pressed={on} className={chipClass(on)} onClick={() => onChange(toggle(selected, category))}>
            {CATEGORY_LABELS[category]}
          </button>
        );
      })}
      <button type="button" className={chipClass(extra > 0)} onClick={onOpenFilter} aria-haspopup="dialog">
        필터{extra > 0 ? ` +${extra}` : ''}
      </button>
    </div>
  );
}

/** 필터 시트: 8개 업종 다중 선택, 업종별 숫자는 권역의 실제 참여 가게 수(stores = 권역 가게 전체) */
export function CategoryFilterSheet({ stores, selected, onChange, onClose }) {
  const counts = Object.fromEntries(ALL_CATEGORIES.map((category) => [category, stores.filter((store) => store.category === category).length]));
  return (
    <div className={styles.sheet} role="dialog" aria-label="업종 필터">
      <div className={styles.head}>
        <b>업종 필터</b>
        <span className={styles.cap}>여러 개 고를 수 있어요 · 숫자는 이 권역 참여 가게 수</span>
      </div>
      <div className={styles.grid}>
        <button type="button" aria-pressed={selected.length === 0} className={selected.length === 0 ? `${styles.option} ${styles.optionOn}` : styles.option} onClick={() => onChange([])}>
          전체 <span className={styles.num}>{stores.length}</span>
        </button>
        {ALL_CATEGORIES.map((category) => {
          const on = selected.includes(category);
          return (
            <button key={category} type="button" aria-pressed={on} className={on ? `${styles.option} ${styles.optionOn}` : styles.option} onClick={() => onChange(toggle(selected, category))}>
              {CATEGORY_LABELS[category]} <span className={styles.num}>{counts[category]}</span>
            </button>
          );
        })}
      </div>
      <button type="button" className={styles.close} onClick={onClose}>
        닫기
      </button>
    </div>
  );
}

import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router';
import { getTodayCourses, recordCoursePreview } from '@/api/todayCourses.js';
import { RECOMMENDATION_BADGE_LABELS } from '@/api/recommendations.js';
import StoreThumb from '@/map/StoreThumb.jsx';
import { useFacadeImages } from '@/map/useFacadeImages.js';
import { ALLEY_LABELS, CATEGORY_LABELS } from '@/map/storeCatalog.js';
import { loadRegionId } from '@/map/useStores.js';
import styles from './TodayCourses.module.css';

// CONTRACTS.md 「3」 timeBand → 목업 제목('오늘 저녁 코스')
const TIME_BAND_LABELS = Object.freeze({ night: '새벽', morning: '아침', lunch: '점심', afternoon: '오후', evening: '저녁', late: '밤' });
const TODAY = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'long' });

/**
 * 오늘의 코스(G-14, A20 · FR-CRS-11 · 12 · 13). 홈의 맨 위 주인공이다 — 손님이 가장 먼저 눌러 예약으로 들어가는 길.
 * 1번 코스는 큰 카드(가게 썸네일 3곳을 순서대로 잇고 한 곳씩 눌러 가게 상세로 · '첫 가게부터 예약하기'), 2 · 3번은 작은 줄.
 * '방문 데이터 기반' 배지, 쿠폰 참여 가게 수. 손님 수는 응답에도 화면에도 없다. 코스가 없으면(또는 못 불러오면) 영역을 숨긴다.
 * 그린 뒤 코스마다 노출(impression), 코스 안 어디를 눌러도 클릭(click)을 기록하고 누른 가게가 있는 골목(G-01)에서 그 가게 상세를 연다(FR-CRS-13).
 * 도보 정보는 응답에 없어(FR-MAP-08, 경로 결과 없음) '확인되지 않음'으로 둔다 — 직선거리를 보행 거리처럼 보여주지 않는다.
 */
export default function TodayCourses() {
  const navigate = useNavigate();
  const facadeImages = useFacadeImages();
  const [courses, setCourses] = useState(null); // 응답 | null(숨김)

  useEffect(() => {
    let active = true;
    loadRegionId()
      .then((regionId) => (regionId ? getTodayCourses(regionId) : null))
      .then((data) => active && setCourses(data))
      .catch((error) => {
        console.warn('오늘의 코스를 불러오지 못해 영역을 숨겨요.', error);
        if (active) setCourses(null);
      });
    return () => {
      active = false;
    };
  }, []);

  const items = courses?.items ?? [];

  // 카드를 그린 뒤 코스마다 노출 한 번(FR-CRS-07 #4). 기록 실패는 화면에 영향 없음
  useEffect(() => {
    for (const course of courses?.items ?? []) {
      recordCoursePreview({ type: 'impression', storeIds: course.stores.map((store) => store.id), dayType: courses.dayType, timeBand: courses.timeBand }).catch((error) =>
        console.warn('오늘의 코스 노출 기록 실패', error),
      );
    }
  }, [courses]);

  if (items.length === 0) return null;

  /** 코스 안 가게 하나를 눌렀을 때: 클릭 기록 + 그 가게가 있는 골목에서 그 가게 상세를 연다 */
  function open(course, store) {
    recordCoursePreview({ type: 'click', storeIds: course.stores.map((item) => item.id), dayType: courses.dayType, timeBand: courses.timeBand }).catch((error) =>
      console.warn('오늘의 코스 클릭 기록 실패', error),
    );
    navigate(`/alleys/${store.alley}?focus=${encodeURIComponent(store.id)}`);
  }

  const [main, ...others] = items;
  const bandLabel = TIME_BAND_LABELS[courses.timeBand] ?? '';

  return (
    <section className={styles.section} aria-labelledby="today-course">
      <div className={styles.sectionHead}>
        <div>
          <span className={styles.kicker}>지금 가기 좋은</span>
          <h2 id="today-course" className={styles.title}>
            오늘 {bandLabel} 코스
          </h2>
        </div>
        <span className={styles.date}>{TODAY.format(new Date())}</span>
      </div>

      <article className={styles.hero} aria-label={`코스 ${main.rank}`}>
        <div className={styles.heroHead}>
          <span className={styles.rank}>코스 {main.rank}</span>
          <span className={styles.badges}>
            {main.couponStoreCount > 0 && <span className={`${styles.badge} ${styles.badgeCoupon}`}>예약 혜택 {main.couponStoreCount}곳</span>}
            <span className={styles.badge}>{RECOMMENDATION_BADGE_LABELS[main.badge] ?? '방문 데이터 기반'}</span>
          </span>
        </div>

        <ol className={styles.steps}>
          {main.stores.map((store, index) => (
            <li key={store.id} className={styles.step}>
              <button type="button" className={styles.stepButton} onClick={() => open(main, store)} aria-label={`${index + 1}번째 ${store.name} 자세히 보기`}>
                <span className={styles.stepNo}>{index + 1}</span>
                <StoreThumb store={store} facadeImages={facadeImages} size={56} className={styles.stepThumb} />
                <span className={styles.stepName}>{store.name}</span>
                <span className={styles.stepMeta}>
                  {CATEGORY_LABELS[store.category] ? `${CATEGORY_LABELS[store.category]} · ` : ''}
                  {ALLEY_LABELS[store.alley] ?? ''}
                </span>
              </button>
              {index < main.stores.length - 1 && (
                <span className={styles.arrow} role="img" aria-label="도보 정보 확인되지 않음">
                  ›
                </span>
              )}
            </li>
          ))}
        </ol>

        <button type="button" className={styles.cta} onClick={() => open(main, main.stores[0])}>
          {main.stores[0].name}부터 예약하기
        </button>
      </article>

      {others.length > 0 && (
        <div className={styles.others}>
          <div className={styles.othersTitle}>다른 코스</div>
          {others.map((course) => (
            <div key={course.rank} className={styles.compact}>
              <span className={styles.compactRank}>코스 {course.rank}</span>
              <span className={styles.compactStores}>
                {course.stores.map((store, index) => (
                  <button key={store.id} type="button" className={styles.compactStore} onClick={() => open(course, store)}>
                    <StoreThumb store={store} facadeImages={facadeImages} size={30} className={styles.compactThumb} />
                    <span>
                      {index + 1}. {store.name}
                    </span>
                  </button>
                ))}
              </span>
              {course.couponStoreCount > 0 && <span className={`${styles.badge} ${styles.badgeCoupon}`}>예약 혜택 {course.couponStoreCount}곳</span>}
            </div>
          ))}
        </div>
      )}
      <p className={styles.note}>가게 사이 도보 거리 · 시간은 아직 확인되지 않았어요.</p>
    </section>
  );
}

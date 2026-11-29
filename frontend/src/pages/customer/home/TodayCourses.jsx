import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router';
import { getTodayCourses, recordCoursePreview } from '@/api/todayCourses.js';
import { RECOMMENDATION_BADGE_LABELS } from '@/api/recommendations.js';
import { loadRegionId } from '@/map/useStores.js';
import styles from './HomePage.module.css';

// CONTRACTS.md 「3」 timeBand → 목업 제목('오늘 저녁 코스')
const TIME_BAND_LABELS = Object.freeze({ night: '새벽', morning: '아침', lunch: '점심', afternoon: '오후', evening: '저녁', late: '밤' });
const TODAY = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'long' });

/**
 * 오늘의 코스(G-14, A20 · FR-CRS-11 · 12 · 13). 확정 목업 GuestHome의 '오늘 저녁 코스': 최대 3개, 가게 3곳(방문 순서),
 * '방문 데이터 기반' 배지, 쿠폰 참여 가게 수. 손님 수는 응답에도 화면에도 없다. 코스가 없으면(또는 못 불러오면) 영역을 숨긴다.
 * 그린 뒤 코스마다 노출(impression), 누르면 클릭(click)을 기록하고 첫 가게를 기준 가게로 고른 골목(G-01)으로 간다(FR-CRS-13).
 * 도보 정보는 응답에 없어(FR-MAP-08, 경로 결과 없음) '확인되지 않음'으로 둔다 — 직선거리를 보행 거리처럼 보여주지 않는다.
 */
export default function TodayCourses() {
  const navigate = useNavigate();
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

  function open(course) {
    const first = course.stores[0];
    recordCoursePreview({ type: 'click', storeIds: course.stores.map((store) => store.id), dayType: courses.dayType, timeBand: courses.timeBand }).catch((error) =>
      console.warn('오늘의 코스 클릭 기록 실패', error),
    );
    navigate(`/alleys/${first.alley}?focus=${encodeURIComponent(first.id)}`);
  }

  return (
    <section aria-labelledby="today-course">
      <div className={styles.sectionHead}>
        <h2 id="today-course" className={styles.sectionTitle}>
          오늘 {TIME_BAND_LABELS[courses.timeBand] ?? ''} 코스
        </h2>
        <span className={styles.sectionDate}>{TODAY.format(new Date())}</span>
      </div>
      <p className={styles.sectionLead}>같은 날 이어서 많이 찾은 순서예요. 누르면 첫 가게가 있는 골목으로 가요.</p>
      <div className={`${styles.card} ${styles.courseList}`}>
        {items.map((course) => (
          <button key={course.rank} type="button" className={styles.course} onClick={() => open(course)}>
            <span className={styles.courseHead}>
              <span className={styles.courseRank}>코스 {course.rank}</span>
              <span className={styles.courseBadges}>
                {course.couponStoreCount > 0 && <span className={`${styles.courseBadge} ${styles.courseBadgeCoupon}`}>예약 혜택 {course.couponStoreCount}곳</span>}
                <span className={styles.courseBadge}>{RECOMMENDATION_BADGE_LABELS[course.badge] ?? '방문 데이터 기반'}</span>
              </span>
            </span>
            <span className={styles.courseStores}>
              {course.stores.map((store, index) => (
                <span key={store.id} className={styles.courseStep}>
                  {index > 0 && (
                    <span className={styles.courseWalk} aria-label="도보 정보 확인되지 않음">
                      ›
                    </span>
                  )}
                  <span className={styles.courseStore}>{store.name}</span>
                </span>
              ))}
            </span>
          </button>
        ))}
      </div>
      <p className={styles.sectionNote}>가게 사이 도보 거리 · 시간은 아직 확인되지 않았어요.</p>
    </section>
  );
}

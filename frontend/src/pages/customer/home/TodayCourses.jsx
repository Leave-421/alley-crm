import { useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router';
import { getTodayCourses, recordCoursePreview } from '@/api/todayCourses.js';
import { RECOMMENDATION_BADGE_LABELS } from '@/api/recommendations.js';
import StoreThumb from '@/map/StoreThumb.jsx';
import { useFacadeImages } from '@/map/useFacadeImages.js';
import { ALLEY_LABELS, CATEGORY_LABELS } from '@/map/storeCatalog.js';
import { loadRegionId } from '@/map/useStores.js';
import styles from './TodayCourses.module.css';
import Chevron from '@/components/Chevron/Chevron.jsx';

// CONTRACTS.md 「3」 timeBand → 목업 제목('오늘 저녁 코스')
const TIME_BAND_LABELS = Object.freeze({ night: '새벽', morning: '아침', lunch: '점심', afternoon: '오후', evening: '저녁', late: '밤' });
const TODAY = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'long' });
const WIDE_QUERY = '(min-width: 768px)';
const REDUCED_MOTION_QUERY = '(prefers-reduced-motion: reduce)';
const AUTO_ADVANCE_MS = 6000; // 코스 자동 넘김 간격

/** 넓은 화면이면 true(가게 사진을 더 크게 그린다) */
function useWide() {
  const [wide, setWide] = useState(() => window.matchMedia(WIDE_QUERY).matches);
  useEffect(() => {
    const media = window.matchMedia(WIDE_QUERY);
    const onChange = () => setWide(media.matches);
    media.addEventListener('change', onChange);
    return () => media.removeEventListener('change', onChange);
  }, []);
  return wide;
}

/**
 * 오늘의 코스(G-14, A20 · FR-CRS-11 · 12 · 13). 홈의 맨 위 주인공이다 — 손님이 가장 먼저 눌러 예약으로 들어가는 길.
 * 코스 1 · 2 · 3을 한 줄의 카드로 나란히 두고 옆으로 밀거나(스와이프 · 가로 스크롤) 위의 코스 단추 · 화살표로 넘겨 고른다.
 * 다음 코스 카드가 살짝 보여 넘길 수 있다는 것이 드러나고, 지금 보는 코스만 또렷하다.
 * 카드마다 가게 사진 3곳을 순서대로 잇고 한 곳씩 눌러 가게 상세로, '첫 가게부터 예약하기'. '방문 데이터 기반' 배지, 쿠폰 참여 가게 수.
 * 손님 수는 응답에도 화면에도 없다. 코스가 없으면(또는 못 불러오면) 영역을 숨긴다.
 * 그린 뒤 코스마다 노출(impression), 코스 안 어디를 눌러도 클릭(click)을 기록하고 누른 가게가 있는 골목(G-01)에서 그 가게 상세를 연다(FR-CRS-13).
 * 도보 정보는 응답에 없어(FR-MAP-08, 경로 결과 없음) '확인되지 않음'으로 둔다 — 직선거리를 보행 거리처럼 보여주지 않는다.
 */
export default function TodayCourses() {
  const navigate = useNavigate();
  const facadeImages = useFacadeImages();
  const wide = useWide();
  const trackRef = useRef(null);
  const [courses, setCourses] = useState(null); // 응답 | null(숨김)
  const targetRef = useRef(null); // 단추로 넘기는 목적지 카드(스크롤이 닿을 때까지)
  const targetTimer = useRef(null);
  const [current, setCurrent] = useState(0); // 지금 보는 코스(카드 순서)
  useEffect(() => () => clearTimeout(targetTimer.current), []);
  const [paused, setPaused] = useState(false); // 자동 넘김 멈춤(마우스를 올렸거나 안에 포커스)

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

  // 6초마다 다음 코스로(마지막 다음은 처음). 마우스를 올리거나 안을 누르고 있는 동안 · 움직임 줄이기 설정이면 멈춘다.
  // 손으로 넘기면 current가 바뀌어 6초를 다시 센다.
  useEffect(() => {
    const count = courses?.items?.length ?? 0;
    if (count < 2 || paused || window.matchMedia(REDUCED_MOTION_QUERY).matches) return undefined;
    const timer = setTimeout(() => {
      const next = (current + 1) % count;
      const track = trackRef.current;
      const slide = track?.children[next];
      if (!slide) return;
      track.scrollTo({ left: slide.offsetLeft, behavior: 'smooth' });
      setCurrent(next);
    }, AUTO_ADVANCE_MS);
    return () => clearTimeout(timer);
  }, [courses, current, paused]);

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

  /** 가로로 밀 때: 줄의 왼쪽 끝에 가장 가까운 카드를 '지금 보는 코스'로 */
  function handleScroll() {
    const track = trackRef.current;
    if (!track) return;
    const slides = [...track.children];
    let nearest = 0;
    slides.forEach((slide, index) => {
      if (Math.abs(slide.offsetLeft - track.scrollLeft) < Math.abs(slides[nearest].offsetLeft - track.scrollLeft)) nearest = index;
    });
    // 단추로 넘기는 중이면 지나가는 카드를 '지금'으로 잡지 않는다(중간 카드 · 단추가 깜빡이던 원인). 목적지에 닿으면 풀어 준다
    if (targetRef.current != null) {
      if (nearest === targetRef.current) targetRef.current = null;
      return;
    }
    if (nearest !== current) setCurrent(nearest);
  }

  /** 코스 단추 · 화살표: 그 카드로 부드럽게 넘긴다(움직임 줄이기 설정이면 바로) */
  function goTo(index) {
    const track = trackRef.current;
    const slide = track?.children[index];
    if (!slide) return;
    const smooth = !window.matchMedia(REDUCED_MOTION_QUERY).matches;
    if (index !== current) {
      targetRef.current = index;
      clearTimeout(targetTimer.current);
      // 도중에 손으로 밀어 다른 카드에 멈췄으면, 시간이 지난 뒤 지금 위치로 다시 맞춘다
      targetTimer.current = setTimeout(() => {
        targetRef.current = null;
        handleScroll();
      }, 1200);
    }
    track.scrollTo({ left: slide.offsetLeft, behavior: smooth ? 'smooth' : 'auto' });
    setCurrent(index);
  }

  const bandLabel = TIME_BAND_LABELS[courses.timeBand] ?? '';
  const thumbSize = wide ? 112 : 84;

  return (
    <section
      className={styles.section}
      aria-labelledby="today-course"
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      onFocus={() => setPaused(true)}
      onBlur={(event) => !event.currentTarget.contains(event.relatedTarget) && setPaused(false)}
    >
      <div className={styles.sectionHead}>
        <div>
          <span className={styles.kicker}>지금 가기 좋은</span>
          <h2 id="today-course" className={styles.title}>
            오늘 {bandLabel} 코스
          </h2>
        </div>
        <span className={styles.date}>{TODAY.format(new Date())}</span>
      </div>

      {items.length > 1 && (
        <div className={styles.picker}>
          <div className={styles.pickerTabs} aria-label="코스 고르기">
            {items.map((course, index) => (
              <button key={course.rank} type="button" className={index === current ? `${styles.pickerTab} ${styles.pickerTabOn}` : styles.pickerTab} aria-pressed={index === current} onClick={() => goTo(index)}>
                코스 {course.rank}
              </button>
            ))}
          </div>
          <div className={styles.pickerArrows}>
            <button type="button" className={styles.arrowButton} aria-label="이전 코스" disabled={current === 0} onClick={() => goTo(current - 1)}>
              <Chevron direction="left" />
            </button>
            <button type="button" className={styles.arrowButton} aria-label="다음 코스" disabled={current === items.length - 1} onClick={() => goTo(current + 1)}>
              <Chevron direction="right" />
            </button>
          </div>
        </div>
      )}

      <div ref={trackRef} className={styles.track} onScroll={handleScroll}>
        {items.map((course, courseIndex) => (
          <article key={course.rank} className={courseIndex === current ? `${styles.slide} ${styles.slideOn}` : styles.slide} aria-label={`코스 ${course.rank}`}>
            <div className={styles.slideHead}>
              <span className={styles.rank}>코스 {course.rank}</span>
              <span className={styles.badges}>
                {course.couponStoreCount > 0 && <span className={`${styles.badge} ${styles.badgeCoupon}`}>예약 혜택 {course.couponStoreCount}곳</span>}
                <span className={styles.badge}>{RECOMMENDATION_BADGE_LABELS[course.badge] ?? '방문 데이터 기반'}</span>
              </span>
            </div>

            <ol className={styles.steps}>
              {course.stores.map((store, index) => (
                <li key={store.id} className={styles.step}>
                  <button type="button" className={styles.stepButton} onClick={() => open(course, store)} aria-label={`${index + 1}번째 ${store.name} 자세히 보기`}>
                    <span className={styles.stepNo}>{index + 1}</span>
                    <StoreThumb store={store} facadeImages={facadeImages} size={thumbSize} className={styles.stepThumb} />
                    <span className={styles.stepName}>{store.name}</span>
                    <span className={styles.stepMeta}>
                      {CATEGORY_LABELS[store.category] ? `${CATEGORY_LABELS[store.category]} · ` : ''}
                      {ALLEY_LABELS[store.alley] ?? ''}
                    </span>
                  </button>
                  {index < course.stores.length - 1 && (
                    <span className={styles.arrow} role="img" aria-label="도보 정보 확인되지 않음">
                      ›
                    </span>
                  )}
                </li>
              ))}
            </ol>

            <button type="button" className={styles.cta} onClick={() => open(course, course.stores[0])}>
              {course.stores[0].name}부터 예약하기
            </button>
          </article>
        ))}
      </div>
      <p className={styles.note}>
        {items.length > 1 ? '옆으로 밀거나 코스 단추를 눌러 다른 코스를 볼 수 있어요. ' : ''}가게 사이 도보 거리 · 시간은 아직 확인되지 않았어요.
      </p>
    </section>
  );
}

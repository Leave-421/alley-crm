import { useCallback, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router';
import { recordStoreClick } from '@/api/browsing.js';
import AlleyCorridor from './AlleyCorridor.jsx';
import { CategoryChips, CategoryFilterSheet } from './CategoryFilter.jsx';
import { useStoreRecommendations } from './useStoreRecommendations.js';
import StoreSheet from './StoreSheet.jsx';
import { useAlleyBoard } from './useAlleyBoard.js';
import { ALLEY_LABELS } from './storeCatalog.js';
import { buildFacadeImageMap, buildFillerNames } from './alleyIllustrations.js';
import { DESIGN_WIDTH } from './alleyCamera.js';
import chip from './chip.module.css';
import styles from './AlleyScroll.module.css';

const HEADER_HEIGHT = 56;
const MIN_FRAME_HEIGHT = 640; // 이보다 짧은 화면은 전체를 줄인다
const MAX_UI_SCALE = 1.1; // 넓은 화면에서 글자 · 버튼이 너무 커지지 않게

/**
 * 화면 전체를 목업 좌표계(목업 px)로 쓰고 배율 하나로 맞춘다. 폰(폭 390)은 배율 1이라 목업과 완전히 같고,
 * 더 작은 폰은 폭에 맞춰 줄인다. 넓은 화면은 배율을 1.1까지만 키우고 남는 폭은 머리말 · 골목이 채운다.
 */
function useFrameScale(ref) {
  const [box, setBox] = useState(() => ({ width: window.innerWidth, height: window.innerHeight }));
  useLayoutEffect(() => {
    const element = ref.current;
    if (!element) return undefined;
    const observer = new ResizeObserver(([entry]) => {
      setBox({ width: entry.contentRect.width, height: entry.contentRect.height });
    });
    observer.observe(element);
    return () => observer.disconnect();
  }, [ref]);
  const scale = Math.min(box.width / DESIGN_WIDTH, box.height / MIN_FRAME_HEIGHT, MAX_UI_SCALE);
  return { scale, frameWidth: box.width / scale, frameHeight: box.height / scale };
}

/**
 * G-01 골목(3D 스크롤) · 가게 화면(A1 #4 · A4 #11). 확정 목업 GuestAlleyFront/Center/Back.dc.html을
 * 그대로 옮긴 화면이라 앱 공통 머리말 · 하단 탭 없이 목업의 머리말을 쓴다(07-screens G-01 이동에도 하단 탭 없음).
 * 데이터 층(useAlleyBoard) · 그리는 층(AlleyCorridor · alleyCamera · alleyIllustrations)은 사장님 O-07 ·
 * 상인회 A-03 화면도 같이 쓴다(FR-MAP-02).
 */
export default function AlleyScroll({ alley, stores, initialSelectedId = null, proposalReservationId = null, backTo }) {
  const { storesInAlley, selectedStore, scrollDepth, setScrollDepth, selectStore, clearSelection } = useAlleyBoard({
    alley,
    stores,
    initialSelectedId,
  });
  const facadeImages = useMemo(() => buildFacadeImageMap(stores), [stores]);
  const fillerNames = useMemo(() => buildFillerNames(stores), [stores]);
  const viewportRef = useRef(null);
  const { scale, frameWidth, frameHeight } = useFrameScale(viewportRef);
  const [duration, setDuration] = useState(initialSelectedId ? '0s' : '0.2s');
  const [sheetMode, setSheetMode] = useState('peek');
  const [categories, setCategories] = useState([]); // 고른 업종, 빈 목록 = 전체
  const [filterOpen, setFilterOpen] = useState(false);
  const alleyLabel = ALLEY_LABELS[alley] ?? alley;
  // 연 가게의 지도 추천 — 시트(카드)와 Spotlight(밝힐 가게)가 같은 묶음을 쓴다(숨긴 카드는 빠짐)
  // 추천 알림으로 연 기준 가게만 그 예약의 정식 코스 제안, 다른 가게를 열면 탐색 추천(#425)
  const formalReservationId = selectedStore && selectedStore.id === initialSelectedId ? proposalReservationId : null;
  const recommendation = useStoreRecommendations(selectedStore?.id ?? null, formalReservationId);
  // Spotlight(FR-MAP-05): 기준 가게 + 추천 최대 3곳만 밝게. 선택을 풀면 null(모두 원래대로). 업종 필터가 생겨도 이것이 우선
  const spotlightIds = selectedStore ? [selectedStore.id, ...(recommendation?.items ?? []).map((card) => card.store.id)] : null;

  const changeDepth = useCallback(
    (depth, nextDuration) => {
      setScrollDepth(depth);
      setDuration(nextDuration);
    },
    [setScrollDepth],
  );

  // 손님이 가게를 눌러 확대할 때마다 클릭 기록(3.3). 주소의 focus로 처음 열 때는 누른 게 아니라 보내지 않는다
  function openStore(storeId) {
    recordStoreClick(storeId).catch((error) => console.warn('가게 클릭 기록 실패', error));
    selectStore(storeId);
    setFilterOpen(false); // 필터 시트와 가게 시트는 함께 열지 않는다(FR-MAP-06)
    setDuration('0.56s');
    setSheetMode('peek');
  }

  function closeStore() {
    clearSelection();
    setDuration('0.48s');
    setSheetMode('peek');
  }

  return (
    <div ref={viewportRef} className={styles.viewport}>
      <div className={styles.design} style={{ width: frameWidth, height: frameHeight, transform: `scale(${scale})` }}>
        <AlleyCorridor
            alley={alley}
            alleyLabel={alleyLabel}
            storesInAlley={storesInAlley}
            facadeImages={facadeImages}
            fillerNames={fillerNames}
            depth={scrollDepth}
            duration={duration}
            selectedStoreId={selectedStore?.id ?? null}
            sceneWidth={frameWidth}
            sceneHeight={frameHeight - HEADER_HEIGHT}
            onDepthChange={changeDepth}
            onSelectStore={openStore}
            spotlightIds={spotlightIds}
            filterCategories={categories}
            unlitFillers
            showLamps={false}
          />

          {/* 업종 칩 · 필터(FR-MAP-04): 골목을 둘러볼 때만. 가게를 열면 Spotlight가 우선하고 필터 시트는 닫힌다 */}
          {!selectedStore && <CategoryChips selected={categories} onChange={setCategories} onOpenFilter={() => setFilterOpen(true)} />}
          {!selectedStore && filterOpen && (
            <CategoryFilterSheet stores={stores} selected={categories} onChange={setCategories} onClose={() => setFilterOpen(false)} />
          )}

          {selectedStore && (
            <button type="button" className={`${chip.chip} ${styles.backToAlley}`} onClick={closeStore}>
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M15 18l-6-6 6-6" />
              </svg>
              <span>골목 둘러보기</span>
            </button>
          )}

          <div className={styles.headerWrap}>
            <header className={styles.header}>
              <div className={styles.headerLeft}>
                {backTo && (
                  <Link to={backTo} aria-label="뒤로" className={styles.iconLink}>
                    <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                      <path d="M15 18l-6-6 6-6" />
                    </svg>
                  </Link>
                )}
                <h1 className={styles.headerTitle}>{alleyLabel} 골목</h1>
              </div>
              <div className={styles.headerRight}>
                <Link to="/notifications" aria-label="알림함" className={styles.iconLink}>
                  <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <path d="M6 8a6 6 0 0112 0c0 7 3 9 3 9H3s3-2 3-9" />
                    <path d="M10.3 21a1.9 1.9 0 003.4 0" />
                  </svg>
                </Link>
                <Link to="/demo" aria-label="프로필 · 역할 전환(시연 도구)" className={styles.iconLink}>
                  <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <circle cx="12" cy="12" r="9" />
                    <circle cx="12" cy="10" r="3" />
                    <path d="M6.5 18.5a6.5 6.5 0 0111 0" />
                  </svg>
                </Link>
              </div>
            </header>
          </div>

          <StoreSheet
            store={selectedStore}
            alley={alley}
            alleyLabel={alleyLabel}
            building={selectedStore ? facadeImages.get(selectedStore.id) : undefined}
            scale={scale}
            mode={sheetMode}
            onModeChange={setSheetMode}
            onClose={closeStore}
            onOpenStore={openStore}
            recommendation={recommendation}
          />
      </div>
    </div>
  );
}

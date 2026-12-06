import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router';
import { recordStoreClick } from '@/api/browsing.js';
import AlleyCorridor from './AlleyCorridor.jsx';
import { CategoryChips, CategoryFilterSheet } from './CategoryFilter.jsx';
import { useStoreRecommendations } from './useStoreRecommendations.js';
import { pushTrail, storeLink } from './backTrail.js';
import { findMyReservation, pickCourseBase, useMyCourseReservations } from './useMyCourseReservations.js';
import { loadServerNowMs } from '@/auth/useServerNow.js';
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
const WIDE_PANEL_MIN_WIDTH = 900; // 이 폭(목업 px) 이상이면 가게 정보를 옆 패널로(그 아래는 아래 시트)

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
export default function AlleyScroll({ alley, stores, initialSelectedId = null, proposalReservationId = null, backTrail: initialTrail = [], backTo }) {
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
  const [panelOpen, setPanelOpen] = useState(true); // 넓은 화면의 가게 정보 패널(접기 · 펼치기)
  const [categories, setCategories] = useState([]); // 고른 업종, 빈 목록 = 전체
  const [filterOpen, setFilterOpen] = useState(false);
  // 추천 카드로 옮겨 다니며 지나온 가게들 [{ storeId, alley }](A37, #570) — 마지막이 바로 앞 가게, 한 단계씩 되돌아간다
  const [trail, setTrail] = useState(initialTrail);
  const cameFrom = trail.at(-1) ?? null;
  const alleyLabel = ALLEY_LABELS[alley] ?? alley;
  // 연 가게의 지도 추천 — 시트(카드)와 Spotlight(밝힐 가게)가 같은 묶음을 쓴다(숨긴 카드는 빠짐)
  // 추천 알림으로 연 기준 가게만 그 예약의 정식 코스 제안, 다른 가게를 열면 탐색 추천(#425)
  // 정식 코스 제안의 기준 예약(A36): 추천 알림으로 연 예약, 아니면 고른 가게의 내 예약(미래 신청 · 확정 우선, 없으면 오늘 방문 완료).
  // 내 예약을 다 읽기 전에는 추천을 열지 않는다 — 탐색으로 먼저 그렸다가 정식으로 다시 그리면 같은 카드가 두 번 기록된다
  const mine = useMyCourseReservations();
  // 가게를 고를 때마다 서버(시연) 시각을 새로 읽어 그 시각으로 기준 예약을 고른다(#582). 읽기 전에는 추천을 열지 않는다
  const selectedId = selectedStore?.id ?? null;
  const [pickedAt, setPickedAt] = useState(null); // { storeId, nowMs }
  useEffect(() => {
    if (!selectedId) return undefined;
    let active = true;
    loadServerNowMs().then((nowMs) => active && setPickedAt({ storeId: selectedId, nowMs }));
    return () => {
      active = false;
    };
  }, [selectedId]);
  const pickNowMs = pickedAt?.storeId === selectedId ? pickedAt.nowMs : null;
  const ready = Boolean(selectedStore && mine.loaded && pickNowMs !== null);
  const notificationBaseId = selectedStore && selectedStore.id === initialSelectedId ? proposalReservationId : null;
  const courseBase = ready ? ((notificationBaseId && findMyReservation(mine, notificationBaseId)) || pickCourseBase(selectedStore.id, mine, pickNowMs)) : null;
  const formalReservationId = notificationBaseId ?? courseBase?.id ?? null;
  // 넓은 화면(목업 좌표로 폭 ≥ 900)이면 아래 시트 대신 장면 옆 패널. 패널을 접으면 추천 카드가 안 보여 표시 기록을 미룬다(#582)
  const widePanel = frameWidth >= WIDE_PANEL_MIN_WIDTH;
  const recommendation = useStoreRecommendations(ready ? selectedStore.id : null, formalReservationId, !widePanel || panelOpen);
  const previousStore = cameFrom ? (stores.find((store) => store.id === cameFrom.storeId) ?? null) : null;
  // Spotlight(FR-MAP-05): 기준 가게 + 추천 최대 3곳만 밝게. 선택을 풀면 null(모두 원래대로). 업종 필터가 생겨도 이것이 우선
  const spotlightIds = selectedStore ? [selectedStore.id, ...(recommendation?.items ?? []).map((card) => card.store.id)] : null;

  // 패널은 선택한 가게의 반대쪽(가게는 왼쪽 · 오른쪽 번갈아 선다)
  const selectedIndex = selectedStore ? storesInAlley.findIndex((store) => store.id === selectedStore.id) : -1;
  const panelSide = selectedIndex % 2 === 0 ? 'right' : 'left';

  // 접힌 가게 정보 탭을 고른 가게 건물 옆에 붙인다: 건물 화면 위치를 재서(카메라가 움직이는 동안 따라간다) 패널이 설 쪽 가장자리 좌표를 목업 px로 넘긴다
  const [tabAnchor, setTabAnchor] = useState(null);
  useEffect(() => {
    const design = viewportRef.current?.firstElementChild;
    if (!selectedStore || !widePanel || panelOpen || !design) {
      setTabAnchor(null);
      return undefined;
    }
    const label = `${selectedStore.name} 크게 보기`;
    const started = performance.now();
    let frame = 0;
    const measure = () => {
      const rect = [...design.querySelectorAll('[class*="facadeHit"]')]
        .filter((element) => element.getAttribute('aria-label') === label)
        .map((element) => element.getBoundingClientRect())
        .filter((box) => box.width > 0)
        .sort((a, b) => b.width - a.width)[0];
      if (rect) {
        const box = design.getBoundingClientRect();
        const edge = panelSide === 'left' ? rect.left : rect.right;
        const centerY = (rect.top + rect.height * 0.42 - box.top) / scale;
        const next = { x: Math.round((edge - box.left) / scale), y: Math.round(Math.min(frameHeight - 96, Math.max(HEADER_HEIGHT + 12, centerY - 31))) };
        setTabAnchor((prev) => (prev && prev.x === next.x && prev.y === next.y ? prev : next));
      }
      if (performance.now() - started < 1400) frame = requestAnimationFrame(measure);
    };
    frame = requestAnimationFrame(measure);
    return () => cancelAnimationFrame(frame);
  }, [selectedStore, widePanel, panelOpen, panelSide, scale, frameHeight]);

  const changeDepth = useCallback(
    (depth, nextDuration) => {
      setScrollDepth(depth);
      setDuration(nextDuration);
    },
    [setScrollDepth],
  );

  // 손님이 가게를 눌러 확대할 때마다 클릭 기록(3.3). 주소의 focus로 처음 열 때는 누른 게 아니라 보내지 않는다
  // fromStoreId: 시트 추천 카드로 옮겨 갈 때 지금 가게(지나온 가게에 쌓는다). 골목에서 직접 누르면 없어서 지나온 가게를 지운다
  function openStore(storeId, fromStoreId = null) {
    recordStoreClick(storeId).catch((error) => console.warn('가게 클릭 기록 실패', error));
    setTrail(fromStoreId ? pushTrail(trail, { storeId: fromStoreId, alley }) : []);
    showStore(storeId);
  }

  // 바로 앞 가게로 돌아가기(A37): 손님이 새로 고른 게 아니라 클릭 기록을 남기지 않는다
  function backToPrevious() {
    setTrail(trail.slice(0, -1));
    showStore(cameFrom.storeId);
  }

  function showStore(storeId) {
    setPickedAt(null); // 같은 가게를 다시 골라도 앞서 읽은 시각을 쓰지 않는다(#582)
    selectStore(storeId);
    setFilterOpen(false); // 필터 시트와 가게 시트는 함께 열지 않는다(FR-MAP-06)
    setDuration('0.56s');
    setSheetMode('peek');
    setPanelOpen(true);
  }

  function closeStore() {
    clearSelection();
    setTrail([]);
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
            // 왼쪽에 가게 정보 패널이 서 있으면(넓은 화면) 패널 오른쪽 옆으로 비킨다
            <button type="button" className={`${chip.chip} ${styles.backToAlley} ${widePanel && panelSide === 'left' && panelOpen ? styles.besidePanel : ''}`} onClick={closeStore}>
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M15 18l-6-6 6-6" />
              </svg>
              <span>골목 둘러보기</span>
            </button>
          )}

          {selectedStore && previousStore && previousStore.id !== selectedStore.id && (() => {
            const className = `${chip.chip} ${styles.backToAlley} ${styles.backToPrevious} ${widePanel && panelSide === 'left' && panelOpen ? styles.besidePanel : ''}`;
            const content = (
              <>
                <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                  <path d="M9 14 4 9l5-5" />
                  <path d="M4 9h10.5a5.5 5.5 0 0 1 0 11H11" />
                </svg>
                <span className={styles.backToPreviousName}>{previousStore.name}</span>
                <span>다시 보기</span>
              </>
            );
            // 다른 골목 가게였으면 남은 지나온 가게들을 들고 그 골목으로 옮겨 가서 연다
            return cameFrom.alley === alley ? (
              <button type="button" className={className} onClick={backToPrevious}>
                {content}
              </button>
            ) : (
              <Link to={storeLink(cameFrom.alley, previousStore.id, trail.slice(0, -1))} className={className}>
                {content}
              </Link>
            );
          })()}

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
            backTrail={trail}
            recommendation={recommendation}
            upcoming={mine.upcoming}
            courseBase={courseBase}
            layout={widePanel ? 'panel' : 'sheet'}
            panelSide={panelSide}
            panelOpen={panelOpen}
            tabAnchor={tabAnchor}
            onPanelToggle={() => setPanelOpen((open) => !open)}
          />
      </div>
    </div>
  );
}

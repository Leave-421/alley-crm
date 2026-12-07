import { useEffect, useId, useRef, useState } from 'react';
import { ApiError } from '@/api/client.js';
import { getStoreMenuItems, getStores } from '@/api/stores.js';
import ClosureNotice from '@/components/ClosureNotice/ClosureNotice.jsx';
import { reserveBlockedReason, storeStatusTag } from '@/components/ClosureNotice/closureNotice.js';
import { buildFacadeImageMap } from '@/map/alleyIllustrations.js';
import { ALLEY_LABELS, CATEGORY_LABELS, formatClosedDays, formatHours } from '@/map/storeCatalog.js';
import StoreMenuSection from '@/map/StoreMenuSection.jsx';
import { menuLabel } from '@/map/menuLabel.js';
import StoreThumb from '@/map/StoreThumb.jsx';
import { loadRegionId } from '@/map/useStores.js';
import styles from './StoreDetailPanel.module.css';

/**
 * 내 예약(G-04)에서 예약 · 추천 가게를 여는 읽기 전용 상세(B35 #563).
 * 열 때마다 가게 목록(C6 GET /stores?regionId=)과 대표 메뉴(C27)를 새로 받는다 — 앱 공용 가게 목록 캐시(useStores)는 화면에 들어올 때 한 번 받은 것이라
 * 영업 상태 · 휴업 공지가 낡을 수 있다. 클릭 기록 · 쿠폰 · 슬롯 · 추천(정식 제안) 요청은 보내지 않아서, 여닫기를 되풀이해도 소개 · 탐색 집계가 늘지 않는다.
 * 예약하기 · 다음 코스 링크는 이 패널에 두지 않고 카드의 기존 링크를 그대로 쓴다.
 *
 * target = { storeId, name, category }: name · category는 예약 · 추천 응답 값으로, 가게가 공개 목록에 없을 때 보인다.
 */
export default function StoreDetailPanel({ target, onClose }) {
  const id = useId();
  const dialogRef = useRef(null);
  const [attempt, setAttempt] = useState(0); // 다시 시도
  const [storeState, setStoreState] = useState(null); // { storeId, attempt, store, facadeImages } | { storeId, attempt, error }
  const [menuState, setMenuState] = useState(null); // { storeId, attempt, items } | { storeId, attempt, error }
  const storeId = target.storeId;

  // 모달로 연다: 포커스가 패널 안에 머물고 Esc로 닫힌다(닫힌 뒤 연 단추로 포커스 돌리기는 부모가 한다)
  useEffect(() => {
    const dialog = dialogRef.current;
    if (dialog && !dialog.open) dialog.showModal();
  }, []);

  useEffect(() => {
    let active = true;
    loadRegionId()
      .then((regionId) => (regionId ? getStores(regionId) : { items: [] }))
      .then((data) => {
        const stores = data?.items ?? [];
        if (active) setStoreState({ storeId, attempt, facadeImages: buildFacadeImageMap(stores), store: stores.find((item) => item.id === storeId) ?? null });
      })
      .catch((error) => active && setStoreState({ storeId, attempt, error }));
    getStoreMenuItems(storeId)
      .then((data) => active && setMenuState({ storeId, attempt, items: Array.isArray(data?.items) ? data.items : [] }))
      // 404는 비공개 · 탈퇴 가게라 메뉴가 없는 것으로 본다. 그 밖(네트워크 등)은 다시 시도할 수 있게 오류로
      .catch((error) => active && setMenuState({ storeId, attempt, ...(error instanceof ApiError && error.status === 404 ? { items: [] } : { error }) }));
    return () => {
      active = false;
    };
  }, [storeId, attempt]);

  // 다른 가게 · 이전 시도의 응답은 쓰지 않는다(빠르게 다른 가게를 열거나 다시 시도할 때)
  const current = (state) => (state?.storeId === storeId && state.attempt === attempt ? state : null);
  const loadedStore = current(storeState);
  const loadedMenu = current(menuState);
  const store = loadedStore?.store ?? null;

  const name = store?.name ?? target.name ?? '가게';
  const category = store?.category ?? target.category ?? null;
  const statusTag = store ? storeStatusTag(store) : null;
  const blocked = store ? reserveBlockedReason(store) : null;
  const retry = () => setAttempt((count) => count + 1);
  // 단추 · 배경으로 닫을 때는 close 이벤트(늦게 올 수 있음)를 기다리지 않고 바로 알린다. Esc는 close 이벤트(onClose)로 온다
  const close = () => {
    dialogRef.current?.close();
    onClose();
  };

  return (
    <dialog
      ref={dialogRef}
      className={styles.panel}
      aria-labelledby={`${id}-title`}
      onClose={onClose}
      onClick={(event) => event.target === dialogRef.current && close()} // 바깥(배경) 누르면 닫기
    >
      <div className={styles.inner}>
        <div className={styles.head}>
          {store && <StoreThumb store={store} facadeImages={loadedStore.facadeImages} size={56} />}
          <div className={styles.headText}>
            <h2 id={`${id}-title`} className={styles.title}>
              {name}
            </h2>
            <div className={styles.sub}>
              {[category && (CATEGORY_LABELS[category] ?? category), store?.alley && ALLEY_LABELS[store.alley] && `${ALLEY_LABELS[store.alley]} 골목`].filter(Boolean).join(' · ')}
            </div>
          </div>
          <button type="button" className={styles.close} onClick={close} aria-label="가게 정보 닫기">
            ✕
          </button>
        </div>

        {!loadedStore && <p className={styles.cap}>가게 정보를 불러오는 중이에요…</p>}
        {loadedStore?.error && (
          <div className={styles.errorBox} role="alert">
            <p>가게 정보를 불러오지 못했어요.</p>
            <button type="button" className={styles.retry} onClick={retry}>
              다시 시도
            </button>
          </div>
        )}
        {loadedStore && !loadedStore.error && !store && (
          <p className={styles.cap}>지금은 공개된 가게 정보가 없어요. 예약 내용은 내 예약 카드에서 그대로 볼 수 있어요.</p>
        )}

        {store && (
          <>
            <div className={styles.statusRow}>
              <span className={statusTag ? styles.tagOff : styles.tagOn}>{statusTag ?? '영업 중'}</span>
              <span className={styles.cap}>{blocked ? `지금 예약할 수 없어요 · ${blocked}` : '지금 예약을 받고 있어요'}</span>
            </div>
            <ClosureNotice businessStatus={store.businessStatus} closure={store.closure} />

            <dl className={styles.info}>
              <div className={styles.infoRow}>
                <dt>영업시간</dt>
                <dd className={styles.num}>{formatHours(store.openTime, store.closeTime)}</dd>
              </div>
              <div className={styles.infoRow}>
                <dt>휴무일</dt>
                <dd>{formatClosedDays(store.closedDays)}</dd>
              </div>
              <div className={styles.infoRow}>
                <dt>주소</dt>
                <dd>{store.address ?? '-'} (가상)</dd>
              </div>
            </dl>
          </>
        )}

        {/* 대표 메뉴 · 사진(C27): 가게 정보와 따로 받아서, 실패해도 나머지는 그대로 보인다 */}
        {loadedStore && !loadedStore.error && store && (
          <div className={styles.menu}>
            {!loadedMenu && <p className={styles.cap}>{menuLabel(store.category).object} 불러오는 중이에요…</p>}
            {loadedMenu?.error && (
              <p className={styles.cap}>
                {menuLabel(store.category).object} 불러오지 못했어요.{' '}
                <button type="button" className={styles.retryInline} onClick={retry}>
                  다시 시도
                </button>
              </p>
            )}
            {loadedMenu?.items && (loadedMenu.items.length > 0 ? <StoreMenuSection items={loadedMenu.items} category={store.category} /> : <p className={styles.cap}>등록된 {menuLabel(store.category).subject} 없어요.</p>)}
          </div>
        )}

        <button type="button" className={styles.closeWide} onClick={close}>
          닫기
        </button>
      </div>
    </dialog>
  );
}

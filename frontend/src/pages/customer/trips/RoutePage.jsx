import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import buttonStyles from '@/components/Button/Button.module.css';
import { ALLEY_LABELS } from '@/map/storeCatalog.js';
import { useStores } from '@/map/useStores.js';
import { ALLEY_PINS, NEIGHBORHOOD_PHOTO } from '../home/neighborhood.js';
import reserveStyles from '../reserve/ReservePage.module.css';
import styles from './RoutePage.module.css';

/** 지도 앱 도보 길찾기 주소 — 출발 · 도착 모두 검증된 실제 좌표(realLat · realLng)가 있을 때만 쓴다 */
const MAP_APPS = Object.freeze([
  {
    key: 'naver',
    name: '네이버 지도',
    url: (from, to) =>
      `https://map.naver.com/p/directions/${from.realLng},${from.realLat},${encodeURIComponent(from.name)},,/${to.realLng},${to.realLat},${encodeURIComponent(to.name)},,/-/walk`,
  },
  {
    key: 'kakao',
    name: '카카오맵',
    url: (from, to) => `https://map.kakao.com/link/by/walk/${encodeURIComponent(from.name)},${from.realLat},${from.realLng}/${encodeURIComponent(to.name)},${to.realLat},${to.realLng}`,
  },
]);

const hasRealLocation = (store) => store?.realLat != null && store?.realLng != null;
const pinOf = (store) => ALLEY_PINS.find((pin) => pin.alley === store.alley);

/**
 * 길찾기(G-06, FR-MAP-09 · 08). 내 예약(G-04)의 코스 사이 '길찾기'에서 ?from=가게ID&to=가게ID로 들어온다.
 * 동네 항공 사진(홈과 같은 그림)에 출발 · 도착 골목을 표시하고, 네이버 지도 · 카카오맵으로 출발 · 도착 가게와 도보 이동을 넘긴다.
 * 실제 위치가 검증되지 않은 가상 가게는 앱을 열지 않고 시연용 미리보기를 보인다. 경로 API가 없어 도보 정보는 '확인되지 않음'.
 */
export default function RoutePage() {
  const [params] = useSearchParams();
  const { stores, status } = useStores();
  const [preview, setPreview] = useState(null); // 미리보기로 연 지도 앱 이름
  const from = stores.find((store) => store.id === params.get('from'));
  const to = stores.find((store) => store.id === params.get('to'));

  if (status === 'loading') return <main className={reserveStyles.page} />;
  if (!from || !to) {
    return (
      <main className={reserveStyles.page}>
        <section className={reserveStyles.card}>
          <p className={reserveStyles.notice}>{status === 'error' ? '가게 정보를 불러오지 못했어요.' : '길찾기할 가게를 찾을 수 없어요.'}</p>
          <Link to="/reservations" className={`${buttonStyles.button} ${buttonStyles.secondary} ${reserveStyles.linkButton}`}>
            내 예약으로 돌아가기
          </Link>
        </section>
      </main>
    );
  }

  const real = hasRealLocation(from) && hasRealLocation(to);
  const fromPin = pinOf(from);
  const toPin = pinOf(to);
  const sameAlley = from.alley === to.alley;

  return (
    <main className={`${reserveStyles.page} ${styles.page}`}>
      <section className={styles.card}>
        <div className={styles.map}>
          <img
            src={NEIGHBORHOOD_PHOTO}
            alt={`동네 항공 사진 위에 ${from.name}(${ALLEY_LABELS[from.alley]} 골목)에서 ${to.name}(${ALLEY_LABELS[to.alley]} 골목)까지 표시한 지도`}
            className={styles.mapImage}
          />
          {sameAlley ? (
            <Marker pin={toPin} label={`${from.name} → ${to.name}`} />
          ) : (
            <>
              {/* 골목 사이 점선(실제 걷는 길이 아님) */}
              <svg className={styles.line} viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
                <line x1={fromPin.left} y1={fromPin.top} x2={toPin.left} y2={toPin.top} />
              </svg>
              <Marker pin={fromPin} label={`${from.name} · 출발`} />
              <Marker pin={toPin} label={`${to.name} · 도착`} />
            </>
          )}
        </div>
        <div className={styles.walk}>
          <span className={styles.walkIcon} aria-hidden="true">
            <WalkIcon size={22} />
          </span>
          <div>
            <div className={styles.walkTitle}>도보 정보 확인되지 않음</div>
            <div className={styles.cap}>
              {from.name} → {to.name} · {sameAlley ? `${ALLEY_LABELS[to.alley]} 골목` : `${ALLEY_LABELS[from.alley]} → ${ALLEY_LABELS[to.alley]} 골목`} · 경로를 확인하지 못해 거리 · 시간을 보여주지 않아요
            </div>
          </div>
        </div>
      </section>

      <h2 className={styles.title}>지도 앱으로 열기</h2>
      <div className={styles.apps}>
        {MAP_APPS.map((app, index) => {
          const className = `${buttonStyles.button} ${index === 0 ? buttonStyles.primary : buttonStyles.secondary} ${styles.app}`;
          return real ? (
            <a key={app.key} href={app.url(from, to)} target="_blank" rel="noopener noreferrer" className={className}>
              {app.name}
            </a>
          ) : (
            <button key={app.key} type="button" className={className} onClick={() => setPreview(app.name)}>
              {app.name}
            </button>
          );
        })}
      </div>
      {preview && (
        <div className={styles.preview} role="status">
          <span className={styles.previewBadge}>시연 미리보기</span>
          <div className={styles.previewTitle}>{preview} 도보 길찾기</div>
          <div className={styles.cap}>
            출발 {from.name} · 도착 {to.name}
            <br />
            실제 위치가 확인되지 않은 시연용 가게라 {preview} 앱을 열지 않아요. 실제 가게라면 이 버튼이 앱을 열어요.
          </div>
        </div>
      )}
      <Link to="/reservations" className={`${reserveStyles.lightButton} ${reserveStyles.linkButton}`}>
        내 예약으로 돌아가기
      </Link>
    </main>
  );
}

/** 걷는 사람(목업 GuestTrips · GuestNav 아이콘) */
export function WalkIcon({ size = 16 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <circle cx="13" cy="4.5" r="1.8" />
      <path d="M9 21l2-6-2-2 1.5-5 3 1.5 2.5 2.5M11 15l3 2.5V21M7 11l-1 3" />
    </svg>
  );
}

/** 사진 위 표시: 점 + 이름표(목업 GuestNav) */
function Marker({ pin, label }) {
  return (
    <>
      <span className={styles.dot} style={{ left: `${pin.left}%`, top: `${pin.top}%` }} aria-hidden="true" />
      <span className={styles.label} style={{ left: `${pin.left}%`, top: `${pin.top}%` }}>
        {label}
      </span>
    </>
  );
}

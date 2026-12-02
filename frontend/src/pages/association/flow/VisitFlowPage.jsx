import { useEffect, useState } from 'react';
import { ApiError } from '@/api/client.js';
import { getVisitFlows } from '@/api/analytics.js';
import { useStores } from '@/map/useStores.js';
import FlowMap from './FlowMap.jsx';
import { TOP_LINES, countText } from './flowLinks.js';
import styles from './VisitFlowPage.module.css';

const LIST_PREVIEW = 10; // 연결별 목록을 처음에 보여 주는 줄 수

const METRICS = Object.freeze([
  { key: 'moves', label: '확인된 방문 이동', legend: '선 굵기 = 확인된 연계 방문 수(두 방향 합)', note: '같은 날 연달아 방문 완료가 확인된 경우만 집계해요.' },
  { key: 'exposures', label: '추천 노출', legend: '선 굵기 = 추천 노출 수(두 방향 합)', note: '앞 가게를 볼 때 뒤 가게를 추천 카드로 보여준 횟수예요. 실제 이동과는 따로 세요.' },
]);

/** 옆으로 밀리는 지도(폰)를 처음 한 번 가운데로 맞춘다. 넓은 화면은 밀 곳이 없어 그대로 */
const centerOnce = (node) => {
  if (node && !node.dataset.centered) {
    node.scrollLeft = (node.scrollWidth - node.clientWidth) / 2;
    node.dataset.centered = '1';
  }
};


/**
 * 상인회 방문 흐름(A-03, A21 · FR-ANL-03 · 05). 확정 목업 AssocFlow: 동네 그림 위 15곳과 그 사이 연결선(선 굵기 = 확인된 연계 방문 수),
 * 인기 연결 TOP 3. '확인된 방문 이동'과 '추천 노출'은 전환으로 나눠 보여주고(목업에 없음, 명세), 연결별 숫자는 5명 미만이면 '5명 미만'.
 * 지도에서 가게 이름을 누르면 그 가게의 연결만 진하게 보이고, 아래 연결별 목록도 그 가게 것만 남는다.
 * 업종별 이동 비율 · 시간대별 예약(FR-ANL-08)은 여유라 넣지 않았다.
 */
export default function VisitFlowPage() {
  const [loaded, setLoaded] = useState(null); // { data } | { error }
  const [metricKey, setMetricKey] = useState('moves');
  const [focus, setFocus] = useState(null); // 지도에서 고른 가게 ID
  const [showAll, setShowAll] = useState(false); // 지도에 모든 연결을 그릴지(기본은 많은 순 위 몇 개만)
  const [expanded, setExpanded] = useState(false); // 연결별 목록을 모두 펼칠지

  useEffect(() => {
    let active = true;
    getVisitFlows()
      .then((data) => active && setLoaded({ data }))
      .catch((error) => active && setLoaded({ error }));
    return () => {
      active = false;
    };
  }, []);

  const { stores } = useStores();
  const storeName = (id) => stores.find((store) => store.id === id)?.name ?? '가게';
  const metric = METRICS.find((item) => item.key === metricKey);
  const links = loaded?.data?.links ?? [];
  const listed = links
    .filter((link) => link[metricKey].belowMinimum || link[metricKey].count > 0)
    .filter((link) => !focus || link.fromStoreId === focus || link.toStoreId === focus)
    .sort((a, b) => (b[metricKey].count ?? 0) - (a[metricKey].count ?? 0) || Number(a[metricKey].belowMinimum) - Number(b[metricKey].belowMinimum));
  // 많은 순 위 몇 개만 먼저 보여 주고 나머지는 펼친다. 가게를 골랐을 때는 그 가게 연결뿐이라 줄이지 않는다
  const visible = focus || expanded ? listed : listed.slice(0, LIST_PREVIEW);

  return (
    <main className={styles.page}>
      <h1 className={styles.title}>가게와 가게 사이의 연결</h1>

      <div className={styles.metrics} role="tablist" aria-label="보여줄 기록">
        {METRICS.map((item) => (
          <button
            key={item.key}
            type="button"
            role="tab"
            aria-selected={item.key === metricKey}
            className={item.key === metricKey ? `${styles.metric} ${styles.metricOn}` : styles.metric}
            onClick={() => setMetricKey(item.key)}
          >
            {item.label}
          </button>
        ))}
      </div>

      {/* 지도 위 보기 전환: 많은 연결만 · 전체. 가게를 고르면 그 가게 연결만(고른 동안에는 전환 대신 '선택 풀기') */}
      <div className={styles.focusBar}>
        {focus ? (
          <>
            <span role="status">{storeName(focus)}의 연결만 보는 중</span>
            <button type="button" onClick={() => setFocus(null)}>
              선택 풀기
            </button>
          </>
        ) : (
          <>
            <span>{showAll ? '가게 점을 눌러 그 가게의 연결 보기' : `많은 연결 ${TOP_LINES}개`}</span>
            <div className={styles.toggle} role="group" aria-label="지도에 그릴 연결">
              <button type="button" aria-pressed={!showAll} onClick={() => setShowAll(false)}>
                많은 {TOP_LINES}개
              </button>
              <button type="button" aria-pressed={showAll} onClick={() => setShowAll(true)}>
                전체
              </button>
            </div>
          </>
        )}
      </div>
      <div className={styles.card}>
        {/* 폰에서는 지도를 더 넓게 그리고 옆으로 밀어 본다. 처음에는 가운데를 보여 준다 */}
        <div className={styles.mapScroller} ref={centerOnce}>
          <FlowMap stores={stores} links={links} metric={metricKey} label={`${stores.length}개 가게 ${metric.label} 지도`} showAll={showAll} focus={focus} onFocus={setFocus} />
        </div>
        <p className={styles.scrollHint}>지도를 옆으로 밀어서 볼 수 있어요</p>
      </div>
      <p className={styles.legend}>
        {metric.legend}이고, 선 위 숫자도 두 방향 합이에요. 가게 점이나 이름을 누르면 그 가게의 연결만, 선에 마우스를 올리면 방향별 숫자를 보여 줘요.
        <br />
        {metric.note} '전체'에서는 처음에 선 없이 점만 보이고, 5명 미만 연결은 점선이에요.
      </p>

      {!loaded && <p className={styles.cap}>방문 흐름을 불러오는 중이에요…</p>}
      {loaded?.error && (
        <p className={styles.cap} role="alert">
          {loaded.error instanceof ApiError && loaded.error.status === 403 ? '상인회만 볼 수 있어요.' : '방문 흐름을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.'}
        </p>
      )}

      {loaded?.data && (
        <div className={styles.lists}>
          <section>
            <h2 className={styles.sectionTitle}>인기 연결 TOP 3</h2>
            <div className={`${styles.card} ${styles.listCard}`}>
              {loaded.data.top.length === 0 && <p className={styles.cap}>아직 확인된 연계 방문이 없어요.</p>}
              {loaded.data.top.map((link, index) => (
                <div key={`${link.fromStoreId}-${link.toStoreId}`} className={styles.row}>
                  <span className={styles.rank}>{index + 1}</span>
                  <span className={styles.rowName}>
                    {storeName(link.fromStoreId)} → {storeName(link.toStoreId)}
                  </span>
                  <b className={styles.num}>{countText(link.moves)}</b>
                </div>
              ))}
            </div>
            <p className={styles.cap}>확인된 방문 이동 기준이에요.</p>
          </section>

          <section>
            <h2 className={styles.sectionTitle}>
              {focus ? `${storeName(focus)} ` : ''}연결별 {metric.label} <span className={styles.count}>{listed.length}</span>
            </h2>
            <div className={`${styles.card} ${styles.listCard} ${styles.listGrid}`}>
              {listed.length === 0 && <p className={styles.cap}>아직 기록이 없어요.</p>}
              {visible.map((link) => (
                <div key={`${link.fromStoreId}-${link.toStoreId}`} className={`${styles.row} ${styles.rowCompact}`}>
                  <span className={styles.rowName}>
                    {storeName(link.fromStoreId)} → {storeName(link.toStoreId)}
                  </span>
                  <b className={link[metricKey].belowMinimum ? `${styles.num} ${styles.hidden}` : styles.num}>{countText(link[metricKey])}</b>
                </div>
              ))}
            </div>
            {listed.length > visible.length || (expanded && !focus && listed.length > LIST_PREVIEW) ? (
              <button type="button" className={styles.moreButton} aria-expanded={expanded} onClick={() => setExpanded(!expanded)}>
                {expanded ? '접기' : `전체 ${listed.length}개 보기`}
              </button>
            ) : null}
          </section>
        </div>
      )}
    </main>
  );
}

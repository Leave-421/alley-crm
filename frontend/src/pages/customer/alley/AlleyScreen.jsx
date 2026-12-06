import { Link, useParams, useSearchParams } from 'react-router';
import AlleyScroll from '@/map/AlleyScroll.jsx';
import { ALLEYS } from '@/map/storeCatalog.js';
import { useStores } from '@/map/useStores.js';
import NotFoundPage from '@/pages/public/NotFoundPage.jsx';

/**
 * G-01 골목(3D 스크롤) · 가게 라우트 진입점(A1, #4).
 * `:alley`는 CONTRACTS.md 「3」 store.alley 값(front_gate · center · back_street).
 * `?focus=storeId` 쿼리로 들어오면 그 가게를 기준 가게로 고른 상태로 연다 —
 * 오늘의 코스(G-14, A20)에서 들어올 때 쓴다(FR-CRS-13).
 * 가게는 권역의 참여 가게 목록(GET /regions → /stores)을 받은 뒤에 그린다.
 */
export default function AlleyScreen() {
  const { alley } = useParams();
  const [searchParams] = useSearchParams();
  const { status, stores } = useStores();

  if (!ALLEYS.includes(alley)) return <NotFoundPage />;
  if (status === 'loading') return <div style={{ minHeight: '100dvh' }} aria-busy="true" />;
  if (status === 'error') {
    return (
      <main style={{ padding: '24px var(--layout-gutter)' }}>
        <p role="alert">가게 정보를 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.</p>
        <Link to="/alleys">골목 고르기로 돌아가기</Link>
      </main>
    );
  }

  const focus = searchParams.get('focus');
  // 추천 알림(G-11)으로 열면 `&reservation=기준예약ID`가 붙는다 — 그 가게 시트가 정식 코스 제안을 연다(#425)
  const reservation = focus ? searchParams.get('reservation') : null;
  // 추천 카드로 다른 골목 가게에 갈 때(A5)는 `&from=가게ID&fromAlley=골목`이 붙는다 — '이전 가게 다시 보기'(A37)로 돌아올 곳
  const from = focus ? searchParams.get('from') : null;
  const fromAlley = searchParams.get('fromAlley');
  const cameFrom = from && ALLEYS.includes(fromAlley) ? { storeId: from, alley: fromAlley } : null;
  // 추천 카드로 다른 골목 가게에 갈 때(A5)도 같은 라우트라, 골목 · 가게가 바뀌면 처음 상태로 다시 연다
  return (
    <AlleyScroll
      key={`${alley}:${focus ?? ''}:${reservation ?? ''}`}
      alley={alley}
      stores={stores}
      initialSelectedId={focus}
      proposalReservationId={reservation}
      cameFrom={cameFrom}
      backTo="/alleys"
    />
  );
}

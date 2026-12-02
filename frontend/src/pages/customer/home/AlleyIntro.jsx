import { useEffect, useRef, useState } from 'react';
import streetPhoto from '@/pages/customer/alleys/assets/street-center.webp';
import handCardPhoto from './assets/intro-hand-card.webp';
import pickPhoto from './assets/intro-pick.webp';
import { NEIGHBORHOOD_PHOTO } from './neighborhood.js';
import styles from './AlleyIntro.module.css';

const SEEN_KEY = 'alley-intro-seen'; // 탭(창)마다 한 번 — sessionStorage

// 바닥 장면 사진(596×765)과 그 안의 카드(가운데 · 높이 · 기울기, 원본 px)
const PICK = Object.freeze({ width: 596, height: 765 });
const PICK_CARD = Object.freeze({ cx: 228, cy: 396, width: 205, height: 349, angle: -18 });
// 카드를 든 손 사진(896×1200, 배경을 오려 낸 투명 이미지)과 그 안의 카드(가운데 · 높이)와 카드 사진 창 — 확대 기준점
const HAND = Object.freeze({ width: 896, height: 1200 });
const HAND_CARD = Object.freeze({ cx: 402, cy: 479, width: 310, height: 468 });
const CARD_PHOTO = Object.freeze({ width: 275, height: 325 });

// 타임라인(ms). 장면은 카드를 기준으로 이어진다 — 바닥 카드 자리에 나타난 '카드를 든 손'이 카드를 들어 올려 똑바로 세운다.
// 손 이미지는 배경이 투명해 기울여도 사각형 모서리가 드러나지 않는다. 배경은 보도블록이 아래로 빠지고 골목이 위에서 내려앉는다
const PUSH_MS = 1500; // 바닥 장면: 집는 동안 살짝 다가가다(~0.7s), 아래로 빠지며 흐려지고 사라진다(~1.5s)
const HAND_AT = 550; // 카드를 든 손이 바닥 카드와 같은 자리 · 각도 · 크기로 나타난다
const HAND_FADE = 120; // 나타나자마자 움직여 두 카드가 겹쳐 보이는 순간을 줄인다
const HAND_MS = 1050; // 나타난 뒤 들어 올려 똑바로 세우고 화면 가운데로(~1.6s)
const STREET_AT = 750; // 골목이 위에서 내려앉는다
const STREET_MS = 900;
const ZOOM_AT = 1900; // 카드 속으로 확대
const ZOOM_MS = 850;
const PHOTO_AT = 2350; // 실제 동네 사진이 흐리고 크게 나타나 또렷하게 자리 잡는다
const PHOTO_MS = 450; // 홈 카드로 줄어들기 전에 끝난다(두 축소가 겹치면 멈칫해 보인다)
const LAND_AT = 2800; // 홈 카드 규격으로 부드럽게 줄어들어 딱 맞게 안착
const LAND_MS = 900;
const easeOutCubic = (t) => 1 - (1 - t) ** 3;
const easeOutQuart = (t) => 1 - (1 - t) ** 4; // 홈 카드 안착: 지나치지 않고 감속하며 딱 맞게 멈춘다
const OUT = 'cubic-bezier(0.22, 1, 0.36, 1)';
const IN_OUT = 'cubic-bezier(0.45, 0, 0.55, 1)';
const SPEED_UP = 'cubic-bezier(0.6, 0, 0.9, 0.45)';

function shouldPlay() {
  try {
    if (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return false;
    return !sessionStorage.getItem(SEEN_KEY);
  } catch {
    return false; // 저장소를 못 쓰면(사생활 보호 모드 등) 연출 없이 바로 홈
  }
}

/**
 * 시작 연출(약 3.85초): 앱을 연 창에서 처음 홈에 올 때 한 번.
 * 보도블록 위의 홈 카드('대학가 동네')를 손이 집는다 → 카드가 위로 들리며 똑바로 서고 화면 가운데로 커져,
 * 흐린 골목을 배경으로 손에 든 카드와 겹쳐 이어진다 → 카드 속으로 화면 끝까지 확대되며 실제 동네 사진으로 바뀐다
 * → 홈 '대학가 동네' 카드 사진 자리(data-intro-landing) 규격으로 부드럽게 줄어들어 딱 맞게 안착한다.
 * 누르면 바로 건너뛴다. 애니메이션 감소 설정이면 보여주지 않는다.
 */
export default function AlleyIntro() {
  const [playing, setPlaying] = useState(shouldPlay);
  const boxRef = useRef(null);
  const pickRef = useRef(null);
  const liftRef = useRef(null);
  const zoomRef = useRef(null);
  const streetRef = useRef(null);
  const handRef = useRef(null);
  const photoRef = useRef(null);
  const photoImgRef = useRef(null);

  useEffect(() => {
    if (!playing) return undefined;
    try {
      sessionStorage.setItem(SEEN_KEY, '1');
    } catch (error) {
      console.warn('시작 연출 기록을 남기지 못했어요.', error);
    }
    const box = boxRef.current;
    const pick = pickRef.current;
    const lift = liftRef.current;
    const zoomLayer = zoomRef.current;
    const street = streetRef.current;
    const hand = handRef.current;
    const photo = photoRef.current;
    const photoImg = photoImgRef.current;
    if (!box || !pick || !lift || !zoomLayer || !street || !hand || !photo || !photoImg || !document.querySelector('[data-intro-landing]')) {
      setPlaying(false);
      return undefined;
    }

    const vw = window.innerWidth;
    const vh = window.innerHeight;
    // 정면 장면: 손 사진의 88% 지점이 화면 아래 끝에 오게 키운다(팔은 화면 밖으로, 생성 표시는 화면 밖에). 카드 가운데는 (화면 가운데, 45%)
    const handScale = vh / (HAND.height * 0.88);
    const cardX = vw / 2;
    const cardY = vh * 0.45;
    Object.assign(hand.style, {
      left: `${cardX - HAND_CARD.cx * handScale}px`,
      top: `${cardY - HAND_CARD.cy * handScale}px`,
      width: `${HAND.width * handScale}px`,
      height: `${HAND.height * handScale}px`,
    });
    // 바닥 장면: 사진은 폭 min(화면, 화면 높이 × 사진 비율) · 높이 화면 전체 칸에 cover로 그려진다 — 같은 계산으로 카드의 화면 위치를 구한다
    const boxW = Math.min(vw, (vh * PICK.width) / PICK.height);
    const k = Math.max(boxW / PICK.width, vh / PICK.height);
    const pickX = (vw - boxW) / 2 + (boxW - PICK.width * k) / 2 + PICK_CARD.cx * k;
    const pickY = (vh - PICK.height * k) / 2 + PICK_CARD.cy * k;
    pick.style.transformOrigin = `${pickX}px ${pickY}px`;
    // 카드를 든 손의 시작 모습: 바닥 카드와 같은 자리 · 각도 · 크기(손 이미지 안의 카드 가운데를 기준으로)
    hand.style.transformOrigin = `${HAND_CARD.cx * handScale}px ${HAND_CARD.cy * handScale}px`;
    // 두 사진의 카드 가로세로 비율이 조금 달라서 높이 · 폭 맞춤의 중간값으로 키운다
    const startScale = ((PICK_CARD.height * k) / (HAND_CARD.height * handScale) + (PICK_CARD.width * k) / (HAND_CARD.width * handScale)) / 2;
    const onFloor = `translate(${pickX - cardX}px, ${pickY - cardY}px) rotate(${PICK_CARD.angle}deg) scale(${startScale})`;
    zoomLayer.style.transformOrigin = `${cardX}px ${cardY}px`;
    const zoom = Math.max(vw / (CARD_PHOTO.width * handScale), vh / (CARD_PHOTO.height * handScale)) * 1.05;

    const steps = [
      // 바닥 장면: 집는 동안 살짝 다가가다, 고개를 들듯 아래로 빠지며 살짝 흐려지고 사라진다(기울이지 않는다)
      pick.animate(
        [
          { offset: 0, opacity: 1, transform: 'translateY(0) scale(1)', filter: 'blur(0px)', easing: IN_OUT },
          { offset: 0.4, opacity: 1, transform: 'translateY(-1%) scale(1.03)', filter: 'blur(0px)', easing: IN_OUT },
          { offset: 0.72, opacity: 0.25, transform: 'translateY(14%) scale(1.03)', filter: 'blur(4px)', easing: 'linear' },
          { offset: 1, opacity: 0, transform: 'translateY(28%) scale(1.03)', filter: 'blur(6px)' },
        ],
        { duration: PUSH_MS, fill: 'both' },
      ),
      // 골목: 위에서 내려앉으며 또렷해진다(카메라가 고개를 드는 것처럼)
      street.animate(
        [
          { opacity: 0, transform: 'translateY(-10%) scale(1.14)', filter: 'blur(10px) brightness(0.84)' },
          { opacity: 1, transform: 'translateY(0) scale(1.06)', filter: 'blur(6px) brightness(0.86)' },
        ],
        { duration: STREET_MS, delay: STREET_AT, easing: OUT, fill: 'both' },
      ),
      // 손: 바닥 카드 자리에 나타나, 카드를 들어 올리며 똑바로 세우고 화면 가운데로 온다(흔들림 없음)
      hand.animate(
        [
          { offset: 0, opacity: 0, transform: onFloor },
          { offset: HAND_FADE / HAND_MS, opacity: 1, transform: onFloor, easing: IN_OUT },
          { offset: 1, opacity: 1, transform: 'translate(0, 0) rotate(0deg) scale(1)' },
        ],
        { duration: HAND_MS, delay: HAND_AT, fill: 'both' },
      ),
      // 카드 속으로: 한 번 물러섰다가 확 빨라지며 끝까지 확대(빠른 구간에 움직임 번짐). 골목도 함께 다가간다
      zoomLayer.animate(
        [
          { offset: 0, transform: 'translateY(0) scale(1)', filter: 'blur(0px)', easing: IN_OUT },
          { offset: 0.2, transform: 'translateY(0) scale(0.96)', filter: 'blur(0px)', easing: SPEED_UP },
          { offset: 1, transform: `translateY(${vh / 2 - cardY}px) scale(${zoom})`, filter: 'blur(5px)' },
        ],
        { duration: ZOOM_MS, delay: ZOOM_AT, fill: 'forwards' },
      ),
    ];

    // 실제 동네 사진 → 홈 카드. 홈 카드 자리는 연출 도중 가게 목록 · 오늘의 코스가 불러와지며 밀려날 수 있어서,
    // 매 프레임 홈 카드 자리를 다시 재고 그에 맞춰 그린다 — 카드가 도중에 움직여도 끝나는 순간에는 정확히 겹친다
    let frameId = 0;
    const photoTimer = setTimeout(() => {
      const startedAt = performance.now();
      const landFrom = LAND_AT - PHOTO_AT;
      const frame = (now) => {
        const target = document.querySelector('[data-intro-landing]')?.getBoundingClientRect();
        if (!target) {
          setPlaying(false);
          return;
        }
        const elapsed = now - startedAt;
        const appear = easeOutCubic(Math.min(1, elapsed / PHOTO_MS)); // 흐리고 크게 나타나 또렷하게
        const land = easeOutQuart(Math.min(1, Math.max(0, (elapsed - landFrom) / LAND_MS))); // 지나치지 않고 감속하며 쏙
        // 사진은 홈 카드 자리 · 크기로 그리고(잘림이 홈 카드와 같다), 화면을 덮을 만큼 비율 그대로 키웠다가 제자리로 줄인다
        const cover = Math.max(vw / target.width, vh / target.height);
        const scale = (cover + (1 - cover) * land) * (1 + 0.25 * (1 - appear));
        const dx = (vw / 2 - (target.left + target.width / 2)) * (1 - land);
        const dy = (vh / 2 - (target.top + target.height / 2)) * (1 - land);
        Object.assign(photoImg.style, {
          left: `${target.left}px`,
          top: `${target.top}px`,
          width: `${target.width}px`,
          height: `${target.height}px`,
          opacity: String(appear),
          filter: appear < 1 ? `blur(${14 * (1 - appear)}px)` : 'none',
          transform: `translate(${dx}px, ${dy}px) scale(${scale})`,
        });
        // 바깥 테두리는 화면 전체에서 홈 카드 자리로 좁혀진다
        photo.style.clipPath = `inset(${target.top * land}px ${(vw - target.right) * land}px ${(vh - target.bottom) * land}px ${target.left * land}px round ${18 * land}px)`;
        if (elapsed < landFrom + LAND_MS) frameId = requestAnimationFrame(frame);
        else setPlaying(false);
      };
      frameId = requestAnimationFrame(frame);
    }, PHOTO_AT);
    const landTimer = setTimeout(() => (box.dataset.landing = 'true'), LAND_AT); // 바탕을 걷어 홈이 드러난다
    return () => {
      clearTimeout(photoTimer);
      clearTimeout(landTimer);
      cancelAnimationFrame(frameId);
      steps.forEach((animation) => animation.cancel());
    };
  }, [playing]);

  if (!playing) return null;
  return (
    <button ref={boxRef} type="button" className={styles.intro} aria-label="시작 화면 건너뛰기" onClick={() => setPlaying(false)}>
      {/* 장면 1: 보도블록 위에서 카드를 집는다(넓은 화면의 양옆은 어두운 바닥 톤으로 녹아든다) */}
      <span ref={pickRef} className={styles.scene}>
        <img src={pickPhoto} alt="" className={styles.shot} />
      </span>
      {/* 장면 2: 골목 높이 — 흐린 골목을 배경으로 카드를 든 손 */}
      <span ref={liftRef} className={styles.scene}>
        <span ref={zoomRef} className={styles.zoom}>
          <img ref={streetRef} src={streetPhoto} alt="" className={styles.street} />
          <img ref={handRef} src={handCardPhoto} alt="" className={styles.hand} />
        </span>
      </span>
      {/* 실제 동네 사진: 처음부터 홈 카드 자리 · 비율로 그려 두고(사진 잘림이 홈 카드와 같다), 키워서 화면을 덮었다가 줄인다 */}
      <span ref={photoRef} className={styles.landing}>
        <img ref={photoImgRef} src={NEIGHBORHOOD_PHOTO} alt="" className={styles.photo} />
      </span>
    </button>
  );
}

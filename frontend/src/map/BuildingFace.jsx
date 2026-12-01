import { memo } from 'react';
import { buildingMetrics } from './alleyIllustrations.js';
import styles from './BuildingFace.module.css';

/** 간판 칸에 이름이 들어가도록 글자 크기(원본 px)를 정한다. 넘치면 두 줄(세로 간판에는 이름을 쓰지 않는다) */
function signFont(name, box) {
  const chars = Math.max(1, [...name.replace(/\s/g, '')].length);
  const single = (box.w * 0.84) / chars;
  if (single >= box.h * 0.32 || chars <= 4) return { size: Math.min(single, box.h * 0.66), lines: 1 };
  return { size: Math.min((box.w * 0.84) / Math.ceil(chars / 2), box.h * 0.38), lines: 2 };
}

/**
 * 건물 정면 한 장. 아래(땅)에 붙여 폭 width로 그리고, 가게면 사진 속 간판 자리에 실제 가게 이름을 덮어 쓴다 —
 * 골목 장면 · 도크 썸네일 · 시트 사진 어디서 보든 떠 있는 표지판과 같은 이름이 보이게.
 * 높이는 그림 비율대로라 칸(390)보다 조금 높을 수 있다(부모 아래에 붙여 위로 넘친다).
 */
// 골목은 스크롤 1px마다 다시 그려진다 — props(건물 · 이름 · 폭)가 같으면 건물 정면은 다시 그리지 않는다
export default memo(function BuildingFace({ building, name, width, className, style, unlit = false }) {
  const { scale, scaleY, offsetX, offsetY, height } = buildingMetrics(building, width);
  const [left, right] = building.opaque;
  // 지붕선 위 · 벽 양옆 바깥(투명 여백, 벽 밖으로 튀어나온 간판)은 그리지 않는다
  const clip = `inset(${-offsetY}px ${(building.w - right - 1) * scale}px 0px ${left * scale}px)`;
  return (
    <div className={className ? `${styles.face} ${className}` : styles.face} style={{ ...style, width, height }}>
      {building.fill != null && <span className={styles.backing} style={{ top: Math.max(0, offsetY + building.fill * scaleY) }} />}
      <img
        src={building.src}
        alt=""
        draggable="false"
        className={styles.image}
        style={{ left: offsetX, top: offsetY, width: building.w * scale, height: building.h * scaleY, clipPath: clip }}
      />
      {/* 참여 가게가 아닌 건물: 사진 속 상호를 가리되 이름 없이 불 꺼진 간판으로(누를 수 있는 가게만 눈에 띄게) */}
      {unlit &&
        building.signs?.map((box) => (
          <span
            key={`${box.x}-${box.y}`}
            aria-hidden="true"
            className={[styles.sign, styles.unlit, box.vertical && styles.vertical].filter(Boolean).join(' ')}
            style={{ left: offsetX + box.x * scale, top: offsetY + box.y * scaleY, width: box.w * scale, height: box.h * scaleY }}
          />
        ))}
      {/* 벽 끝 작은 세로 간판은 이름을 끼워 넣지 않고 바탕색만(가게 이름은 큰 간판 · 돌출 간판에) */}
      {!unlit &&
        building.signs?.filter((box) => box.vertical).map((box) => (
          <span
            key={`${box.x}-${box.y}`}
            aria-hidden="true"
            className={[styles.sign, styles.lightbox, styles.vertical].join(' ')}
            style={{ left: offsetX + box.x * scale, top: offsetY + box.y * scaleY, width: box.w * scale, height: box.h * scaleY, backgroundColor: box.color }}
          />
        ))}
      {name &&
        !unlit &&
        building.signs?.filter((box) => !box.vertical).map((box) => {
          const font = signFont(name, box);
          const kind = box.painted ? 'painted' : (box.kind ?? 'lightbox');
          const classes = [styles.sign, styles[kind], box.serif && styles.serif];
          return (
            <span
              key={`${box.x}-${box.y}`}
              className={classes.filter(Boolean).join(' ')}
              style={{
                left: offsetX + box.x * scale,
                top: offsetY + box.y * scaleY,
                width: box.w * scale,
                height: box.h * scaleY,
                backgroundColor: box.color,
                color: box.ink,
                fontSize: font.size * scale,
                lineHeight: font.lines === 2 ? 1.12 : 1,
              }}
            >
              <span className={styles.text}>{name}</span>
            </span>
          );
        })}
    </div>
  );
});

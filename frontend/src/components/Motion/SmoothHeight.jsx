import { motion, useReducedMotion } from 'motion/react';
import { useLayoutEffect, useRef, useState } from 'react';

/**
 * 안의 내용 높이가 바뀌면(불러오는 중 → 목록, 칸 수 변화, 화면 폭 변화로 줄바꿈) 높이를 부드럽게 따라간다.
 * 아래 내용이 툭 밀리거나 당겨지는 점멸을 막는다. 화면 폭이 바뀌어도 ResizeObserver로 다시 잰다.
 */
export default function SmoothHeight({ children, className, duration = 0.3 }) {
  const inner = useRef(null);
  const [height, setHeight] = useState('auto');
  const [moving, setMoving] = useState(false); // 움직일 때만 잘라 낸다(멈춰 있을 때 포커스 테두리 · 톡 튀는 칸이 잘리지 않게)
  const reduce = useReducedMotion();
  useLayoutEffect(() => {
    const el = inner.current;
    if (!el) return undefined;
    const observer = new ResizeObserver(([entry]) => setHeight(entry.borderBoxSize?.[0]?.blockSize ?? el.offsetHeight));
    observer.observe(el);
    return () => observer.disconnect();
  }, []);
  return (
    <motion.div
      className={className}
      style={{ overflow: moving ? 'hidden' : 'visible' }}
      onAnimationStart={() => setMoving(true)}
      onAnimationComplete={() => setMoving(false)}
      initial={false}
      animate={{ height }}
      transition={reduce ? { duration: 0 } : { duration, ease: [0.22, 1, 0.36, 1] }}
    >
      <div ref={inner} style={{ display: 'flow-root' }}>
        {children}
      </div>
    </motion.div>
  );
}

import { useEffect, useRef } from 'react';
import { animate, useReducedMotion } from 'motion/react';

/** 숫자가 이전 값에서 새 값으로 올라가거나 내려가며 바뀐다. 움직임 줄이기 설정이면 바로 바뀐다 */
export default function AnimatedNumber({ value, duration = 0.6 }) {
  const ref = useRef(null);
  const from = useRef(0);
  const reduce = useReducedMotion();

  useEffect(() => {
    const node = ref.current;
    if (!node) return undefined;
    if (reduce) {
      node.textContent = String(value);
      from.current = value;
      return undefined;
    }
    const controls = animate(from.current, value, {
      duration,
      ease: [0.22, 1, 0.36, 1],
      onUpdate: (v) => {
        node.textContent = String(Math.round(v));
      },
    });
    from.current = value;
    return () => controls.stop();
  }, [value, duration, reduce]);

  return <span ref={ref}>{reduce ? value : 0}</span>;
}

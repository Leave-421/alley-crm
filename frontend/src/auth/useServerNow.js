import { useEffect, useState } from 'react';
import { getClock } from '@/api/demoClock.js';

/** 서버 기준 '지금'(ms). 시연 시계(D18)를 켜면 서버 시각이 앞당겨져 있어서 먼저 묻고, 시연 도구가 꺼져 있거나(404) 실패하면 기기 시각 */
export function loadServerNowMs() {
  return getClock()
    .then((clock) => Date.parse(clock.now))
    .catch(() => Date.now())
    .then((ms) => (Number.isNaN(ms) ? Date.now() : ms));
}

/**
 * 손님 화면의 '지금'(예정 · 지난 예약, 지연 입력 기한). 브라우저 시계 대신 서버(시연) 시각을 쓴다.
 * enabled가 false면(로그인 안 함 — 시연 시계 조회는 로그인 필요) 묻지 않고 null. 받기 전에도 null.
 */
export function useServerNow(enabled = true) {
  const [nowMs, setNowMs] = useState(null);
  useEffect(() => {
    if (!enabled) return undefined;
    let active = true;
    loadServerNowMs().then((ms) => active && setNowMs(ms));
    return () => {
      active = false;
    };
  }, [enabled]);
  return nowMs;
}

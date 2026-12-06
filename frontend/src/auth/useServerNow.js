import { useEffect, useState } from 'react';
import { getClock } from '@/api/demoClock.js';

/** 화면을 열어 둔 동안 '지금'을 다시 계산하는 간격(B34 #562) */
const TICK_MS = 30_000;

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
 *
 * 한 번 받은 서버 시각과 기기 시각의 차이(offset)를 두고, 화면을 열어 둔 동안 TICK_MS마다 기기 시각 + 차이로 다시 계산한다.
 * 다시 보이거나(visibilitychange) 창에 돌아오면(focus) 서버 시각을 다시 받아 차이를 맞춘다(시연 시계를 그사이 바꿨을 수 있음).
 * 다시 받는 동안에도 이전 값을 그대로 둬서 화면이 비지 않는다.
 */
export function useServerNow(enabled = true) {
  const [offsetMs, setOffsetMs] = useState(null);
  const [deviceMs, setDeviceMs] = useState(() => Date.now());

  useEffect(() => {
    if (!enabled) return undefined;
    let active = true;
    let syncing = false;
    const sync = () => {
      if (syncing) return;
      syncing = true;
      const startedAt = Date.now();
      loadServerNowMs().then((serverMs) => {
        syncing = false;
        if (!active) return;
        const now = Date.now();
        // 응답을 기다린 시간의 절반만큼 서버 시각이 흘렀다고 본다
        setOffsetMs(serverMs + (now - startedAt) / 2 - now);
        setDeviceMs(now);
      });
    };
    const onVisible = () => {
      if (document.visibilityState === 'visible') sync();
    };
    sync();
    const timer = setInterval(() => setDeviceMs(Date.now()), TICK_MS);
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('focus', sync);
    return () => {
      active = false;
      clearInterval(timer);
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('focus', sync);
    };
  }, [enabled]);

  if (!enabled || offsetMs === null) return null;
  return Math.round(deviceMs + offsetMs);
}

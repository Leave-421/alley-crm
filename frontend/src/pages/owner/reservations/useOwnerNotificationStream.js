import { useEffect, useRef, useState } from 'react';

// 사장님 실시간 알림(C15, SSE) — CONTRACTS_API.md 「GET /api/v1/owner/notifications/stream」.
// 세션 쿠키로 인증하고(EventSource가 쿠키를 같이 보낸다) GET이라 CSRF 토큰이 필요 없다.
// 서버가 30분 뒤 닫으면 브라우저 EventSource가 다시 연결한다. 연결이 없을 때 생긴 알림은 다시 오지 않는다.
// 하트비트(F6 #589): 서버가 25초마다 `event: ping`을 보낸다. 중간 프록시가 서버 쪽만 끊긴 연결을 붙잡으면
// onerror가 오지 않으니, 연결을 요청한 때부터 ping · notification 없이 60초가 지나면 닫고 새로 연결한다.

export const OWNER_NOTIFICATION_STREAM_PATH = '/api/v1/owner/notifications/stream';

/** 이만큼 아무 이벤트가 없으면 연결이 죽은 것으로 본다(계약 C15 하트비트 — ping 두 번 넘게). */
export const STREAM_SILENCE_MS = 60_000;

/**
 * O-01이 받으면 예약 목록을 다시 불러오는 알림 종류(계약 C15, FR-NTF-01 #1).
 * D28(#460)부터 새 예약은 reservation_booked, 손님 변경은 reservation_changed(둘 다 바로 확정된 뒤)로 온다.
 */
export const RESERVATION_RELOAD_TYPES = Object.freeze(['reservation_booked', 'reservation_changed', 'reservation_canceled', 'delay_reported']);

/** 연결 상태: connecting 연결 중 · open 받는 중 · reconnecting 다시 연결하는 중 · closed 끊김(서버가 거절해 다시 연결하지 않음) */
export const STREAM_STATUS = Object.freeze({ CONNECTING: 'connecting', OPEN: 'open', RECONNECTING: 'reconnecting', CLOSED: 'closed' });

/**
 * 사장님 알림 스트림을 구독한다. 알림(`event: notification`)이 오면 onNotification(Notification)을 부른다.
 * 처음 말고 다시 연결됐을 때는 onReconnect()를 부른다(끊긴 동안 놓친 변경을 REST로 다시 불러오라고, 계약 C15).
 * 화면을 떠나면 연결을 닫는다. 지금 연결 상태를 돌려준다.
 */
export function useOwnerNotificationStream(onNotification, onReconnect) {
  const [status, setStatus] = useState(STREAM_STATUS.CONNECTING);
  // 화면이 다시 그려져도 연결을 다시 열지 않게 최신 콜백만 바꿔 끼운다
  const handlerRef = useRef(onNotification);
  const reconnectRef = useRef(onReconnect);
  useEffect(() => {
    handlerRef.current = onNotification;
    reconnectRef.current = onReconnect;
  }, [onNotification, onReconnect]);

  useEffect(() => {
    if (typeof EventSource === 'undefined') return undefined;
    let source = null;
    let silenceTimer = null;
    let openedBefore = false;

    const watch = () => {
      clearTimeout(silenceTimer);
      silenceTimer = setTimeout(restart, STREAM_SILENCE_MS);
    };
    function restart() {
      source.close();
      setStatus(STREAM_STATUS.RECONNECTING);
      connect();
    }
    function connect() {
      const current = new EventSource(OWNER_NOTIFICATION_STREAM_PATH);
      source = current;
      watch();
      current.onopen = () => {
        watch();
        setStatus(STREAM_STATUS.OPEN);
        if (openedBefore) reconnectRef.current?.();
        openedBefore = true;
      };
      // 끊기면 EventSource가 스스로 다시 연결한다. 서버가 401 · 403처럼 거절하면 닫히고 다시 연결하지 않는다
      current.onerror = () => {
        if (current.readyState !== EventSource.CLOSED) {
          setStatus(STREAM_STATUS.RECONNECTING);
          return;
        }
        clearTimeout(silenceTimer);
        setStatus(STREAM_STATUS.CLOSED);
      };
      current.addEventListener('ping', watch);
      current.addEventListener('notification', (event) => {
        watch();
        try {
          handlerRef.current?.(JSON.parse(event.data));
        } catch {
          // 모양이 다른 메시지는 무시한다
        }
      });
    }

    connect();
    return () => {
      clearTimeout(silenceTimer);
      source.close();
    };
  }, []);

  return status;
}

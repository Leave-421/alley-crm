import { sse } from 'msw/sse';
import { getMockAccount } from '../session.js';
import { addMockIncomingReservation } from './reservation.js';

// CONTRACTS_API.md 「1」의 사장님 실시간 알림(C15, SSE) 목.
// 목에서 새 예약을 받아 보도록, 사장님이 연결하고 몇 초 뒤 오늘 날짜에 새 예약(바로 확정, D28)을 하나 넣고
// `reservation_booked` 알림을 보낸다(탭마다 한 번). 실제 서버는 손님 예약이 확정되면 보낸다.
// 사장님이 아니면 보내지 않는다(실제 서버는 401 · 403 JSON으로 거절한다).

// 하트비트(C15, F6 #589): 실제 서버처럼 열린 연결마다 25초마다 `event: ping`, `data: {}`(id 없음)를 보낸다.

const FIRST_EVENT_DELAY_MS = 4000;
const HEARTBEAT_MS = 25_000;
let sentOnce = false;
let heartbeat = null;
let nextNotificationId = 9000;

const todayKey = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date());

export const ownerNotificationStreamHandlers = [
  sse('/api/v1/owner/notifications/stream', ({ client }) => {
    if (getMockAccount()?.role !== 'owner') {
      client.close();
      return;
    }
    // 워커 목에서는 브라우저가 연결을 닫아도 알려 주지 않을 때가 있어, 닫힌 연결에 계속 보내지 않게
    // 탭의 마지막 연결 하나에만 보낸다(화면은 연결을 하나만 연다).
    clearInterval(heartbeat);
    heartbeat = setInterval(() => client.send({ event: 'ping', data: '{}' }), HEARTBEAT_MS);
    if (sentOnce) return;
    sentOnce = true;
    setTimeout(() => {
      const reservationId = addMockIncomingReservation(todayKey());
      const notification = {
        id: String(nextNotificationId++),
        type: 'reservation_booked',
        payload: { reservationId },
        readAt: null,
        createdAt: new Date().toISOString(),
      };
      client.send({ event: 'notification', id: notification.id, data: JSON.stringify(notification) });
    }, FIRST_EVENT_DELAY_MS);
  }),
];

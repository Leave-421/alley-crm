import { ApiError, api } from '@/api/client.js';

/*
 * 탐색 기록(CONTRACTS_API.md 3.1 · 3.3 · 3.11) 공통 큐.
 *
 * 익명 방문자 쿠키(alley_vid)는 쿠키가 없는 첫 탐색 기록 응답에서 서버가 발급한다. 첫 기록들을 동시에 보내면 요청마다
 * 새 방문자가 생겨(한 브라우저에 방문자 여럿) 로그인 뒤 한쪽만 회원에 이어진다. 그래서 탐색 기록은 모두 이 큐 하나로
 * 차례로 보낸다 — 앞 요청이 끝나(쿠키가 반영돼) 다음 요청을 보낸다. 실패한 요청은 뒤 요청을 막지 않는다.
 *
 * 로그인 · 로그아웃 · 비회원 조회처럼 손님이 바뀌는 요청은 changeVisitor로 같은 줄에 세운다. 그 전에 줄 서 있던 탐색 기록은
 * 보내지 않고 버린다(이전 손님의 기록이 다음 손님에 이어지지 않게). 이미 보내고 있던 한 건은 그 전 손님 쿠키로 끝난다.
 * ponytail: 탭 하나 안에서만 줄을 세운다. 여러 탭에서 동시에 처음 들어오는 경우는 범위 밖(E 협의).
 */

let tail = Promise.resolve();
let generation = 0;

function enqueue(run) {
  const result = tail.then(run);
  tail = result.catch(() => {}); // 실패해도 다음 요청은 보낸다
  return result;
}

/** 탐색 기록 한 건을 줄 세워 보낸다. 줄 서 있는 동안 손님이 바뀌면 보내지 않고 실패로 끝낸다 */
export function queueBrowsingRecord(send) {
  const queuedFor = generation;
  return enqueue(() => {
    if (queuedFor !== generation) {
      throw new ApiError({ status: 0, code: null, message: '손님이 바뀌어 보내지 않은 탐색 기록이에요.' });
    }
    return send();
  });
}

/** 손님이 바뀌는 요청(로그인 · 로그아웃 · 비회원 조회). 줄 서 있던 탐색 기록을 버리고, 이 요청이 끝난 뒤의 기록부터 새 손님으로 보낸다 */
export function changeVisitor(send) {
  generation += 1;
  return enqueue(send);
}

/** 가게 클릭 기록(3.3, 누구나, 204). 지도에서 가게를 눌러 확대할 때마다 한 번 */
export function recordStoreClick(storeId) {
  return queueBrowsingRecord(() => api.post('/api/v1/store-clicks', { storeId }));
}

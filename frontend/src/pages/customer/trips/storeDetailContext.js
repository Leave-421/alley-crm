import { createContext } from 'react';

/**
 * 내 예약(G-04)의 가게 상세 열기(B35 #563). 값은 open(target, opener) 함수.
 * 제공자가 없는 화면(비회원 예약 조회 등)에서는 null이라 가게 이름이 그냥 글자로 보인다.
 */
export const StoreDetailContext = createContext(null);

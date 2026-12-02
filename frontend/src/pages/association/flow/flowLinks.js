// 방문 흐름 지도(FlowMap)와 그 화면들이 같이 쓰는 값

export const TOP_LINES = 5; // 기본 보기에서 그리는 연결 수(많은 순)

/** 연결 한 방향의 수: '12건' 또는 숨긴 묶음이면 '5명 미만'(FR-ANL-05) */
export const countText = (group) => (group.belowMinimum ? '5명 미만' : `${group.count.toLocaleString('ko-KR')}건`);

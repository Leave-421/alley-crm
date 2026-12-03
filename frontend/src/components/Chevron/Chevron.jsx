/**
 * 동그라미 버튼 속 화살표(이전 · 다음). 글자 '‹ ›'는 글꼴마다 작고 한쪽으로 쏠려 보여 선 아이콘으로 그린다.
 * 크기는 버튼 글자 크기를 따라간다(1.1em). 읽는 이름은 버튼의 aria-label이 맡는다.
 */
export default function Chevron({ direction = 'right' }) {
  return (
    <svg width="1.1em" height="1.1em" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" style={{ display: 'block' }}>
      <path d={direction === 'left' ? 'M14.5 5.5 8 12l6.5 6.5' : 'M9.5 5.5 16 12l-6.5 6.5'} />
    </svg>
  );
}

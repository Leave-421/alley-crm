-- D26 ①(개발 저장소 #428): 상인회 신고 판정의 판단 근거(기획 12-01). 상인회만 본다.
-- 기존 판정 행은 채우지 않는다(NULL). 새 판정의 필수 입력(앞뒤 공백 뺀 1 ~ 1,000자)은 C25 API가 검사한다.
ALTER TABLE visit_report
    ADD COLUMN association_reason VARCHAR(1000) NULL COMMENT '상인회 판단 근거(상인회만 조회). 12-01 이전 판정은 NULL';

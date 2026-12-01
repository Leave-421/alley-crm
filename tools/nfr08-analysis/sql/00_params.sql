-- NFR-08 패턴 분석 공통 값. 모든 SQL 앞에 이 파일을 먼저 실행한다(run.sh가 붙여서 실행).
-- 관찰 기간: 가상 데이터의 지난 기록 기간(시드 로그 '가상 데이터 기간: 지난 기록 …'). 예약 시작 시각의 Asia/Seoul 날짜 기준.
-- 시드를 다른 날 다시 넣으면 기간이 바뀌므로 로그를 보고 고친다.
SET @from := DATE('2026-09-01');
SET @to := DATE('2026-11-30');
-- FR-ANL-06 재방문 기준 일수: 상인회 설정값(revisit_days)이 있으면 그 값, 없으면 코드 기본값 60(SettingKey.REVISIT_DAYS).
SET @revisit_days := COALESCE((SELECT CAST(value AS UNSIGNED) FROM setting WHERE setting_key = 'revisit_days'
                               ORDER BY region_id LIMIT 1), 60);

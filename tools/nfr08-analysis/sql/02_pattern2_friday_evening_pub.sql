-- NFR-08 패턴 2: 금요일 저녁 주점 예약 집중
-- 원천 기록: reservation · store.category = 'pub'
-- 시각: 예약 시작 시각(start_at, UTC 저장)을 Asia/Seoul(+9시간, 서머타임 없음)로 바꿔 요일 · 시를 정한다.
-- 저녁: 프로젝트 공통 시간대 TimeBand.EVENING = 17:00 ~ 20:59(서울시 추정매출 6구간과 같음). 21:00 ~ 23:59는 '늦은 밤'.
-- 예약 수: 취소를 뺀 예약(대시보드 시간대별 예약 FR-ANL-07과 같은 기준). 관찰 기간의 모든 날짜.
-- 비교 기준: ① 같은 시간대의 다른 요일(평균) ② 같은 금요일의 다른 시간대 ③ 휴무일을 뺀 '문 연 주점 · 날' 1곳당 예약 수.

-- 2-1. 요일 × 시간대 예약 수와 문 연 주점 · 날 수
WITH RECURSIVE dates AS (
    SELECT @from AS d
    UNION ALL
    SELECT d + INTERVAL 1 DAY FROM dates WHERE d < @to
),
open_days AS (   -- 요일별 '문 연 주점 × 날' 수(closed_days 코드 mon ~ sun)
    SELECT WEEKDAY(d.d) + 1 AS dow, COUNT(*) AS pub_open_days, COUNT(DISTINCT d.d) AS dates
    FROM dates d JOIN store s ON s.category = 'pub'
    WHERE FIND_IN_SET(ELT(WEEKDAY(d.d) + 1, 'mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'), s.closed_days) = 0
    GROUP BY dow
),
res AS (
    SELECT WEEKDAY(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) + 1 AS dow,
           CASE WHEN HOUR(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN 17 AND 20 THEN 'evening'
                WHEN HOUR(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) >= 21 THEN 'late'
                ELSE 'other' END AS band
    FROM reservation r JOIN store s ON s.id = r.store_id
    WHERE s.category = 'pub' AND r.status <> 'canceled'
      AND DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
)
SELECT o.dow,
       ELT(o.dow, '월', '화', '수', '목', '금', '토', '일') AS day_name,
       o.dates,
       o.pub_open_days,
       COALESCE(SUM(res.band = 'evening'), 0) AS evening,
       COALESCE(SUM(res.band = 'late'), 0) AS late,
       COALESCE(SUM(res.band = 'other'), 0) AS other,
       ROUND(COALESCE(SUM(res.band = 'evening'), 0) / o.pub_open_days, 2) AS evening_per_open_pub_day
FROM open_days o LEFT JOIN res ON res.dow = o.dow
GROUP BY o.dow, o.dates, o.pub_open_days
ORDER BY o.dow;

-- 2-2. 금요일 저녁 vs 다른 요일 저녁 평균
WITH res AS (
    SELECT WEEKDAY(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) + 1 AS dow
    FROM reservation r JOIN store s ON s.id = r.store_id
    WHERE s.category = 'pub' AND r.status <> 'canceled'
      AND HOUR(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN 17 AND 20
      AND DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
)
SELECT SUM(dow = 5) AS friday_evening,
       ROUND(SUM(dow <> 5) / 6, 1) AS other_days_evening_avg,
       ROUND(SUM(dow = 5) / (SUM(dow <> 5) / 6), 2) AS friday_vs_other_ratio,
       COUNT(*) AS evening_total,
       ROUND(100 * SUM(dow = 5) / COUNT(*), 1) AS friday_share_pct
FROM res;

-- NFR-08 패턴 1: 20대 이하의 카페 → 디저트 이동
-- 원천 기록: reservation(status = 'visited') · store.category · customer.age_group
-- 같은 날 이어진 방문: 같은 손님(customer_id)의 같은 날(예약 시작 시각의 Asia/Seoul 날짜) 방문 처리 예약을
--   시작 시각 순으로 늘어놓고, 카페 방문의 '바로 다음' 방문이 디저트인지 본다(사이에 다른 방문이 끼면 이어진 것으로 보지 않음).
--   추천 실제 기록 점수(E6)와 시드 계획 테스트(DemoReservationPlannerTest 패턴 1)와 같은 기준이다.
-- 분모: 그 연령 구간 손님의 카페 방문 수. 분자: 그중 같은 날 바로 다음 방문이 디저트인 수.
-- 연령 구간: 기존 customer.age_group 값 그대로('age_20_or_under' = 20대 이하). 값이 없으면 '모름'.

-- 1-1. 연령 구간별
WITH visits AS (
    SELECT r.customer_id, s.category,
           LEAD(s.category) OVER (PARTITION BY r.customer_id, DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR))
                                  ORDER BY r.start_at, r.id) AS next_category
    FROM reservation r JOIN store s ON s.id = r.store_id
    WHERE r.status = 'visited'
      AND DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
)
SELECT CASE c.age_group WHEN 'age_20_or_under' THEN '1 20대 이하' WHEN 'age_30s' THEN '2 30대'
                        WHEN 'age_40s' THEN '3 40대' WHEN 'age_50_or_over' THEN '4 50대 이상' ELSE '5 모름' END AS age_band,
       COUNT(DISTINCT v.customer_id) AS customers,
       COUNT(*) AS cafe_visits,
       SUM(v.next_category IS NOT NULL) AS cafe_then_any,
       COALESCE(SUM(v.next_category = 'dessert'), 0) AS cafe_then_dessert,
       ROUND(100 * COALESCE(SUM(v.next_category = 'dessert'), 0) / COUNT(*), 1) AS dessert_pct
FROM visits v JOIN customer c ON c.id = v.customer_id
WHERE v.category = 'cafe'
GROUP BY age_band
ORDER BY age_band;

-- 1-2. 20대 이하 vs 그 밖(30대 이상 · 모름)
WITH visits AS (
    SELECT r.customer_id, s.category,
           LEAD(s.category) OVER (PARTITION BY r.customer_id, DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR))
                                  ORDER BY r.start_at, r.id) AS next_category
    FROM reservation r JOIN store s ON s.id = r.store_id
    WHERE r.status = 'visited'
      AND DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
)
SELECT CASE WHEN c.age_group = 'age_20_or_under' THEN '20대 이하' ELSE '그 밖' END AS grp,
       COUNT(DISTINCT v.customer_id) AS customers,
       COUNT(*) AS cafe_visits,
       COALESCE(SUM(v.next_category = 'dessert'), 0) AS cafe_then_dessert,
       ROUND(100 * COALESCE(SUM(v.next_category = 'dessert'), 0) / COUNT(*), 1) AS dessert_pct
FROM visits v JOIN customer c ON c.id = v.customer_id
WHERE v.category = 'cafe'
GROUP BY grp
ORDER BY grp DESC;

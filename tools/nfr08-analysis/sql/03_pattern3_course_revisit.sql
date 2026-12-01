-- NFR-08 패턴 3: 코스 추천 이용자의 60일 재방문율
-- 재방문 정의(FR-ANL-06, 개발 코드 SuccessMetricsService.REVISIT과 같음):
--   손님(묶음 안)마다 방문 처리 예약의 방문일(예약 시작 시각의 Asia/Seoul 날짜)을 하루 한 번으로 줄이고,
--   바로 앞 방문일과의 간격이 1 ~ @revisit_days(60)일인 날이 하루라도 있으면 재방문한 손님이다. 같은 날 두 번은 재방문이 아니다.
--   권역 단위 = 권역 안 어느 가게든, 가게 단위 = 같은 가게.
-- 코스 추천 이용자(A): '다음 코스로 예약하기'로 신청한 예약이 방문 처리돼 소개가 확정된(referral_fee가 생긴) 회원.
--   정식 코스 제안은 회원에게만 나오므로 비교 집단도 회원으로 맞춘다.
-- 비교 집단(B): 관찰 기간에 방문 처리 예약이 있는 회원 중 A가 아닌 회원.
-- 참고(C): 비회원 방문 손님(코스 제안 대상이 아님).
-- 집단 분류(referral_fee)도 방문 집계와 같은 관찰 기간(소개 예약의 예약 시작 시각, Asia/Seoul 날짜)으로 자른다.
-- 해석: 관찰 기간 전체의 재방문을 비교하므로 소개 방문 전에 있었던 재방문도 들어갈 수 있다. 결과는 '가상 데이터에서 소개가
--   확정된 회원의 재방문율이 더 높았다'는 뜻이고, 코스 추천이 재방문을 늘렸다는 인과를 뜻하지 않는다.

-- 3-1. 권역 단위 60일 재방문율(분모: 손님 수, 분자: 재방문 손님 수)
WITH visit_days AS (
    SELECT DISTINCT r.customer_id, DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) AS d
    FROM reservation r
    WHERE r.status = 'visited' AND DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
),
gaps AS (
    SELECT customer_id, DATEDIFF(d, LAG(d) OVER (PARTITION BY customer_id ORDER BY d)) AS gap FROM visit_days
),
per_customer AS (
    SELECT customer_id, COUNT(*) AS days, COALESCE(MAX(gap BETWEEN 1 AND @revisit_days), 0) AS revisited
    FROM gaps GROUP BY customer_id
),
course_users AS (
    SELECT DISTINCT r.customer_id FROM referral_fee f JOIN reservation r ON r.id = f.reservation_id
    WHERE DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
),
grouped AS (
    SELECT p.*, CASE WHEN cu.customer_id IS NOT NULL THEN 'A 코스 추천 이용자'
                     WHEN c.type = 'member' THEN 'B 그 밖의 회원' ELSE 'C 비회원(참고)' END AS grp
    FROM per_customer p JOIN customer c ON c.id = p.customer_id
    LEFT JOIN course_users cu ON cu.customer_id = p.customer_id
)
SELECT grp, COUNT(*) AS customers, SUM(revisited) AS revisited_customers,
       ROUND(100 * SUM(revisited) / COUNT(*), 1) AS revisit_pct,
       ROUND(AVG(days), 2) AS avg_visit_days
FROM grouped GROUP BY grp ORDER BY grp;

-- 3-2. 가게 단위 60일 재방문율(분모: 손님 · 가게 쌍, 분자: 그 가게를 60일 안 다른 날 다시 방문한 쌍)
--   A: 소개로 방문한 그 가게(코스 가게). B: 그 밖의 회원이 방문한 모든 가게.
WITH visit_days AS (
    SELECT DISTINCT r.customer_id, r.store_id, DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) AS d
    FROM reservation r
    WHERE r.status = 'visited' AND DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
),
gaps AS (
    SELECT customer_id, store_id,
           DATEDIFF(d, LAG(d) OVER (PARTITION BY customer_id, store_id ORDER BY d)) AS gap FROM visit_days
),
per_pair AS (
    SELECT customer_id, store_id, COALESCE(MAX(gap BETWEEN 1 AND @revisit_days), 0) AS revisited
    FROM gaps GROUP BY customer_id, store_id
),
course_pairs AS (
    SELECT DISTINCT r.customer_id, r.store_id FROM referral_fee f JOIN reservation r ON r.id = f.reservation_id
    WHERE DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
),
course_users AS (SELECT DISTINCT customer_id FROM course_pairs),
grouped AS (
    SELECT p.*, CASE WHEN cp.customer_id IS NOT NULL THEN 'A 코스 추천 이용자 · 코스 가게'
                     WHEN cu.customer_id IS NOT NULL THEN 'A2 코스 추천 이용자 · 그 밖의 가게(참고)'
                     WHEN c.type = 'member' THEN 'B 그 밖의 회원 · 방문한 가게' ELSE 'C 비회원 · 방문한 가게(참고)' END AS grp
    FROM per_pair p JOIN customer c ON c.id = p.customer_id
    LEFT JOIN course_pairs cp ON cp.customer_id = p.customer_id AND cp.store_id = p.store_id
    LEFT JOIN course_users cu ON cu.customer_id = p.customer_id
)
SELECT grp, COUNT(*) AS pairs, SUM(revisited) AS revisited_pairs,
       ROUND(100 * SUM(revisited) / COUNT(*), 1) AS revisit_pct
FROM grouped GROUP BY grp ORDER BY grp;

-- 3-3. 관찰 여유 확인: 첫 방문일이 @to − @revisit_days 이전인 손님만(60일을 다 볼 수 있는 손님), 권역 단위
WITH visit_days AS (
    SELECT DISTINCT r.customer_id, DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) AS d
    FROM reservation r
    WHERE r.status = 'visited' AND DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
),
gaps AS (
    SELECT customer_id, d, DATEDIFF(d, LAG(d) OVER (PARTITION BY customer_id ORDER BY d)) AS gap FROM visit_days
),
per_customer AS (
    SELECT customer_id, MIN(d) AS first_day, COALESCE(MAX(gap BETWEEN 1 AND @revisit_days), 0) AS revisited
    FROM gaps GROUP BY customer_id
),
course_users AS (
    SELECT DISTINCT r.customer_id FROM referral_fee f JOIN reservation r ON r.id = f.reservation_id
    WHERE DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to
)
SELECT CASE WHEN cu.customer_id IS NOT NULL THEN 'A 코스 추천 이용자' ELSE 'B 그 밖의 회원' END AS grp,
       COUNT(*) AS customers, SUM(p.revisited) AS revisited_customers,
       ROUND(100 * SUM(p.revisited) / COUNT(*), 1) AS revisit_pct
FROM per_customer p JOIN customer c ON c.id = p.customer_id
LEFT JOIN course_users cu ON cu.customer_id = p.customer_id
WHERE c.type = 'member' AND p.first_day <= @to - INTERVAL @revisit_days DAY
GROUP BY grp ORDER BY grp;

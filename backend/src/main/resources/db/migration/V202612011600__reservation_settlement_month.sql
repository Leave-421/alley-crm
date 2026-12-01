-- 예약의 귀속 월(12-01 결정): 신고 접수 · 목록 · 정산 확정 차단 · 금액 정정 · 최종 탈퇴가 같은 달을 본다.
-- 방문 처리 때 방문 처리 월, 늦은 방문 처리 때 예약 시작 월을 저장한다. 금액 정정은 바꾸지 않는다.
-- 취소(손님 · 가게 거절 · 자동 거절 · 자동 취소)는 예약 시작 월. 신청 · 확정 중인 예약은 NULL이고 읽는 쪽에서 예약 시작 월로 본다(SettlementMonth.SQL).
ALTER TABLE reservation
    ADD COLUMN settlement_month CHAR(7) NULL COMMENT '귀속 월 YYYY-MM(Asia/Seoul). NULL이면 예약 시작 월';

-- 1. 수수료가 있으면 그 정산 월
UPDATE reservation r
JOIN referral_fee f ON f.reservation_id = r.id
SET r.settlement_month = f.settlement_month
WHERE r.status = 'visited';

-- 2. 늦은 방문 처리된 예약은 예약 시작 월. 미처리 신고는 자동 취소 예약에만 접수되므로
--    지금 visited이면서 인정된 미처리 신고가 있으면 늦은 방문이다(사장님 경로 D23 · 상인회 경로 D25 모두).
UPDATE reservation r
SET r.settlement_month = DATE_FORMAT(DATE_ADD(r.start_at, INTERVAL 9 HOUR), '%Y-%m')
WHERE r.status = 'visited' AND r.settlement_month IS NULL
  AND EXISTS (SELECT 1 FROM visit_report v
              WHERE v.reservation_id = r.id AND v.type = 'not_processed' AND v.result = 'valid');

-- 3. 그 밖의 방문은 방문 처리 월
UPDATE reservation r
SET r.settlement_month = DATE_FORMAT(DATE_ADD(r.visited_at, INTERVAL 9 HOUR), '%Y-%m')
WHERE r.status = 'visited' AND r.settlement_month IS NULL AND r.visited_at IS NOT NULL;

-- 4. 방문 없이 취소된 예약은 예약 시작 월
UPDATE reservation r
SET r.settlement_month = DATE_FORMAT(DATE_ADD(r.start_at, INTERVAL 9 HOUR), '%Y-%m')
WHERE r.status = 'canceled' AND r.settlement_month IS NULL;

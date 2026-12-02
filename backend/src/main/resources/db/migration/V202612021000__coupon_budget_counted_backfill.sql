-- D27 2단계(개발 저장소 #432): budget_counted_amount가 생기기 전(V202612011700)에 이미 예산을 돌려준 행사의 쿠폰 채우기.
-- 그때 반환 계산이 실제로 센 금액을 복원한다. 이 값이 없으면 반환 뒤 정정 · 방문의 할인 차액 기준이 0이 되어 틀린다.
--   ① 늦은 방문으로 복원된 쿠폰(인정된 미처리 신고가 있는 예약): 반환 때 세지 않았고, 예전 코드가 실제 할인액만큼 다시 잡았다
--      → 실제 할인액
--   ② 반환 전에 방문 처리된 예약: 반환 때 할인액(기록이 없으면 한 장 최대 할인액)으로 셌다
--   ③ 그 밖(반환 때 아직 방문 전): 한 장 최대 할인액으로 셌다(예전 코드는 반환 뒤 방문 차액을 맞추지 않았다)
UPDATE coupon c
JOIN association_coupon_event e ON e.id = c.association_event_id
LEFT JOIN reservation r ON r.id = c.reservation_id
SET c.budget_counted_amount = CASE
        WHEN EXISTS (SELECT 1 FROM visit_report v
                     WHERE v.reservation_id = c.reservation_id AND v.type = 'not_processed' AND v.result = 'valid')
            THEN COALESCE(c.discount_applied, 0)
        WHEN r.visited_at IS NOT NULL AND r.visited_at <= e.budget_released_at
            THEN COALESCE(c.discount_applied,
                          CASE e.benefit_type WHEN 'fixed_discount' THEN e.discount_amount ELSE e.max_discount_amount END)
        ELSE CASE e.benefit_type WHEN 'fixed_discount' THEN e.discount_amount ELSE e.max_discount_amount END
    END
WHERE e.budget_released_at IS NOT NULL
  AND c.budget_counted_amount IS NULL
  AND c.status IN ('applied', 'used');

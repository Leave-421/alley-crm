-- D27 1단계(개발 저장소 #432): 행사 예산 반환 뒤 할인 차액의 기준 · 정정 이력.
-- budget_counted_amount: 예산을 반환할 때 그 쿠폰 몫으로 실제로 센 금액(할인액, 기록 전이면 한 장 최대 할인액).
--   NULL이면 반환 때 세지 않은 쿠폰이다(반환 전, 또는 반환 때 적용 · 사용 상태가 아니었음).
--   반환 뒤 할인액이 바뀌면(방문 · 늦은 방문 · 정정) '새 할인액 − 이 값'만큼 기금과 주고받고 이 값을 새 할인액으로 바꾼다.
--   행사 잠금 안에서만 읽고 쓴다. 그래서 방문 · 반환 시각이 엇갈려도 처리 순서가 기록으로 정해진다.
ALTER TABLE coupon
    ADD COLUMN budget_counted_amount INT NULL COMMENT '행사 예산 반환 때 센 금액. NULL이면 반환 때 세지 않음';

-- 정정 이력: 상인회 쿠폰 할인 정정 전후 금액과 반환 뒤 할인 차액 기금 거래(D27 2단계에서 채운다)
ALTER TABLE visit_amount_correction
    ADD COLUMN discount_before    INT    NULL COMMENT '정정 전 상인회 쿠폰 할인액(NULL = 기록 전 · 쿠폰 없음)',
    ADD COLUMN discount_after     INT    NULL COMMENT '정정 후 상인회 쿠폰 할인액',
    ADD COLUMN budget_wallet_tx_id BIGINT NULL COMMENT '예산 반환 뒤 할인 차액 기금 거래';

-- 배포 DB(TiDB)는 한 ALTER 안에서 새 컬럼을 바로 가리키는 것을 못 하므로 나눈다
ALTER TABLE visit_amount_correction
    ADD CONSTRAINT fk_correction_budget_tx FOREIGN KEY (budget_wallet_tx_id) REFERENCES wallet_tx (id);

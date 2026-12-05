-- D30 (Leave-421/alley-crm #491) · 12-04 최종 계약 1-4 · 5장: 취소 상세.
-- 휴업으로 인한 가게 측 취소(휴업 확정 · 연장 · 시작 전 변경 · 휴업 중 자동 취소)만 'closure', 그 밖의 취소는 NULL.
-- 이 변경 전에 취소된 행은 채우지 않는다(NULL). 늦은 방문 처리(취소 → 방문)는 취소 사유처럼 지운다.
-- TiDB 호환을 위해 ALTER 한 번에 하나만 바꾼다.
ALTER TABLE reservation ADD COLUMN cancel_detail VARCHAR(20) NULL COMMENT '취소 상세: closure(휴업으로 인한 취소) 또는 NULL (D30)';
ALTER TABLE reservation ADD CONSTRAINT ck_reservation_cancel_detail CHECK (cancel_detail IS NULL OR cancel_detail = 'closure');

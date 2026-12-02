-- D28 (Leave-421/alley-crm #460): 사장님 확정 취소 사유. 가게 측 취소(store_rejected) 중 사장님이 직접 취소한 건에만 값이 있다.
-- TiDB 호환을 위해 ALTER 한 번에 컬럼 하나만 더한다.
ALTER TABLE reservation ADD COLUMN cancel_note VARCHAR(200) NULL COMMENT '사장님 확정 취소 사유(D28)';

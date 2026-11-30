-- C7 후속(B21): 탈퇴 신청 시각. A-09 '신청일'에 쓴다. 기존 신청은 NULL로 둔다
ALTER TABLE store
    ADD COLUMN withdraw_requested_at DATETIME(6) NULL COMMENT '탈퇴 신청 시각(UTC), 기존 신청은 NULL' AFTER join_status;

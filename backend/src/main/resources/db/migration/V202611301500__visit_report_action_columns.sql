-- C24 · D25(11-29 결정, #329 ①): 상인회가 인정한 신고를 상인회가 대리 처리한다.
-- 인정되면 status = 'action_pending'(result = 'valid'), 정정 · 늦은 방문이 반영되면 'done' + action_completed_at.
-- 기존 done + valid 행은 조치 완료로 보고 데이터 변환은 하지 않는다.
ALTER TABLE visit_report
    MODIFY status VARCHAR(30) NOT NULL DEFAULT 'received' COMMENT 'received|owner_check_requested|action_pending|done',
    ADD COLUMN owner_evidence      VARCHAR(1000) NULL COMMENT '사장님 확인 요청 때 낸 근거' AFTER claimed_amount,
    ADD COLUMN accepted_amount     INT           NULL COMMENT '상인회가 인정한 방문 금액(원)' AFTER owner_evidence,
    ADD COLUMN action_completed_at DATETIME(6)   NULL COMMENT '정정 · 늦은 방문 반영 시각(UTC)' AFTER accepted_amount,
    DROP CHECK ck_visit_report_status,
    DROP CHECK ck_visit_report_result;

ALTER TABLE visit_report
    ADD CONSTRAINT ck_visit_report_status CHECK (status IN ('received', 'owner_check_requested', 'action_pending', 'done')),
    -- 판정 결과는 판정 뒤(action_pending · done)에만 있고, 조치 대기는 '맞음'일 때만
    ADD CONSTRAINT ck_visit_report_result CHECK (
        (status IN ('action_pending', 'done')) = (result IS NOT NULL)
        AND (result IS NULL OR result IN ('valid', 'invalid'))
        AND (status <> 'action_pending' OR result = 'valid'));

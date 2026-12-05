-- C26 #490 · 12-04 최종 계약 4장: 휴업 일정(가게 행)과 실제 비영업 구간 이력(별도 표).
-- 가게 행의 일정: 지금 걸린 휴업 하나(시작일 · 종료 예정일 · 공지, KST 날짜, 양 끝 포함). 직접 재개 · 운영 중단 전환 때 비운다.
-- closure_version: 일정 · 공지 · 영업 상태가 바뀔 때마다 1씩 올린다(휴업 미리보기 버전이 이 값을 담아 오래된 확인을 막는다).
-- store_closure_period: 실제로 문을 닫은 구간 [start_at, end_at), UTC. 끝이 비어 있으면 아직 진행 중. 지난 구간은 고치지 않는다.
-- TiDB: CHECK는 배포 설정(tidb_enable_check_constraint = ON)에서만 검사하므로 서비스도 같은 규칙을 지킨다. 부분 유일 인덱스는 없어
--       "가게당 열린 구간 하나"는 가게 행 잠금 + 서비스 검증으로 지킨다.

ALTER TABLE store
    ADD COLUMN closure_start_date        DATE         NULL COMMENT '휴업 시작일(KST, 포함). 일정 없으면 NULL',
    ADD COLUMN closure_expected_end_date DATE         NULL COMMENT '휴업 종료 예정일(KST, 포함). 무기한이면 NULL. 공지용, 자동 재개 없음',
    ADD COLUMN closure_notice            VARCHAR(500) NULL COMMENT '휴업 공지(일반 텍스트). 없으면 NULL',
    ADD COLUMN closure_version           INT          NOT NULL DEFAULT 0 COMMENT '휴업 일정 · 영업 상태 변경 횟수';

ALTER TABLE store
    ADD CONSTRAINT ck_store_closure_dates CHECK (closure_expected_end_date IS NULL
        OR (closure_start_date IS NOT NULL AND closure_expected_end_date >= closure_start_date));

CREATE TABLE store_closure_period (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    store_id   BIGINT      NOT NULL,
    type       VARCHAR(10) NOT NULL COMMENT 'paused 휴업 | closed 운영 중단',
    start_at   DATETIME(6) NOT NULL COMMENT '포함, UTC',
    end_at     DATETIME(6) NULL     COMMENT '미포함, UTC. NULL이면 진행 중',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    -- 가게 행은 운영에서 지우지 않는다(탈퇴도 상태값). 테스트 · 시드 정리에서 가게를 지울 때 구간도 함께 지운다
    CONSTRAINT fk_store_closure_period_store FOREIGN KEY (store_id) REFERENCES store (id) ON DELETE CASCADE,
    CONSTRAINT ck_store_closure_period_type CHECK (type IN ('paused', 'closed')),
    CONSTRAINT ck_store_closure_period_range CHECK (end_at IS NULL OR end_at >= start_at),
    KEY ix_store_closure_period_store (store_id, start_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 백필: 참여 가게(승인 · 탈퇴 신청 중) 중 지금 휴업 · 운영 중단인 가게에 열린 구간 하나.
-- 시작 시각은 business_status_changed_at. 최종 탈퇴 가게는 탈퇴 처리가 이 시각을 덮어써 근거가 없으므로 만들지 않는다.
-- 시각이 비어 있으면 지나간 시작을 지어내지 않고 이 마이그레이션 시각부터로 둔다. 다시 돌려도 이미 구간이 있는 가게는 건너뛴다.
INSERT INTO store_closure_period (store_id, type, start_at)
SELECT s.id, s.business_status, COALESCE(s.business_status_changed_at, CURRENT_TIMESTAMP(6))
FROM store s
WHERE s.join_status IN ('approved', 'withdraw_requested')
  AND s.business_status IN ('paused', 'closed')
  AND NOT EXISTS (SELECT 1 FROM store_closure_period p WHERE p.store_id = s.id);

-- 백필: 지금 휴업인 가게는 종료 예정일 없는(무기한) 휴업 일정으로 본다. 시작일 = 구간 시작의 KST 날짜(KST는 서머타임이 없어 +9시간).
UPDATE store s
JOIN store_closure_period p ON p.store_id = s.id AND p.type = 'paused' AND p.end_at IS NULL
SET s.closure_start_date = DATE(DATE_ADD(p.start_at, INTERVAL 9 HOUR))
WHERE s.business_status = 'paused'
  AND s.join_status IN ('approved', 'withdraw_requested')
  AND s.closure_start_date IS NULL;

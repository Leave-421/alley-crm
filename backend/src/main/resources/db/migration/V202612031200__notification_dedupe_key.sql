-- 개발 저장소 #467 · 기획 12-03 결정: 알림 저장 작업의 제한적 재시도 전에 중복 방지를 둔다.
-- 재시도하는 작업이 저장하는 알림에 작업마다 한 번 만든 키(모든 시도가 같이 씀)를 남겨, 재시도로 같은 받는 사람에게 같은 종류를 두 번 저장하지 않는다.
-- 재시도하지 않는 경로는 NULL이라 유니크 키에 걸리지 않는다.
-- TiDB: 새 열을 같은 ALTER 안에서 참조하지 못해 두 번에 나눈다.

ALTER TABLE notification
    ADD COLUMN dedupe_key CHAR(64) NULL COMMENT '재시도 작업의 중복 방지 키(작업 이름 + 작업별 UUID의 SHA-256)';

ALTER TABLE notification
    ADD UNIQUE KEY uk_notification_dedupe (recipient_type, recipient_id, type, dedupe_key);

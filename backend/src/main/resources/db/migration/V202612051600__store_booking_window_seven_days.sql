-- D30 #491 · 12-04 최종 계약 5장 · 1-8: 예약 가능 기간 1 ~ 7일, 기본 7일, 뜻은 "오늘 포함 N일"(7이면 오늘 ~ 6일 뒤).
-- 기존 V202611251400(기본 30, 1 ~ 60)은 고치지 않는다.
-- 7일을 넘는 가게만 7로 낮추고 1 ~ 7은 그대로 둔다. 이미 받은 예약은 건드리지 않는다(변경할 때만 새 기간으로 검사).
-- TiDB 호환: 한 ALTER에 여러 변경을 섞지 않고, CHECK는 이름으로 지운 뒤 다시 만든다.

UPDATE store SET booking_window_days = 7 WHERE booking_window_days > 7;

ALTER TABLE store DROP CHECK ck_store_booking_window;

ALTER TABLE store
    MODIFY booking_window_days INT NOT NULL DEFAULT 7 COMMENT '예약 가능 기간(일, 1~7). 오늘 포함 이 일수(오늘 ~ N-1일 뒤)';

ALTER TABLE store
    ADD CONSTRAINT ck_store_booking_window CHECK (booking_window_days BETWEEN 1 AND 7);

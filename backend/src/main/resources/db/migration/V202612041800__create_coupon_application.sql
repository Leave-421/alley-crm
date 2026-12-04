-- E32 (Leave-421/alley-crm #534): 쿠폰 적용 이력.
-- coupon.reservation_id는 지금 활성 연결 하나로 두고, 이 표가 과거 · 현재 적용 사실을 남긴다. 복원한 같은 쿠폰을 다른 예약에
-- 다시 적용해도 이전 행이 남는다(12-04 최종 결정, 기획 계약 8장).
--
-- 키: 대리 키 id + (coupon_id, reservation_id) 유일. 쿠폰은 예약 신청 단계 90에서 새로 저장된 예약에만 적용되고,
--   예약 변경은 같은 예약 ID · 같은 연결을 유지하고, 늦은 방문 복원은 같은 행을 그대로 쓴다. 그래서 같은 예약에 같은 쿠폰이
--   다시 적용되는 경로가 없다. 두 칸 모두 NOT NULL이라 NULL 중복 문제가 없고, 백필 재실행 · 중복 기록도 이 키가 막는다.
-- 활성 행(released_at IS NULL)이 쿠폰당 하나인지는 부분 유일 인덱스 대신(MySQL 미지원, TiDB 호환 약함)
--   쿠폰 행 잠금 + 서비스 검증(CouponApplicationService)으로 지킨다.
-- applied_at: 쿠폰 적용은 예약 신청과 같은 트랜잭션에서만 일어나고 reservation.requested_at은 예약을 만들 때만 정해진다
--   (CONTRACTS_API 3.4 「처음 적용」). 그래서 연결이 있는 쿠폰은 모두 적용 시각을 알 수 있어 NOT NULL이다.
-- released_at · release_reason: 연결을 푼 행만 채운다. 해제 사유는 예약 취소 사유(reservation.cancel_reason)와 섞지 않는 별도 코드다.
-- 시각 칸은 UTC 값이다.
CREATE TABLE coupon_application (
    id             BIGINT      NOT NULL AUTO_INCREMENT,
    coupon_id      BIGINT      NOT NULL,
    reservation_id BIGINT      NOT NULL,
    applied_at     DATETIME(6) NOT NULL COMMENT '예약에 적용한 시각(UTC) = 그 예약의 requested_at',
    released_at    DATETIME(6) NULL     COMMENT '활성 연결을 푼 시각(UTC). NULL이면 아직 연결 중이거나 연결을 유지한 채 끝남',
    release_reason VARCHAR(20) NULL     COMMENT 'restored(다시 쓰도록 되돌림). released_at과 같이 채운다',
    created_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_coupon_application_coupon_reservation UNIQUE (coupon_id, reservation_id),
    KEY ix_coupon_application_reservation (reservation_id),
    CONSTRAINT fk_coupon_application_coupon FOREIGN KEY (coupon_id) REFERENCES coupon (id),
    CONSTRAINT fk_coupon_application_reservation FOREIGN KEY (reservation_id) REFERENCES reservation (id),
    CONSTRAINT ck_coupon_application_release CHECK ((released_at IS NULL) = (release_reason IS NULL))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 백필: 지금 예약에 이어진 쿠폰(applied · used · apply_canceled 등 상태와 상관없이 reservation_id가 있는 모든 쿠폰)마다 1건.
-- 적용 시각은 그 예약의 requested_at, 해제 정보는 만들지 않는다(지금 연결은 모두 현재 연결이다). 이미 연결이 풀린 과거 적용은
-- 근거가 없으므로 추정해 만들지 않는다. coupon · reservation 행은 바꾸지 않는다. 같은 문장을 다시 돌려도 NOT EXISTS로 중복이 없다.
INSERT INTO coupon_application (coupon_id, reservation_id, applied_at)
SELECT c.id, c.reservation_id, r.requested_at
FROM coupon c
JOIN reservation r ON r.id = c.reservation_id
WHERE NOT EXISTS (SELECT 1 FROM coupon_application a WHERE a.coupon_id = c.id AND a.reservation_id = c.reservation_id)
ORDER BY c.id;

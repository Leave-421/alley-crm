package com.alleycrm.coupon.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * 쿠폰 적용 이력의 연결 해제 사유(E32, {@code coupon_application.release_reason}). 예약 취소 사유({@code reservation.cancel_reason})와
 * 섞지 않는다: 왜 예약이 취소됐는지는 예약에 남고, 이 값은 쿠폰 연결을 왜 풀었는지만 말한다.
 */
public enum CouponReleaseReason {

    /** 취소된 예약의 쿠폰을 기한 안에서 다시 쓸 수 있게 '다운로드됨'으로 되돌림(12-04 최종 결정, FR-CPN-07 #11 · #12). */
    RESTORED("restored");

    private final String code;

    CouponReleaseReason(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static Optional<CouponReleaseReason> fromCode(String code) {
        return Arrays.stream(values()).filter(reason -> reason.code.equals(code)).findFirst();
    }
}

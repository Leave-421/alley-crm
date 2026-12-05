package com.alleycrm.coupon.domain;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** DB에는 소문자 코드({@code restored})로 저장한다. */
@Converter(autoApply = true)
public class CouponReleaseReasonConverter implements AttributeConverter<CouponReleaseReason, String> {

    @Override
    public String convertToDatabaseColumn(CouponReleaseReason reason) {
        return reason == null ? null : reason.code();
    }

    @Override
    public CouponReleaseReason convertToEntityAttribute(String code) {
        if (code == null) {
            return null;
        }
        return CouponReleaseReason.fromCode(code)
                .orElseThrow(() -> new IllegalStateException("알 수 없는 coupon_application.release_reason: " + code));
    }
}

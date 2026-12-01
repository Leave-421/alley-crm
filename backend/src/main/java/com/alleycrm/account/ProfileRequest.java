package com.alleycrm.account;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** PUT /api/v1/auth/me/profile 요청. 규칙은 회원가입과 같다. 성별 · 연령대 null = 응답 안 함. */
record ProfileRequest(
        @NotBlank @Size(max = 20) String name,
        @Pattern(regexp = "female|male") String gender,
        @Pattern(regexp = "age_20_or_under|age_30s|age_40s|age_50_or_over") String ageGroup) {
}

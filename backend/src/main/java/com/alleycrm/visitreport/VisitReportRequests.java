package com.alleycrm.visitreport;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 신고 API 요청 본문들 */
final class VisitReportRequests {

    /** 회원 신고. 손님은 금액을 적지 않는다(11-29). 예전 claimedAmount 칸이 와도 읽지 않는다 */
    record Create(@NotNull @Pattern(regexp = VisitReport.TYPES) String type) {
    }

    /** 상인회 판정. 인정이면 인정 금액 필수, 불인정이면 없어야 한다(서비스에서 확인) */
    /** reason: 판단 근거. 앞뒤 공백을 뺀 길이로 검사하므로 Service가 본다(12-01) */
    record Result(@NotNull @Pattern(regexp = VisitReport.RESULTS) String result,
                  @Min(0) @Max(10_000_000) Integer acceptedAmount, String reason) {
    }

    /** 사장님 답변과 확인 근거(텍스트, 생략 가능) */
    record Reply(@NotBlank @Size(max = 200) String reply, @Size(max = 1000) String evidence) {
    }

    private VisitReportRequests() {
    }
}

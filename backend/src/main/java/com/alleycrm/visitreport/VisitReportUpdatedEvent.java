package com.alleycrm.visitreport;

/** 회원 신고가 판정됨 · 조치가 끝남. 커밋 뒤 C14가 신고한 회원에게 visit_report_updated 알림을 남긴다(C24). */
public record VisitReportUpdatedEvent(long visitReportId, long reservationId, long customerId, String status, String result) {
}

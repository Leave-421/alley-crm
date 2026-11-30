package com.alleycrm.coupon.dto;

/**
 * 쿠폰 다운로드 요청(CONTRACTS_API 3.4). {@code storeId}(대상 가게)는 필수다. 쿠폰에 추천 출처를 남기지 않으므로(E23 #361)
 * 예전 요청의 {@code exposureId}는 받지 않는다 — 함께 와도 읽지 않고, {@code exposureId}만 오면 {@code storeId}가 없어 400이다.
 */
public record CouponDownloadRequest(String storeId) {
}

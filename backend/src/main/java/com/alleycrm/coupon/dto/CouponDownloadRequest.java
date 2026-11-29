package com.alleycrm.coupon.dto;

/**
 * 쿠폰 다운로드 요청(CONTRACTS_API 3.4). {@code storeId}는 대상 가게, {@code exposureId}는 추천 카드를 거쳤을 때만 보내는
 * 출처다. 둘 중 하나는 있어야 한다. {@code storeId}가 있으면 맞지 않는 {@code exposureId}는 출처로 쓰지 않고 발급한다.
 * {@code exposureId}만 오면 그 노출의 추천 가게가 대상 가게다(11-29 이전 요청과 호환).
 */
public record CouponDownloadRequest(String storeId, String exposureId) {
}

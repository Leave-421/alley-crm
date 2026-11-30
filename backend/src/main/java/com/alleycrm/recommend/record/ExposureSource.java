package com.alleycrm.recommend.record;

/** 이 요청자의 추천 노출 한 건: 어느 가게를 기준으로 어느 가게를 추천했는지(리롤 · 거절 피드백의 노출 소유 확인, 3.11). */
public record ExposureSource(long exposureId, long baseStoreId, long recommendedStoreId) {
}

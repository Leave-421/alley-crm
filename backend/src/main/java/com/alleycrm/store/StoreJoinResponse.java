package com.alleycrm.store;

import java.time.Instant;
import java.util.List;

/** 계약 `StoreJoin`. ID는 문자열, 영업시간은 HH:mm, 탈퇴 신청 시각은 UTC(없으면 null). */
record StoreJoinResponse(String storeId, String regionId, String name, String category, String alley,
        String openTime, String closeTime, List<String> closedDays, String joinStatus, Instant withdrawRequestedAt) {

    static StoreJoinResponse of(Store s) {
        return new StoreJoinResponse(String.valueOf(s.getId()), String.valueOf(s.getRegionId()), s.getName(),
                s.getCategory(), s.getAlley(),
                StoreResponse.hhmm(s.getOpenTime()), StoreResponse.hhmm(s.getCloseTime()),
                StoreResponse.closedDays(s.getClosedDays()), s.getJoinStatus(), s.getWithdrawRequestedAt());
    }
}

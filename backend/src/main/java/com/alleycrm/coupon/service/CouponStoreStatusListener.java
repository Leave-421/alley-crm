package com.alleycrm.coupon.service;

import com.alleycrm.store.StoreBusinessStatusChangedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 가게 영업 상태 변경(C22, CONTRACTS_API 3.6 「가게 운영 중단 · 탈퇴 → 적용 취소」)에 따라 쿠폰 상태를 바꾼다.
 * 운영 중단(closed)이면 그 가게의 앞으로 쓸 수 없는 미사용 쿠폰만 '적용 취소'로({@link CouponStatusService#cancelUnusedForStore},
 * FR-CPN-07 #4). 휴업(paused)은 쿠폰 · 이력을 그대로 둔다(05-policy 「가게 상태와 쿠폰」, E28 #492). 영업 재개(open)도 바꾸지 않는다.
 * 영업 상태를 바꾼 트랜잭션 안에서 돌아, 실패하면 영업 상태 변경도 되돌아간다. 예약 받기 끔은 이벤트가 없어 바뀌지 않는다.
 */
@Component
class CouponStoreStatusListener {

    private static final String CLOSED = "closed";

    private final CouponStatusService statusService;

    CouponStoreStatusListener(CouponStatusService statusService) {
        this.statusService = statusService;
    }

    @EventListener
    void on(StoreBusinessStatusChangedEvent event) {
        if (CLOSED.equals(event.businessStatus())) {
            statusService.cancelUnusedForStore(event.storeId());
        }
    }
}

package com.alleycrm.reservation;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.common.time.ServiceTime;
import com.alleycrm.reservation.request.SlotRules;
import com.alleycrm.reservation.request.StoreSlotReader;
import com.alleycrm.reservation.request.StoreSnapshot;
import com.alleycrm.wallet.WalletOwner;
import com.alleycrm.wallet.WalletService;
import com.alleycrm.wallet.WalletTxType;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 손님 예약 변경과 예약금 차액 정산(D8 · D28). 바깥에서는 {@link ReservationStateService#change}로 부른다 */
@Service
class ReservationChangeService {

    private final ReservationRepository reservations;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final StoreSlotReader slots;
    private final WalletService wallets;
    private final CancelRefundPolicy refunds;

    ReservationChangeService(ReservationRepository reservations, JdbcTemplate jdbc, Clock clock,
            ApplicationEventPublisher events, StoreSlotReader slots, WalletService wallets, CancelRefundPolicy refunds) {
        this.reservations = reservations;
        this.jdbc = jdbc;
        this.clock = clock;
        this.events = events;
        this.slots = slots;
        this.wallets = wallets;
        this.refunds = refunds;
    }

    /**
     * 손님 예약 변경(D8 · D28, FR-RSV-07): 확정 예약만, 가게 취소 마감 전까지. 새 시각 · 인원을 예약 신청과 같은 규칙
     * (영업시간 · 휴무일 · 기간 · 자리 · 최대 인원)으로 가게 잠금 아래 확인하고, 맞으면 바로 반영한다(확정 유지).
     * 예약금 차액은 예약할 때의 1인 예약금으로 세어 바로 정산한다. 더 내야 하는데 회원 잔액이 모자라면
     * insufficient_balance로 거절하고 원래 예약 · 예약금 · 쿠폰은 그대로 둔다(트랜잭션 롤백).
     */
    @Transactional
    Reservation change(long customerId, long reservationId, Instant newStart, Integer newParty) {
        // 잠금 순서 가게 → 예약(신규 신청과 같다). 예약을 먼저 잠그면 두 변경이 서로의 예약 · 가게를 기다려 교착이 났다(D29 재현).
        // 가게 ID는 바뀌지 않으므로 잠그기 전에 읽어도 된다
        Long storeId = jdbc.queryForList("SELECT store_id FROM reservation WHERE id = ?", Long.class, reservationId)
                .stream().findFirst().orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        slots.lock(storeId);
        Reservation r = reservations.findForUpdate(reservationId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (r.getCustomerId() != customerId) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        if (!ReservationStatus.CONFIRMED.equals(r.getStatus())) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        Instant now = now();
        if (refunds.customerCancelRefund(r.getStoreId(), r.getStartAt(), r.getDepositAmount(), now) == null) {
            throw new ApiException(ErrorCode.CONFLICT); // 가게 취소 마감이 지남(11-27)
        }
        Instant start = newStart == null ? r.getStartAt() : newStart;
        int party = newParty == null ? r.getPartySize() : newParty;
        if (party < 1 || (start.equals(r.getStartAt()) && party == r.getPartySize())) {
            throw new ApiException(ErrorCode.INVALID); // 바뀐 값이 없음
        }
        checkSlot(r, start, party, now);
        if (slots.hasActiveOf(r.getStoreId(), r.getCustomerId(), start, r.getId())) {
            throw new ApiException(ErrorCode.CONFLICT); // 같은 손님 · 같은 시각 중복(12-01)
        }
        int newDeposit = bookedPerPerson(r) * party;
        int diff = newDeposit - r.getDepositAmount();
        if (diff > 0 && !canPay(r, diff)) {
            throw new ApiException(ErrorCode.INSUFFICIENT_BALANCE);
        }
        if (diff != 0) {
            settleDeposit(r, diff);
        }
        r.applyChange(start, party, newDeposit);
        events.publishEvent(new ReservationStatusChangedEvent(r.getId(), r.getStoreId(), r.getCustomerId(),
                ReservationStatus.CONFIRMED, r.getStatus(), r.getCancelReason(), false, ReservationStatusChangedEvent.CHANGED));
        return r;
    }

    /** 새 시각 · 인원이 예약 신청 규칙에 맞는지(D2 · D5와 같은 규칙). 자기 예약이 이미 그 시각이면 자리 계산에서 뺀다 */
    private StoreSnapshot checkSlot(Reservation r, Instant start, int party, Instant now) {
        StoreSnapshot store = slots.lock(r.getStoreId())
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (store.maxPartySize() != null && party > store.maxPartySize()) {
            throw new ApiException(ErrorCode.INVALID);
        }
        LocalDate today = LocalDate.ofInstant(now, ServiceTime.ZONE);
        LocalDate day = LocalDate.ofInstant(start, ServiceTime.ZONE);
        boolean taken = slots.taken(store.id(), start) - (start.equals(r.getStartAt()) ? 1 : 0) >= store.capacityPerSlot();
        // 예약 가능 기간은 다른 날짜로 옮길 때만 새 기간으로 본다. 같은 날 시각 · 인원 변경은 기간이 줄었다는 이유로 막지 않는다
        // (기존 확정 예약은 그대로 둔다, D30 #491 · 12-04 계약 5장)
        boolean sameDay = day.equals(LocalDate.ofInstant(r.getStartAt(), ServiceTime.ZONE));
        // 가입 · 예약 받기 · 휴업 · 운영 중단은 슬롯 조회 · 신규 예약 · 가게 reservable과 같은 판단(C26 · D30)
        if (!slots.acceptsOn(store, today, day) || !start.isAfter(now)
                || (!sameDay && !store.withinBookingWindow(today, day))
                || !SlotRules.isSlotStart(store, start) || taken) {
            throw new ApiException(ErrorCode.SLOT_UNAVAILABLE);
        }
        return store;
    }

    /** 예약금 차액 정산(11-27): diff > 0이면 더 내고, < 0이면 돌려받는다 */
    private void settleDeposit(Reservation r, int diff) {
        String type = diff > 0 ? WalletTxType.DEPOSIT_PAID : WalletTxType.DEPOSIT_REFUNDED;
        if (isMember(r.getCustomerId())) {
            wallets.post(WalletOwner.customer(r.getCustomerId()), type, -diff, r.getId());
        } else {
            String phone = jdbc.queryForObject("SELECT phone FROM customer WHERE id = ?", String.class, r.getCustomerId());
            wallets.recordGuest(phone, type, -diff, r.getId());
        }
    }

    /** 예약할 때의 1인 예약금 */
    private static int bookedPerPerson(Reservation r) {
        return r.getDepositAmount() / r.getPartySize();
    }

    /** 더 낼 금액을 낼 수 있나. 비회원은 가상 납부 기록이라 늘 된다 */
    private boolean canPay(Reservation r, int amount) {
        return !isMember(r.getCustomerId()) || wallets.balance(WalletOwner.customer(r.getCustomerId())) >= amount;
    }

    private boolean isMember(long customerId) {
        return "member".equals(jdbc.queryForObject("SELECT type FROM customer WHERE id = ?", String.class, customerId));
    }

    private Instant now() {
        return Instant.now(clock);
    }
}

package com.alleycrm.coupon.repository;

import com.alleycrm.coupon.domain.AssociationCouponEvent;
import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AssociationCouponEventRepository extends JpaRepository<AssociationCouponEvent, Long> {

    /** 그 권역 행사 전부, 최근에 만든 순. */
    List<AssociationCouponEvent> findByRegionIdOrderByIdDesc(Long regionId);

    /** 중단 UPDATE가 0행일 때 없는 행사·다른 권역(404)과 권역 내 중단 불가(409)를 구분한다. */
    boolean existsByIdAndRegionId(Long id, Long regionId);

    /**
     * 상인회 쿠폰 한 장 받기: 중단 안 됨 · 받을 수 있는 기간 안 · 남은 수가 있을 때만 받은 수를 1 올린다(CONTRACTS_API 3.8
     * 「발급 수 늘리기」). 바뀐 행 수가 0이면 마감 · 중단 · 기간 밖. 이 UPDATE가 행사 행을 잠가 같은 행사의 받기가 한 줄로 선다.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE AssociationCouponEvent e SET e.issuedCount = e.issuedCount + 1 "
            + "WHERE e.id = :id AND e.stoppedAt IS NULL AND e.issuedCount < e.totalQuantity "
            + "AND e.issueStartAt <= :now AND e.issueEndAt > :now")
    int issueOne(@Param("id") Long id, @Param("now") Instant now);

    /** 3.8의 중단 조건을 행사 행의 현재 값으로 검사해 한 번만 중단한다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE AssociationCouponEvent e SET e.stoppedAt = :now "
            + "WHERE e.id = :id AND e.regionId = :regionId "
            + "AND e.stoppedAt IS NULL AND e.budgetReleasedAt IS NULL "
            + "AND e.issueEndAt > :now AND e.validEndAt > :now")
    int stopIfStoppable(@Param("id") Long id, @Param("regionId") Long regionId, @Param("now") Instant now);
}

package com.alleycrm.store;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface StoreRepository extends JpaRepository<Store, Long> {

    Page<Store> findByRegionIdAndJoinStatusOrderByIdAsc(long regionId, String joinStatus, Pageable pageable);

    List<Store> findByRegionIdAndJoinStatusInOrderByIdAsc(long regionId, Collection<String> joinStatuses);

    /** 가게 행 FOR UPDATE(TiDB는 FOR SHARE가 없어 쓰기 잠금으로 통일) */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Store s WHERE s.id = :id")
    Optional<Store> findForUpdate(long id);
}

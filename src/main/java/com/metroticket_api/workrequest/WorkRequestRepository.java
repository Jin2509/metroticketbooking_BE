package com.metroticket_api.workrequest;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WorkRequestRepository extends JpaRepository<WorkRequest, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from WorkRequest r where r.id = :id")
    Optional<WorkRequest> findByIdForUpdate(@Param("id") UUID id);

    @Query("select r from WorkRequest r where (:status is null or r.status = :status) order by r.createdAt desc")
    Page<WorkRequest> searchAll(@Param("status") WorkRequest.Status status, Pageable pageable);

    @Query("select r from WorkRequest r where r.createdBy = :creator "
            + "and (:status is null or r.status = :status) order by r.createdAt desc")
    Page<WorkRequest> searchMine(@Param("creator") UUID creator, @Param("status") WorkRequest.Status status,
            Pageable pageable);
}

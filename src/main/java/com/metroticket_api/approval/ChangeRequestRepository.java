package com.metroticket_api.approval;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ChangeRequestRepository extends JpaRepository<ChangeRequest, UUID> {

    boolean existsByTypeAndTargetKeyAndStatus(ChangeRequest.Type type, String targetKey, ChangeRequest.Status status);

    Optional<ChangeRequest> findFirstByTypeAndStatusOrderByProposedAtDesc(ChangeRequest.Type type, ChangeRequest.Status status);

    @Query("select c from ChangeRequest c where c.type in :types "
            + "and (:status is null or c.status = :status) order by c.proposedAt desc")
    Page<ChangeRequest> search(@Param("types") java.util.Collection<ChangeRequest.Type> types,
            @Param("status") ChangeRequest.Status status, Pageable pageable);
}

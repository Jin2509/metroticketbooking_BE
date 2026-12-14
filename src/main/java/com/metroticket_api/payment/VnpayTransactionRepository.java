package com.metroticket_api.payment;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VnpayTransactionRepository extends JpaRepository<VnpayTransaction, UUID> {

    Page<VnpayTransaction> findByResultOrderByReceivedAtDesc(VnpayResult result, Pageable pageable);

    Page<VnpayTransaction> findAllByOrderByReceivedAtDesc(Pageable pageable);
}

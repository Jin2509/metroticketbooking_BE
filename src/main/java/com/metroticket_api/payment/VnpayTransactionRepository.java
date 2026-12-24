package com.metroticket_api.payment;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VnpayTransactionRepository extends JpaRepository<VnpayTransaction, UUID> {

    Page<VnpayTransaction> findByResultOrderByReceivedAtDesc(VnpayResult result, Pageable pageable);

    boolean existsByTxnRefAndTransactionNoAndResult(String txnRef, String transactionNo, VnpayResult result);

    /** Giao dịch VNPay báo đã trừ tiền trong kỳ, cũ trước. */
    @org.springframework.data.jpa.repository.Query("""
            select t from VnpayTransaction t
            where t.receivedAt >= :from and t.receivedAt < :to and t.responseCode = '00'
              and t.result <> com.metroticket_api.payment.VnpayResult.FAILED
            order by t.receivedAt
            """)
    java.util.List<VnpayTransaction> findPaidInPeriod(java.time.Instant from, java.time.Instant to);

    Page<VnpayTransaction> findAllByOrderByReceivedAtDesc(Pageable pageable);
}

package com.metroticket_api.payment;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.security.CurrentUser;

/**
 * Đối soát theo kỳ (UC18 A3): so khớp dữ liệu cổng thanh toán (bản ghi SePay và VNPay gốc) với giao dịch hệ
 * thống theo mã giao dịch và số tiền. Chỉ đánh dấu đã đối soát trên bản ghi SePay, không sửa giao dịch gốc.
 */
@Service
public class ReconciliationService {

    static final Duration MAX_PERIOD = Duration.ofDays(366);

    public record Mismatch(Long sepayId, UUID paymentId, long gatewayAmountVnd, Integer systemAmountVnd, SepayResult result,
            String reason) {
    }

    public record Result(Instant from, Instant to, int gatewayCount, int matchedCount, int mismatchedCount,
            long gatewayTotalVnd, long systemTotalVnd, List<Mismatch> mismatches) {
    }

    private final SepayTransactionRepository sepay;
    private final VnpayTransactionRepository vnpay;
    private final PaymentTransactionRepository payments;
    private final AuditLogService audit;
    private final Clock clock;

    public ReconciliationService(SepayTransactionRepository sepay, VnpayTransactionRepository vnpay,
            PaymentTransactionRepository payments,
            AuditLogService audit, Clock clock) {
        this.sepay = sepay;
        this.vnpay = vnpay;
        this.payments = payments;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public Result reconcile(Instant from, Instant to) {
        if (!to.isAfter(from) || Duration.between(from, to).compareTo(MAX_PERIOD) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Kỳ đối soát không hợp lệ (tối đa 1 năm)");
        }
        List<SepayTransaction> gateway = sepay.findIncomingInPeriod(from, to);
        List<PaymentTransaction> system = payments.findByMethodAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                PaymentMethod.SEPAY_QR, from, to);
        Result result = merge(compare(from, to, gateway, system), compareVnpay(from, to, vnpay.findPaidInPeriod(from, to),
                payments.findByMethodAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(PaymentMethod.VNPAY, from, to)));

        Instant now = clock.instant();
        UUID actor = CurrentUser.id();
        gateway.forEach(tx -> tx.markReconciled(actor, now));
        audit.log("RECONCILIATION_RUN", "sepay_transaction", null, "Kỳ " + from + " đến " + to + ": " + result.matchedCount()
                + " khớp, " + result.mismatchedCount() + " lệch");
        return result;
    }

    static Result compare(Instant from, Instant to, List<SepayTransaction> gateway, List<PaymentTransaction> system) {
        Map<Long, PaymentTransaction> bySepayId = new HashMap<>();
        for (PaymentTransaction p : system) {
            Long id = sepayIdOf(p.getProviderRef());
            if (id != null) {
                bySepayId.put(id, p);
            }
        }
        List<Mismatch> mismatches = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        int matched = 0;
        long gatewayTotal = 0;
        for (SepayTransaction tx : gateway) {
            seen.add(tx.getId());
            gatewayTotal += tx.getTransferAmount();
            PaymentTransaction payment = bySepayId.get(tx.getId());
            if (tx.getResult() != SepayResult.MATCHED) {
                mismatches.add(new Mismatch(tx.getId(), payment == null ? null : payment.getId(), tx.getTransferAmount(),
                        payment == null ? null : payment.getAmountVnd(), tx.getResult(), tx.getNote()));
            } else if (payment == null) {
                mismatches.add(new Mismatch(tx.getId(), null, tx.getTransferAmount(), null, tx.getResult(),
                        "Cổng báo thành công nhưng hệ thống không có giao dịch"));
            } else if (payment.getAmountVnd() != tx.getTransferAmount()) {
                mismatches.add(new Mismatch(tx.getId(), payment.getId(), tx.getTransferAmount(), payment.getAmountVnd(),
                        tx.getResult(), "Số tiền lệch"));
            } else {
                matched++;
            }
        }
        long systemTotal = 0;
        for (PaymentTransaction p : system) {
            systemTotal += p.getAmountVnd();
            Long id = sepayIdOf(p.getProviderRef());
            if (id == null || !seen.contains(id)) {
                mismatches.add(new Mismatch(id, p.getId(), 0, p.getAmountVnd(), null, "Hệ thống có giao dịch nhưng không có dữ liệu cổng trong kỳ"));
            }
        }
        return new Result(from, to, gateway.size(), matched, mismatches.size(), gatewayTotal, systemTotal, mismatches);
    }

    /**
     * Giống {@link #compare} cho VNPay, khớp theo vnp_TransactionNo. VNPay không có mã SePay nên {@code sepayId} để trống
     * và lý do ghi kèm mã giao dịch VNPay.
     */
    static Result compareVnpay(Instant from, Instant to, List<VnpayTransaction> received, List<PaymentTransaction> system) {
        // Cùng một giao dịch có thể được báo nhiều lần (IPN, trang return)
        Map<String, VnpayTransaction> gateway = new LinkedHashMap<>();
        received.forEach(tx -> gateway.putIfAbsent(String.valueOf(tx.getTransactionNo()), tx));
        Map<String, PaymentTransaction> byTxnNo = new HashMap<>();
        for (PaymentTransaction p : system) {
            byTxnNo.put(vnpayNoOf(p.getProviderRef()), p);
        }
        List<Mismatch> mismatches = new ArrayList<>();
        int matched = 0;
        long gatewayTotal = 0;
        for (Map.Entry<String, VnpayTransaction> entry : gateway.entrySet()) {
            VnpayTransaction tx = entry.getValue();
            gatewayTotal += tx.getAmountVnd();
            PaymentTransaction payment = byTxnNo.get(entry.getKey());
            String reason = null;
            if (tx.getResult() != VnpayResult.MATCHED) {
                reason = tx.getNote();
            } else if (payment == null) {
                reason = "Cổng báo thành công nhưng hệ thống không có giao dịch";
            } else if (payment.getAmountVnd() != tx.getAmountVnd()) {
                reason = "Số tiền lệch";
            }
            if (reason == null) {
                matched++;
            } else {
                mismatches.add(new Mismatch(null, payment == null ? null : payment.getId(), tx.getAmountVnd(),
                        payment == null ? null : payment.getAmountVnd(), SepayResult.valueOf(tx.getResult().name()),
                        "VNPay " + entry.getKey() + ": " + reason));
            }
        }
        long systemTotal = 0;
        for (PaymentTransaction p : system) {
            systemTotal += p.getAmountVnd();
            String txnNo = vnpayNoOf(p.getProviderRef());
            if (!gateway.containsKey(txnNo)) {
                mismatches.add(new Mismatch(null, p.getId(), 0, p.getAmountVnd(), null,
                        "VNPay " + txnNo + ": Hệ thống có giao dịch nhưng không có dữ liệu cổng trong kỳ"));
            }
        }
        return new Result(from, to, gateway.size(), matched, mismatches.size(), gatewayTotal, systemTotal, mismatches);
    }

    private static Result merge(Result a, Result b) {
        List<Mismatch> all = new ArrayList<>(a.mismatches());
        all.addAll(b.mismatches());
        return new Result(a.from(), a.to(), a.gatewayCount() + b.gatewayCount(), a.matchedCount() + b.matchedCount(),
                all.size(), a.gatewayTotalVnd() + b.gatewayTotalVnd(), a.systemTotalVnd() + b.systemTotalVnd(), all);
    }

    /** providerRef có dạng VNPAY-{mã giao dịch} hoặc VNPAY-{mã giao dịch}/{mã ngân hàng}. */
    static String vnpayNoOf(String providerRef) {
        if (providerRef == null || !providerRef.startsWith("VNPAY-")) {
            return "không rõ mã";
        }
        String rest = providerRef.substring("VNPAY-".length());
        int slash = rest.indexOf('/');
        return slash < 0 ? rest : rest.substring(0, slash);
    }

    /** providerRef có dạng SEPAY-{id} hoặc SEPAY-{id}/{mã ngân hàng}. */
    static Long sepayIdOf(String providerRef) {
        if (providerRef == null || !providerRef.startsWith("SEPAY-")) {
            return null;
        }
        String rest = providerRef.substring("SEPAY-".length());
        int slash = rest.indexOf('/');
        try {
            return Long.valueOf(slash < 0 ? rest : rest.substring(0, slash));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Transactional
    public SepayTransaction note(Long sepayId, String note) {
        SepayTransaction tx = sepay.findById(sepayId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy giao dịch"));
        tx.addReconcileNote(note.trim());
        audit.log("RECONCILIATION_NOTE", "sepay_transaction", sepayId, note.trim());
        return tx;
    }
}

package com.metroticket_api.payment;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Ghi nhận thanh toán. Thu tại chỗ (tiền mặt, thẻ POS) ghi ngay qua {@link #charge}; thanh toán online đi qua cổng
 * (VNPay, SePay) chỉ được ghi khi cổng báo về ({@link #recordVnpay}, {@link #recordSepay}).
 * Chạy trong transaction của nghiệp vụ gọi tới để vé/lượt gửi xe và giao dịch cùng thành công hoặc cùng huỷ.
 */
@Service
public class PaymentService {

    private final PaymentTransactionRepository payments;
    private final Clock clock;
    private final org.springframework.beans.factory.ObjectProvider<com.metroticket_api.notification.NotificationDispatcher> notifier;

    public PaymentService(PaymentTransactionRepository payments, Clock clock,
            org.springframework.beans.factory.ObjectProvider<com.metroticket_api.notification.NotificationDispatcher> notifier) {
        this.payments = payments;
        this.clock = clock;
        this.notifier = notifier;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentTransaction charge(UUID userId, PaymentPurpose purpose, String referenceId, int amountVnd,
            PaymentMethod method) {
        if (method == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phải chọn phương thức thanh toán");
        }
        if (method.isGateway()) {
            // Tiền qua cổng chỉ được ghi nhận khi cổng báo về (PaymentOrderService), không ghi "đã thu" trước
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    method + " không dùng để thu tại chỗ; chọn CASH hoặc CARD");
        }
        if (amountVnd < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Số tiền thanh toán không hợp lệ");
        }
        String providerRef = method == PaymentMethod.CASH ? null
                : "MOCK-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
        return payments.save(new PaymentTransaction(userId, purpose, referenceId, amountVnd, method, providerRef,
                clock.instant()));
    }

    /**
     * Tiền đã về nhưng đơn không còn nhận thanh toán (hết hạn, đã huỷ, trả hai lần): ghi giao dịch chờ hoàn để kế toán
     * xác nhận bằng {@link #confirmRefunded} như mọi khoản hoàn khác.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentTransaction recordForRefund(UUID userId, PaymentPurpose purpose, String referenceId, int amountVnd,
            PaymentMethod method, String gatewayId, String bankReference) {
        PaymentTransaction payment = new PaymentTransaction(userId, purpose, referenceId, amountVnd, method,
                providerRef(method == PaymentMethod.VNPAY ? "VNPAY-" : "SEPAY-", gatewayId, bankReference), clock.instant());
        payment.markRefundPending();
        return payments.save(payment);
    }

    private static String providerRef(String prefix, String gatewayId, String bankReference) {
        String ref = prefix + gatewayId + (bankReference == null || bankReference.isBlank() ? "" : "/" + bankReference);
        return ref.length() > 100 ? ref.substring(0, 100) : ref;
    }

    /** Ghi nhận tiền chuyển khoản đã về qua SePay (gọi từ webhook). */
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentTransaction recordSepay(UUID userId, PaymentPurpose purpose, String referenceId, int amountVnd,
            long sepayId, String bankReference) {
        return payments.save(new PaymentTransaction(userId, purpose, referenceId, amountVnd, PaymentMethod.SEPAY_QR,
                providerRef("SEPAY-", String.valueOf(sepayId), bankReference), clock.instant()));
    }

    /** Ghi nhận tiền VNPay đã trừ của khách (gọi khi IPN/return báo thành công). */
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentTransaction recordVnpay(UUID userId, PaymentPurpose purpose, String referenceId, int amountVnd,
            String transactionNo, String bankTranNo) {
        return payments.save(new PaymentTransaction(userId, purpose, referenceId, amountVnd, PaymentMethod.VNPAY,
                providerRef("VNPAY-", transactionNo, bankTranNo), clock.instant()));
    }

    /**
     * Hoàn các giao dịch thành công của một tham chiếu; trả về tổng tiền. Giao dịch giả lập/thẻ được coi là hoàn ngay;
     * chuyển khoản (SePay) và VNPay chưa gọi API hoàn tiền tự động nên chuyển REFUND_PENDING để kế toán hoàn
     * (chuyển trả hoặc thao tác hoàn trên cổng VNPay) rồi xác nhận.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public RefundSummary refundAll(PaymentPurpose purpose, String referenceId) {
        List<PaymentTransaction> succeeded = payments.findByPurposeAndReferenceIdAndStatus(purpose, referenceId,
                PaymentStatus.SUCCEEDED);
        int total = 0;
        boolean pending = false;
        for (PaymentTransaction payment : succeeded) {
            if (payment.getMethod().isGateway() || payment.getMethod() == PaymentMethod.CASH) {
                payment.markRefundPending();
                pending = true;
            } else {
                payment.markRefunded(clock.instant());
            }
            total += payment.getAmountVnd();
        }
        return new RefundSummary(total, pending);
    }

    public record RefundSummary(int amountVnd, boolean awaitingManualTransfer) {
    }

    /** Kế toán xác nhận đã chuyển trả tiền cho khách. */
    @Transactional
    public PaymentTransaction confirmRefunded(UUID paymentId) {
        PaymentTransaction payment = payments.findById(paymentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy giao dịch"));
        if (payment.getStatus() != PaymentStatus.REFUND_PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Giao dịch không ở trạng thái chờ hoàn tiền");
        }
        payment.markRefunded(clock.instant());
        if (payment.getUserId() != null) {
            notifier.ifAvailable(n -> n.dispatch(com.metroticket_api.notification.NotificationDispatcher.Request
                    .of(payment.getUserId(), com.metroticket_api.notification.NotificationType.PAYMENT,
                            "Đã hoàn tiền", "Đã chuyển trả " + payment.getAmountVnd() + " đ về tài khoản của bạn.")
                    .dedupe("PAYMENT_REFUNDED:" + payment.getId()).withEmail()));
        }
        return payment;
    }
}

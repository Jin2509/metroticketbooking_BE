package com.metroticket_api.payment;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.security.CurrentUser;
import com.metroticket_api.system.SystemParamKey;
import com.metroticket_api.system.SystemParamService;
import com.metroticket_api.ticket.SecureCodes;

/**
 * Thanh toán online qua cổng: VNPay (mặc định) hoặc chuyển khoản VietQR báo về qua SePay.
 *
 * <pre>
 * Mua vé (VNPAY) → vé PENDING_PAYMENT + đơn PENDING kèm paymentUrl (link VNPay đã ký, hết hạn cùng đơn)
 *   → app mở paymentUrl → khách trả bằng thẻ ATM/QR/thẻ quốc tế trên trang VNPay
 *   → VNPay gọi IPN (và chuyển trình duyệt về trang return) → kiểm chữ ký + số tiền → đơn PAID, vé ACTIVE
 *   → khách huỷ/thất bại trên VNPay → đơn CANCELLED, nhả chỗ giữ
 * </pre>
 *
 * <pre>
 * Mua vé (SEPAY_QR) → vé PENDING_PAYMENT + đơn PENDING (mã MTQxxxxxxxx, hết hạn theo tham số PAYMENT_QR_TTL_MINUTES)
 *   → app hiển thị ảnh QR (số tiền + nội dung = mã đơn) → khách chuyển khoản
 *   → SePay POST webhook → xác thực → khớp mã đơn + số tiền → đơn PAID, vé ACTIVE
 * Hết hạn chưa trả → đơn EXPIRED, vé CANCELLED (job mỗi phút).
 * </pre>
 *
 * <p>Quy tắc khớp tiền:</p>
 * <ul>
 *   <li>Chỉ xử lý mỗi giao dịch SePay đúng một lần (khoá chính = id SePay); SePay gửi lại thì trả thành công luôn.</li>
 *   <li>Bỏ qua tiền ra và giao dịch không phải tài khoản thụ hưởng đã cấu hình.</li>
 *   <li>Phải chuyển đúng số tiền: thiếu hoặc thừa đều không tạo vé, đơn vẫn chờ, ghi AMOUNT_MISMATCH để đối soát.</li>
 *   <li>Tiền về sau khi đơn hết hạn, đơn đã huỷ hoặc trả 2 lần: không tạo vé, ghi NEEDS_REFUND để Kế toán xử lý.</li>
 * </ul>
 */
@Service
public class PaymentOrderService {

    private static final Logger log = LoggerFactory.getLogger(PaymentOrderService.class);
    static final int CODE_SUFFIX_LENGTH = 8;
    static final long JOB_LOCK_EXPIRE_ORDERS = 7_301L;

    /**
     * {@code purpose} + {@code referenceId}: đơn này trả cho vé, lượt đặt chỗ hay vé tháng gửi xe nào, để app mở đúng
     * màn sau khi thanh toán xong (kể cả khi mở lại app giữa chừng).
     */
    public record PaymentInstruction(String orderCode, int amountVnd, PaymentOrderStatus status, Instant expiresAt,
            /* SePay: chuỗi VietQR để app tự vẽ; null khi đơn không còn chờ, đơn VNPay hoặc không biết mã BIN */
            String qrContent,
            /* SePay: ảnh chỉ có mã QR (không kèm ngân hàng, số tài khoản, tên người nhận) */
            String qrImageUrl,
            Instant paidAt, PaymentPurpose purpose, String referenceId,
            /* Cổng thanh toán của đơn: VNPAY hoặc SEPAY_QR */
            PaymentMethod method,
            /* VNPay: link trang thanh toán để app mở bằng trình duyệt; null khi đơn không còn chờ */
            String paymentUrl) {
    }

    /** Kết quả xử lý một lần VNPay báo về. {@code rspCode}/{@code message} là nội dung trả lời IPN theo tài liệu VNPay. */
    public record VnpayOutcome(String rspCode, String message, String orderCode, PaymentOrderStatus status,
            String responseCode) {
        static VnpayOutcome of(String rspCode, String message) {
            return new VnpayOutcome(rspCode, message, null, null, null);
        }
    }

    /** Mô tả vnp_ResponseCode thường gặp (bảng mã lỗi trong tài liệu VNPay). */
    static final Map<String, String> VNPAY_CODES = Map.ofEntries(
            Map.entry("00", "Giao dịch thành công"),
            Map.entry("07", "Trừ tiền thành công nhưng giao dịch bị nghi ngờ"),
            Map.entry("09", "Thẻ/tài khoản chưa đăng ký InternetBanking"),
            Map.entry("10", "Xác thực thông tin thẻ/tài khoản sai quá 3 lần"),
            Map.entry("11", "Hết hạn chờ thanh toán"),
            Map.entry("12", "Thẻ/tài khoản bị khoá"),
            Map.entry("13", "Nhập sai mật khẩu OTP"),
            Map.entry("24", "Khách hàng huỷ giao dịch"),
            Map.entry("51", "Tài khoản không đủ số dư"),
            Map.entry("65", "Tài khoản vượt hạn mức giao dịch trong ngày"),
            Map.entry("75", "Ngân hàng thanh toán đang bảo trì"),
            Map.entry("79", "Nhập sai mật khẩu thanh toán quá số lần quy định"),
            Map.entry("99", "Lỗi khác"));

    private final PaymentOrderRepository orders;
    private final SepayTransactionRepository sepayTransactions;
    private final PaymentService payments;
    private final PaymentProps.Sepay sepay;
    private final VnpayClient vnpay;
    private final VnpayTransactionRepository vnpayTransactions;
    private final Map<PaymentPurpose, PaymentFulfiller> fulfillers = new EnumMap<>(PaymentPurpose.class);
    private final Pattern codePattern;
    private final Clock clock;
    private final com.metroticket_api.notification.NotificationDispatcher notifier;
    private final SystemParamService params;
    private final TransactionTemplate transaction;

    public PaymentOrderService(PaymentOrderRepository orders, SepayTransactionRepository sepayTransactions,
            PaymentService payments, PaymentProps props, List<PaymentFulfiller> fulfillerBeans, Clock clock,
            com.metroticket_api.notification.NotificationDispatcher notifier, SystemParamService params,
            VnpayClient vnpay, VnpayTransactionRepository vnpayTransactions, PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.vnpay = vnpay;
        this.vnpayTransactions = vnpayTransactions;
        this.notifier = notifier;
        this.params = params;
        this.orders = orders;
        this.sepayTransactions = sepayTransactions;
        this.payments = payments;
        this.sepay = props.sepay();
        this.clock = clock;
        fulfillerBeans.forEach(f -> fulfillers.put(f.purpose(), f));
        this.codePattern = Pattern.compile(Pattern.quote(sepay.codePrefix().toUpperCase(Locale.ROOT))
                + "[A-Z0-9]{" + CODE_SUFFIX_LENGTH + "}");
    }

    // ===================== Tạo đơn / xem / huỷ =====================

    /**
     * Gọi trong transaction mua vé: tạo đơn chờ thanh toán cho hàng hoá {@code referenceId} qua cổng {@code method}
     * (VNPAY hoặc SEPAY_QR).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentOrder createOrder(UUID userId, PaymentPurpose purpose, String referenceId, int amountVnd,
            PaymentMethod method) {
        if (method == PaymentMethod.VNPAY) {
            if (!vnpay.configured()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Thanh toán VNPay chưa được cấu hình");
            }
        } else if (method == PaymentMethod.SEPAY_QR) {
            if (!sepay.enabled() || sepay.accountNumber().isBlank() || sepay.bank().isBlank()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Thanh toán QR chưa được cấu hình");
            }
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phương thức " + method + " không qua cổng thanh toán");
        }
        if (amountVnd <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Số tiền thanh toán phải lớn hơn 0");
        }
        if (orders.countByUserIdAndStatus(userId, PaymentOrderStatus.PENDING) >= sepay.maxPendingOrdersPerUser()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Bạn đang có quá nhiều đơn chưa thanh toán, hãy thanh toán hoặc huỷ bớt");
        }
        String code;
        do {
            code = SecureCodes.humanCode(sepay.codePrefix().toUpperCase(Locale.ROOT), CODE_SUFFIX_LENGTH);
        } while (orders.existsByOrderCode(code));
        Instant now = clock.instant();
        PaymentOrder order = new PaymentOrder(code, userId, purpose, referenceId, amountVnd,
                now.plus(Duration.ofMinutes(params.intValue(SystemParamKey.PAYMENT_QR_TTL_MINUTES))), method);
        if (method == PaymentMethod.VNPAY) {
            order.attachPaymentUrl(vnpay.buildPaymentUrl(code, amountVnd, now, order.getExpiresAt(), clientIp()));
        }
        return orders.save(order);
    }

    /** IP của khách gửi sang VNPay (bắt buộc). Sau reverse proxy thì lấy IP đầu tiên trong X-Forwarded-For. */
    private static String clientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return "127.0.0.1";
        }
        var request = attrs.getRequest();
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip = forwarded != null && !forwarded.isBlank() ? forwarded.split(",")[0].trim() : request.getRemoteAddr();
        if (ip == null || ip.isBlank() || ip.equals("0:0:0:0:0:0:0:1") || ip.equals("::1")) {
            return "127.0.0.1";
        }
        return ip.length() > 45 ? ip.substring(0, 45) : ip;
    }

    public PaymentInstruction instructionOf(PaymentOrder order) {
        String url = null;
        String content = null;
        boolean pending = order.getStatus() == PaymentOrderStatus.PENDING;
        if (pending && order.getMethod() == PaymentMethod.SEPAY_QR) {
            url = sepay.qrImageUrl()
                    + "?acc=" + encode(sepay.accountNumber())
                    + "&bank=" + encode(sepay.bank())
                    + "&amount=" + order.getAmountVnd()
                    + "&des=" + encode(order.getOrderCode())
                    + "&template=qronly";
            content = VietQr.binOf(sepay.bank())
                    .map(bin -> VietQr.build(bin, sepay.accountNumber(), order.getAmountVnd(), order.getOrderCode()))
                    .orElse(null);
        }
        return new PaymentInstruction(order.getOrderCode(), order.getAmountVnd(), order.getStatus(),
                order.getExpiresAt(), content, url, order.getPaidAt(), order.getPurpose(), order.getReferenceId(),
                order.getMethod(), pending ? order.getPaymentUrl() : null);
    }

    @Transactional(readOnly = true)
    public Optional<PaymentInstruction> instructionFor(PaymentPurpose purpose, String referenceId) {
        return orders.findByPurposeAndReferenceId(purpose, referenceId).map(this::instructionOf);
    }

    /** App gọi định kỳ (polling) để biết đơn đã thanh toán chưa. Chỉ chủ đơn xem được. */
    @Transactional(readOnly = true)
    public PaymentInstruction getMine(String orderCode) {
        return instructionOf(requireMine(orders.findByOrderCode(normalize(orderCode))));
    }

    @Transactional
    public PaymentInstruction cancelMine(String orderCode) {
        PaymentOrder order = requireMine(orders.findByOrderCodeForUpdate(normalize(orderCode)));
        if (order.getStatus() != PaymentOrderStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chỉ huỷ được đơn đang chờ thanh toán");
        }
        order.cancel();
        fulfiller(order).release(order);
        return instructionOf(order);
    }

    // ===================== Webhook =====================

    /** Xử lý idempotent. Mọi kết quả (kể cả không khớp) đều trả về bình thường để SePay không gửi lại. */
    public SepayResult handleWebhook(SepayWebhookPayload payload) {
        return recordingMoney("SePay " + payload.id(), failure -> processSepay(payload, failure));
    }

    /**
     * Chạy {@code process} trong một transaction. Nếu giao vé/chỗ gửi xe ném lỗi thì cả transaction đã bị huỷ, nên chạy
     * lại lần hai không giao hàng nữa mà ghi tiền về và chuyển sang chờ hoàn: tiền khách trả luôn có dấu vết.
     */
    private <T> T recordingMoney(String source, Function<String, T> process) {
        try {
            return transaction.execute(status -> process.apply(null));
        } catch (FulfilmentException e) {
            log.error("{}: lỗi khi kích hoạt đơn, chuyển sang chờ hoàn tiền", source, e.getCause());
            String failure = "Lỗi hệ thống khi kích hoạt (" + e.getCause().getClass().getSimpleName() + ")";
            return transaction.execute(status -> process.apply(failure));
        }
    }

    private static final class FulfilmentException extends RuntimeException {
        FulfilmentException(RuntimeException cause) {
            super(cause);
        }
    }

    private SepayResult processSepay(SepayWebhookPayload payload, String systemFailure) {
        if (sepayTransactions.existsById(payload.id())) {
            return sepayTransactions.findById(payload.id()).map(SepayTransaction::getResult).orElse(SepayResult.IGNORED);
        }
        Instant now = clock.instant();
        SepayTransaction tx = sepayTransactions.saveAndFlush(new SepayTransaction(payload, now));

        if (!payload.incoming()) {
            tx.resolve(SepayResult.IGNORED, null, "Giao dịch tiền ra");
            return tx.getResult();
        }
        if (payload.accountNumber() != null && !payload.accountNumber().equals(sepay.accountNumber())) {
            tx.resolve(SepayResult.IGNORED, null, "Khác tài khoản thụ hưởng " + sepay.accountNumber());
            return tx.getResult();
        }
        Optional<String> code = extractCode(payload);
        Optional<PaymentOrder> found = code.flatMap(orders::findByOrderCodeForUpdate);
        if (found.isEmpty()) {
            tx.resolve(SepayResult.UNMATCHED, null, code.map(c -> "Không có đơn " + c).orElse("Không thấy mã đơn trong nội dung"));
            log.warn("SePay {}: không khớp đơn (content='{}')", payload.id(), payload.content());
            return tx.getResult();
        }
        PaymentOrder order = found.get();
        long amount = payload.transferAmount();

        if (order.getStatus() != PaymentOrderStatus.PENDING) {
            String reason = switch (order.getStatus()) {
                case PAID -> "Đơn đã được thanh toán trước đó (chuyển trùng)";
                case EXPIRED -> "Tiền về sau khi đơn đã hết hạn";
                default -> "Đơn đã bị khách huỷ";
            };
            tx.resolve(SepayResult.NEEDS_REFUND, order.getId(), reason);
            payments.recordForRefund(order.getUserId(), order.getPurpose(), order.getReferenceId(),
                    Math.toIntExact(amount), PaymentMethod.SEPAY_QR, String.valueOf(payload.id()), payload.referenceCode());
            // Khách đã mất tiền mà không nhận được gì: báo để khách biết tiền sẽ được hoàn
            notifyPayment(order, "Đã nhận " + amount + " đ, đang chờ hoàn tiền", "Đơn " + order.getOrderCode() + ": "
                    + reason.toLowerCase(Locale.ROOT) + ". Bộ phận hỗ trợ sẽ hoàn lại khoản này cho bạn.",
                    "PAYMENT_REFUND:" + payload.id() + ":", true);
            return tx.getResult();
        }
        if (amount != order.getAmountVnd()) {
            tx.resolve(SepayResult.AMOUNT_MISMATCH, order.getId(),
                    "Chuyển " + amount + " đ, cần " + order.getAmountVnd() + " đ");
            notifyPayment(order, "Số tiền chuyển khoản không khớp", "Đơn " + order.getOrderCode() + " cần "
                    + order.getAmountVnd() + " đ nhưng nhận được " + amount
                    + " đ nên chưa được kích hoạt. Vui lòng liên hệ bộ phận hỗ trợ để được xử lý.",
                    "PAYMENT_MISMATCH:" + payload.id() + ":", true);
            return tx.getResult();
        }

        int paid = Math.toIntExact(amount);
        order.markPaid(paid, payload.id(), now);
        payments.recordSepay(order.getUserId(), order.getPurpose(), order.getReferenceId(), paid, payload.id(),
                payload.referenceCode());
        String failure = deliver(order, paid, now, systemFailure);
        if (failure != null) {
            tx.resolve(SepayResult.NEEDS_REFUND, order.getId(), failure);
            return tx.getResult();
        }
        tx.resolve(SepayResult.MATCHED, order.getId(), null);
        return tx.getResult();
    }

    /**
     * Đơn đã nhận đủ tiền: giao vé/lượt gửi xe/vé tháng rồi báo khách. Không giao được thì chuyển giao dịch sang chờ
     * hoàn và trả về lý do; thành công trả null.
     */
    private String deliver(PaymentOrder order, int paid, Instant now, String systemFailure) {
        String failure = systemFailure;
        if (failure == null) {
            try {
                failure = fulfiller(order).fulfil(order, now);
                orders.flush(); // lỗi ràng buộc DB phải lộ ra ở đây, không phải lúc commit
            } catch (RuntimeException e) {
                throw new FulfilmentException(e);
            }
        }
        if (failure != null) {
            payments.refundAll(order.getPurpose(), order.getReferenceId());
            notifyPayment(order, "Đã nhận " + paid + " đ nhưng không kích hoạt được",
                    "Đơn " + order.getOrderCode() + ": " + failure + ". Vui lòng liên hệ bộ phận hỗ trợ.", "PAYMENT_REFUND:", false);
            return failure;
        }
        notifyPayment(order, "Thanh toán thành công", "Đã nhận " + paid + " đ cho đơn " + order.getOrderCode() + ". "
                + switch (order.getPurpose()) {
                    case TICKET -> "Vé của bạn đã sẵn sàng.";
                    case PARKING_BOOKING -> "Lượt gửi xe đã được xác nhận.";
                    default -> "Vé tháng gửi xe đã được kích hoạt.";
                }, "PAYMENT_PAID:", true);
        return null;
    }

    // ===================== VNPay =====================

    /**
     * Xử lý kết quả VNPay báo về (IPN hoặc trang return), idempotent: IPN gửi lại, hoặc cả IPN lẫn return cùng tới, chỉ
     * giao hàng một lần (khoá dòng đơn + so vnp_TransactionNo đã lưu).
     */
    public VnpayOutcome handleVnpay(Map<String, String> p, VnpayTransaction.Source source) {
        return recordingMoney("VNPay " + p.get("vnp_TransactionNo"), failure -> processVnpay(p, source, failure));
    }

    private VnpayOutcome processVnpay(Map<String, String> p, VnpayTransaction.Source source, String systemFailure) {
        if (!vnpay.verify(p)) {
            log.warn("VNPay {}: sai chữ ký (txnRef={})", source, p.get("vnp_TxnRef"));
            return VnpayOutcome.of("97", "Invalid signature");
        }
        long amount;
        try {
            amount = Long.parseLong(p.getOrDefault("vnp_Amount", "")) / 100;
        } catch (NumberFormatException e) {
            return VnpayOutcome.of("04", "Invalid amount");
        }
        String code = normalize(p.get("vnp_TxnRef"));
        String responseCode = p.get("vnp_ResponseCode");
        String txnNo = p.get("vnp_TransactionNo");
        boolean success = "00".equals(responseCode) && "00".equals(p.getOrDefault("vnp_TransactionStatus", responseCode));
        Instant now = clock.instant();

        Optional<PaymentOrder> found = orders.findByOrderCodeForUpdate(code)
                .filter(o -> o.getMethod() == PaymentMethod.VNPAY);
        if (found.isEmpty()) {
            saveOnce(new VnpayTransaction(p, amount, source, now)
                    .resolve(VnpayResult.UNMATCHED, null, "Không có đơn VNPay " + code));
            return VnpayOutcome.of("01", "Order not found");
        }
        PaymentOrder order = found.get();
        if (order.getStatus() == PaymentOrderStatus.PAID && Objects.equals(order.getGatewayTxnNo(), txnNo)) {
            // VNPay gửi lại IPN, hoặc IPN tới sau trang return: đã xử lý rồi
            return outcome("02", "Order already confirmed", order, responseCode);
        }
        if (amount != order.getAmountVnd()) {
            saveOnce(new VnpayTransaction(p, amount, source, now).resolve(VnpayResult.AMOUNT_MISMATCH,
                    order.getId(), "VNPay báo " + amount + " đ, đơn cần " + order.getAmountVnd() + " đ"));
            return outcome("04", "Invalid amount", order, responseCode);
        }
        if (order.getStatus() != PaymentOrderStatus.PENDING) {
            if (success) {
                String reason = switch (order.getStatus()) {
                    case PAID -> "Đơn đã được thanh toán bằng giao dịch khác";
                    case EXPIRED -> "Thanh toán xong sau khi đơn đã hết hạn";
                    default -> "Đơn đã bị huỷ trước khi thanh toán xong";
                };
                if (!saveOnce(new VnpayTransaction(p, amount, source, now)
                        .resolve(VnpayResult.NEEDS_REFUND, order.getId(), reason))) {
                    // IPN gửi lại hoặc khách tải lại trang kết quả: khoản này đã được ghi chờ hoàn
                    return outcome("02", "Order already confirmed", order, responseCode);
                }
                payments.recordForRefund(order.getUserId(), order.getPurpose(), order.getReferenceId(),
                        Math.toIntExact(amount), PaymentMethod.VNPAY, txnNo, p.get("vnp_BankTranNo"));
                notifyPayment(order, "Đã nhận " + amount + " đ, đang chờ hoàn tiền", "Đơn " + order.getOrderCode()
                        + ": " + reason.toLowerCase(Locale.ROOT) + ". Bộ phận hỗ trợ sẽ hoàn lại khoản này cho bạn.",
                        "PAYMENT_REFUND:VNPAY-" + txnNo + ":", true);
            }
            return outcome("02", "Order already confirmed", order, responseCode);
        }
        if (!success) {
            order.cancel();
            fulfiller(order).release(order);
            String reason = VNPAY_CODES.getOrDefault(responseCode, "Mã lỗi " + responseCode);
            vnpayTransactions.save(new VnpayTransaction(p, amount, source, now)
                    .resolve(VnpayResult.FAILED, order.getId(), responseCode + ": " + reason));
            notifyPayment(order, "Thanh toán chưa thành công", "Đơn " + order.getOrderCode() + " đã huỷ ("
                    + reason.toLowerCase(Locale.ROOT) + "). Bạn có thể đặt lại.", "PAYMENT_FAILED:", false);
            return outcome("00", "Confirm Success", order, responseCode);
        }

        int paid = Math.toIntExact(amount);
        order.markPaidByVnpay(paid, txnNo, now);
        payments.recordVnpay(order.getUserId(), order.getPurpose(), order.getReferenceId(), paid, txnNo,
                p.get("vnp_BankTranNo"));
        String failure = deliver(order, paid, now, systemFailure);
        vnpayTransactions.save(new VnpayTransaction(p, amount, source, now).resolve(
                failure == null ? VnpayResult.MATCHED : VnpayResult.NEEDS_REFUND, order.getId(), failure));
        return outcome("00", "Confirm Success", order, responseCode);
    }

    /**
     * Lưu kết quả VNPay nếu giao dịch này chưa được ghi với cùng kết quả. Đơn đã được khoá dòng trước đó nên hai lần gọi
     * đồng thời cho cùng đơn không cùng lọt qua.
     */
    private boolean saveOnce(VnpayTransaction tx) {
        if (vnpayTransactions.existsByTxnRefAndTransactionNoAndResult(tx.getTxnRef(), tx.getTransactionNo(), tx.getResult())) {
            return false;
        }
        vnpayTransactions.save(tx);
        return true;
    }

    /** Trang return khi không ghi nhận kết quả ở đó (chỉ tin IPN): kiểm chữ ký rồi đọc trạng thái đơn hiện tại. */
    @Transactional(readOnly = true)
    public VnpayOutcome peekVnpay(Map<String, String> p) {
        if (!vnpay.verify(p)) {
            return VnpayOutcome.of("97", "Invalid signature");
        }
        return orders.findByOrderCode(normalize(p.get("vnp_TxnRef")))
                .map(o -> outcome("00", "OK", o, p.get("vnp_ResponseCode")))
                .orElse(VnpayOutcome.of("01", "Order not found"));
    }

    private static VnpayOutcome outcome(String rspCode, String message, PaymentOrder order, String responseCode) {
        return new VnpayOutcome(rspCode, message, order.getOrderCode(), order.getStatus(), responseCode);
    }

    /** Ưu tiên field {@code code} SePay đã tách; ngân hàng có thể chèn ký tự nên dò lại trong content. */
    Optional<String> extractCode(SepayWebhookPayload payload) {
        for (String candidate : new String[] { payload.code(), payload.content(), payload.description() }) {
            if (candidate == null) {
                continue;
            }
            Matcher m = codePattern.matcher(candidate.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", " "));
            if (m.find()) {
                return Optional.of(m.group());
            }
            Matcher compact = codePattern.matcher(candidate.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", ""));
            if (compact.find()) {
                return Optional.of(compact.group());
            }
        }
        return Optional.empty();
    }

    // ===================== Hết hạn =====================

    @Scheduled(fixedDelayString = "${app.payment.expiry-job-interval:1m}", initialDelayString = "${app.payment.expiry-job-interval:1m}")
    @Transactional
    public void expireOrders() {
        if (!orders.tryJobLock(JOB_LOCK_EXPIRE_ORDERS)) {
            return; // instance khác đang chạy
        }
        List<PaymentOrder> expired = orders.findExpiredPendingForUpdate(clock.instant());
        for (PaymentOrder order : expired) {
            order.expire();
            fulfiller(order).release(order);
            notifyPayment(order, "Đơn thanh toán đã hết hạn", "Đơn " + order.getOrderCode()
                    + " chưa nhận được tiền nên đã huỷ. Bạn có thể đặt lại.", "PAYMENT_EXPIRED:", false);
        }
        if (!expired.isEmpty()) {
            log.info("Đã huỷ giữ chỗ {} đơn thanh toán quá hạn", expired.size());
        }
    }

    private void notifyPayment(PaymentOrder order, String title, String body, String keyPrefix, boolean email) {
        String link = switch (order.getPurpose()) {
            case TICKET -> "/tickets/" + order.getReferenceId();
            case PARKING_BOOKING -> "/parking/bookings/" + order.getReferenceId();
            default -> "/parking/passes/" + order.getReferenceId();
        };
        var request = com.metroticket_api.notification.NotificationDispatcher.Request
                .of(order.getUserId(), com.metroticket_api.notification.NotificationType.PAYMENT, title, body)
                .link(link).dedupe(keyPrefix + order.getId());
        notifier.dispatch(email ? request.withEmail() : request);
    }

    private PaymentFulfiller fulfiller(PaymentOrder order) {
        PaymentFulfiller f = fulfillers.get(order.getPurpose());
        if (f == null) {
            throw new IllegalStateException("Chưa có PaymentFulfiller cho " + order.getPurpose());
        }
        return f;
    }

    private static PaymentOrder requireMine(Optional<PaymentOrder> found) {
        UUID me = CurrentUser.id();
        return found.filter(o -> o.getUserId().equals(me))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn thanh toán"));
    }

    private static String normalize(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}

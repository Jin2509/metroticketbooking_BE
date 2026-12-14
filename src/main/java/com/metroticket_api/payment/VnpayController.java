package com.metroticket_api.payment;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import com.metroticket_api.payment.PaymentOrderService.VnpayOutcome;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Hai endpoint VNPay gọi tới, không có JWT; tin cậy nhờ chữ ký HMAC-SHA512 (vnp_SecureHash).
 * <ul>
 *   <li>IPN: VNPay gọi server-to-server, trả JSON {@code {"RspCode": "00", "Message": "Confirm Success"}}.
 *   Khai báo URL này trên trang quản trị merchant VNPay.</li>
 *   <li>Return: trình duyệt của khách được chuyển về sau khi thanh toán; hiện kết quả hoặc mở lại app.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/payments/vnpay")
@Tag(name = "Payments", description = "Cổng VNPay")
public class VnpayController {

    private static final Logger log = LoggerFactory.getLogger(VnpayController.class);

    private final PaymentOrderService orders;
    private final VnpayProps props;

    public VnpayController(PaymentOrderService orders, VnpayProps props) {
        this.orders = orders;
        this.props = props;
    }

    @Operation(summary = "IPN VNPay (chỉ VNPay gọi)")
    @GetMapping("/ipn")
    public Map<String, String> ipn(@RequestParam Map<String, String> params) {
        VnpayOutcome outcome;
        try {
            outcome = orders.handleVnpay(params, VnpayTransaction.Source.IPN);
        } catch (RuntimeException e) {
            log.error("IPN VNPay lỗi (txnRef={})", params.get("vnp_TxnRef"), e);
            outcome = VnpayOutcome.of("99", "Unknow error");
        }
        log.info("IPN VNPay {} (mã {}) → {}", params.get("vnp_TxnRef"), params.get("vnp_ResponseCode"), outcome.rspCode());
        return Map.of("RspCode", outcome.rspCode(), "Message", outcome.message());
    }

    @Operation(summary = "Trang VNPay chuyển khách về sau khi thanh toán")
    @GetMapping("/return")
    public ResponseEntity<String> paymentReturn(@RequestParam Map<String, String> params) {
        VnpayOutcome outcome;
        try {
            outcome = props.processOnReturn()
                    ? orders.handleVnpay(params, VnpayTransaction.Source.RETURN)
                    : orders.peekVnpay(params);
        } catch (RuntimeException e) {
            log.error("Return VNPay lỗi (txnRef={})", params.get("vnp_TxnRef"), e);
            outcome = VnpayOutcome.of("99", "Unknow error");
        }
        String result = resultOf(outcome);
        if (!props.appReturnUrl().isBlank() && outcome.orderCode() != null) {
            String target = props.appReturnUrl() + (props.appReturnUrl().contains("?") ? "&" : "?")
                    + "orderCode=" + URLEncoder.encode(outcome.orderCode(), StandardCharsets.UTF_8)
                    + "&result=" + result;
            return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(target)).build();
        }
        return ResponseEntity.ok().contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .body(page(result, outcome));
    }

    /** SUCCESS / PROCESSING (đã trả, chờ IPN) / FAILED / INVALID (sai chữ ký, không có đơn). */
    static String resultOf(VnpayOutcome o) {
        if (o.status() == null) {
            return "INVALID";
        }
        return switch (o.status()) {
            case PAID -> "SUCCESS";
            case PENDING -> "00".equals(o.responseCode()) ? "PROCESSING" : "FAILED";
            default -> "FAILED";
        };
    }

    private static String page(String result, VnpayOutcome o) {
        String title = switch (result) {
            case "SUCCESS" -> "Thanh toán thành công";
            case "PROCESSING" -> "Đang xác nhận thanh toán";
            case "FAILED" -> "Thanh toán không thành công";
            default -> "Không xác thực được kết quả thanh toán";
        };
        String detail = switch (result) {
            case "SUCCESS" -> "Vé/dịch vụ của bạn đã được kích hoạt.";
            case "PROCESSING" -> "VNPay đã nhận tiền, hệ thống đang xác nhận. Vui lòng kiểm tra lại trong ứng dụng.";
            case "FAILED" -> PaymentOrderService.VNPAY_CODES.getOrDefault(String.valueOf(o.responseCode()),
                    "Giao dịch đã bị huỷ.") + ". Bạn có thể đặt lại trong ứng dụng.";
            default -> "Liên kết không hợp lệ hoặc đã bị sửa.";
        };
        String color = "SUCCESS".equals(result) ? "#15803d" : "FAILED".equals(result) || "INVALID".equals(result) ? "#b91c1c" : "#b45309";
        String code = o.orderCode() == null ? "" : "<p>Mã đơn: <b>" + HtmlUtils.htmlEscape(o.orderCode()) + "</b></p>";
        return """
                <!DOCTYPE html>
                <html lang="vi"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>%s</title>
                <style>body{font-family:system-ui,sans-serif;max-width:420px;margin:15vh auto;padding:0 20px;text-align:center;color:#1f2937}
                h1{color:%s;font-size:1.4rem}p{line-height:1.5}</style></head>
                <body><h1>%s</h1>%s<p>%s</p><p>Bạn có thể đóng trang này và quay lại ứng dụng Metro Ticket.</p></body></html>
                """.formatted(title, color, title, code, HtmlUtils.htmlEscape(detail));
    }
}

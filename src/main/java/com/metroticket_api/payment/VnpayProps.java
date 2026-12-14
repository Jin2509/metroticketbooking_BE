package com.metroticket_api.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Cấu hình cổng VNPay (API v2.1.0). Lấy {@code tmnCode} và {@code hashSecret} trong email VNPay gửi khi đăng ký
 * merchant (sandbox: https://pay.vnpaytest.vn/dev-registration).
 */
@ConfigurationProperties(prefix = "app.payment.vnpay")
public record VnpayProps(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String tmnCode,
        @DefaultValue("") String hashSecret,
        @DefaultValue("https://sandbox.vnpayment.vn/paymentv2/vpcpay.html") String payUrl,
        /** VNPay chuyển trình duyệt của khách về đây sau khi thanh toán (endpoint của backend). */
        @DefaultValue("http://localhost:8080/api/v1/payments/vnpay/return") String returnUrl,
        /**
         * Tuỳ chọn: deep link của app (ví dụ {@code metroticket://payment-result}). Có giá trị thì trang return
         * chuyển hướng sang app kèm {@code orderCode} và {@code status}; trống thì hiện trang HTML kết quả.
         */
        @DefaultValue("") String appReturnUrl,
        /**
         * Trang return cũng ghi nhận kết quả (đã kiểm chữ ký). Cần khi demo trên máy cá nhân, nơi VNPay không gọi
         * được IPN. Production có IPN công khai thì nên tắt để chỉ tin IPN.
         */
        @DefaultValue("true") boolean processOnReturn,
        @DefaultValue("vn") String locale,
        @DefaultValue("other") String orderType) {

    public boolean configured() {
        return enabled && !tmnCode.isBlank() && !hashSecret.isBlank();
    }
}

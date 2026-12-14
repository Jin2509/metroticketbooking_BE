package com.metroticket_api.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

class VnpayClientTest {

    static final String SECRET = "TESTSECRETKEY0123456789";

    static VnpayProps props() {
        return new VnpayProps(true, "TESTTMN1", SECRET, "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html",
                "http://localhost:8080/api/v1/payments/vnpay/return", "", true, "vn", "other");
    }

    private final VnpayClient client = new VnpayClient(props());

    /** Tham số VNPay gửi về như Spring đọc ra: đã URL-decode. */
    static Map<String, String> queryOf(String url) {
        Map<String, String> params = new HashMap<>();
        for (String pair : URI.create(url).getRawQuery().split("&")) {
            String[] kv = pair.split("=", 2);
            params.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        return params;
    }

    @Test
    void paymentUrlCarriesRequiredFieldsInVnpayUnits() {
        // 10:00 giờ Việt Nam
        String url = client.buildPaymentUrl("MTQ7KQ2X9HD", 40000, Instant.parse("2026-11-07T03:00:00Z"),
                Instant.parse("2026-11-07T03:10:00Z"), "203.0.113.7");
        assertThat(url).startsWith("https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?");
        Map<String, String> q = queryOf(url);
        assertThat(q).containsEntry("vnp_Version", "2.1.0")
                .containsEntry("vnp_Command", "pay")
                .containsEntry("vnp_TmnCode", "TESTTMN1")
                .containsEntry("vnp_Amount", "4000000")
                .containsEntry("vnp_CurrCode", "VND")
                .containsEntry("vnp_TxnRef", "MTQ7KQ2X9HD")
                .containsEntry("vnp_OrderInfo", "Thanh toan don MTQ7KQ2X9HD")
                .containsEntry("vnp_IpAddr", "203.0.113.7")
                .containsEntry("vnp_CreateDate", "20261107100000")
                .containsEntry("vnp_ExpireDate", "20261107101000")
                .containsEntry("vnp_ReturnUrl", "http://localhost:8080/api/v1/payments/vnpay/return");
        assertThat(q.get("vnp_SecureHash")).matches("[0-9a-f]{128}");
        assertThat(client.verify(q)).as("chữ ký của link tự kiểm lại được").isTrue();
    }

    @Test
    void signatureFollowsVnpayCanonicalForm() throws Exception {
        Map<String, String> params = new TreeMap<>(Map.of("vnp_OrderInfo", "Thanh toan don A&B", "vnp_Amount", "100",
                "vnp_BankCode", ""));
        // Xếp theo tên, chỉ mã hoá value (khoảng trắng thành +), bỏ tham số rỗng
        String data = "vnp_Amount=100&vnp_OrderInfo=Thanh+toan+don+A%26B";
        assertThat(VnpayClient.canonical(params, false)).isEqualTo(data);
        Mac mac = Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
        assertThat(client.sign(data)).isEqualTo(HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void tamperedOrUnsignedCallbacksAreRejected() {
        Map<String, String> q = queryOf(client.buildPaymentUrl("MTQ7KQ2X9HD", 40000, Instant.now(),
                Instant.now().plusSeconds(600), "127.0.0.1"));
        q.put("vnp_SecureHashType", "HmacSHA512");
        assertThat(client.verify(q)).as("SecureHashType không tham gia chữ ký").isTrue();
        q.put("vnp_SecureHash", q.get("vnp_SecureHash").toUpperCase());
        assertThat(client.verify(q)).as("so chữ ký không phân biệt hoa thường").isTrue();

        Map<String, String> tampered = new HashMap<>(q);
        tampered.put("vnp_Amount", "100");
        assertThat(client.verify(tampered)).isFalse();

        Map<String, String> unsigned = new HashMap<>(q);
        unsigned.remove("vnp_SecureHash");
        assertThat(client.verify(unsigned)).isFalse();

        VnpayClient otherMerchant = new VnpayClient(new VnpayProps(true, "TESTTMN1", "another-secret",
                props().payUrl(), props().returnUrl(), "", true, "vn", "other"));
        assertThat(otherMerchant.verify(q)).isFalse();
    }

    @Test
    void configuredNeedsEnabledFlagAndCredentials() {
        assertThat(client.configured()).isTrue();
        assertThat(new VnpayClient(new VnpayProps(true, "", SECRET, "", "", "", true, "vn", "other")).configured()).isFalse();
        assertThat(new VnpayClient(new VnpayProps(false, "TESTTMN1", SECRET, "", "", "", true, "vn", "other")).configured())
                .isFalse();
    }

    @Test
    void returnPageResultReflectsOrderState() {
        assertThat(VnpayController.resultOf(new PaymentOrderService.VnpayOutcome("00", "", "MTQ1", PaymentOrderStatus.PAID, "00")))
                .isEqualTo("SUCCESS");
        assertThat(VnpayController.resultOf(new PaymentOrderService.VnpayOutcome("00", "", "MTQ1", PaymentOrderStatus.PENDING, "00")))
                .isEqualTo("PROCESSING");
        assertThat(VnpayController.resultOf(new PaymentOrderService.VnpayOutcome("00", "", "MTQ1", PaymentOrderStatus.CANCELLED, "24")))
                .isEqualTo("FAILED");
        assertThat(VnpayController.resultOf(PaymentOrderService.VnpayOutcome.of("97", "Invalid signature")))
                .isEqualTo("INVALID");
    }
}

package com.metroticket_api.payment;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

/**
 * Tạo link thanh toán và kiểm chữ ký theo tài liệu VNPay v2.1.0:
 * chữ ký = HMAC-SHA512(hashSecret, các tham số vnp_* xếp theo tên, nối {@code key=URLEncode(value)} bằng {@code &}).
 */
@Component
public class VnpayClient {

    static final String VERSION = "2.1.0";
    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(VN);

    private final VnpayProps props;

    public VnpayClient(VnpayProps props) {
        this.props = props;
    }

    public boolean configured() {
        return props.configured();
    }

    /** Link chuyển khách sang trang thanh toán VNPay. Số tiền gửi sang VNPay = VND × 100. */
    public String buildPaymentUrl(String orderCode, int amountVnd, Instant createdAt, Instant expiresAt, String clientIp) {
        Map<String, String> params = new TreeMap<>();
        params.put("vnp_Version", VERSION);
        params.put("vnp_Command", "pay");
        params.put("vnp_TmnCode", props.tmnCode());
        params.put("vnp_Amount", String.valueOf((long) amountVnd * 100));
        params.put("vnp_CurrCode", "VND");
        params.put("vnp_TxnRef", orderCode);
        // VNPay yêu cầu nội dung không dấu
        params.put("vnp_OrderInfo", "Thanh toan don " + orderCode);
        params.put("vnp_OrderType", props.orderType());
        params.put("vnp_Locale", props.locale());
        params.put("vnp_ReturnUrl", props.returnUrl());
        params.put("vnp_IpAddr", clientIp == null || clientIp.isBlank() ? "127.0.0.1" : clientIp);
        params.put("vnp_CreateDate", DATE.format(createdAt));
        params.put("vnp_ExpireDate", DATE.format(expiresAt));
        String query = canonical(params, true);
        return props.payUrl() + "?" + query + "&vnp_SecureHash=" + sign(canonical(params, false));
    }

    /** Kiểm chữ ký của tham số VNPay gửi về (IPN hoặc return). Thiếu chữ ký hoặc sai đều trả false. */
    public boolean verify(Map<String, String> received) {
        String hash = received.get("vnp_SecureHash");
        if (hash == null || hash.isBlank() || props.hashSecret().isBlank()) {
            return false;
        }
        Map<String, String> fields = new TreeMap<>();
        received.forEach((k, v) -> {
            if (k.startsWith("vnp_") && !k.equals("vnp_SecureHash") && !k.equals("vnp_SecureHashType")) {
                fields.put(k, v);
            }
        });
        byte[] expected = sign(canonical(fields, false)).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = hash.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual);
    }

    String sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(props.hashSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("Không tạo được chữ ký VNPay", e);
        }
    }

    /** Chuỗi ký (chỉ mã hoá value) hoặc query string (mã hoá cả key); bỏ tham số rỗng như code mẫu của VNPay. */
    static String canonical(Map<String, String> sorted, boolean encodeKey) {
        StringJoiner joiner = new StringJoiner("&");
        sorted.forEach((k, v) -> {
            if (v != null && !v.isEmpty()) {
                joiner.add((encodeKey ? encode(k) : k) + "=" + encode(v));
            }
        });
        return joiner.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.US_ASCII);
    }
}

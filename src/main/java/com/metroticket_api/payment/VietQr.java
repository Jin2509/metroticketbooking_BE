package com.metroticket_api.payment;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Chuỗi VietQR (EMVCo, NAPAS 247) có sẵn số tiền và nội dung: mọi ứng dụng ngân hàng/ví hỗ trợ VietQR đều quét được.
 * App vẽ mã QR từ chuỗi này nên không cần hiển thị ngân hàng, số tài khoản hay tên người nhận.
 *
 * <p>Cấu trúc: 00 phiên bản · 01 "12" (QR động) · 38 người nhận (GUID NAPAS + BIN + số TK + QRIBFTTA) ·
 * 53 tiền tệ 704 · 54 số tiền · 58 VN · 62/08 nội dung · 63 CRC16-CCITT.</p>
 */
final class VietQr {

    private static final Map<String, String> BINS = Map.ofEntries(
            Map.entry("MB", "970422"), Map.entry("MBBANK", "970422"),
            Map.entry("VCB", "970436"), Map.entry("VIETCOMBANK", "970436"),
            Map.entry("ACB", "970416"),
            Map.entry("TPB", "970423"), Map.entry("TPBANK", "970423"),
            Map.entry("BIDV", "970418"),
            Map.entry("ICB", "970415"), Map.entry("VIETINBANK", "970415"),
            Map.entry("TCB", "970407"), Map.entry("TECHCOMBANK", "970407"),
            Map.entry("VPB", "970432"), Map.entry("VPBANK", "970432"),
            Map.entry("OCB", "970448"), Map.entry("MSB", "970426"),
            Map.entry("STB", "970403"), Map.entry("SACOMBANK", "970403"),
            Map.entry("HDB", "970437"), Map.entry("HDBANK", "970437"),
            Map.entry("VIB", "970441"), Map.entry("SHB", "970443"),
            Map.entry("EIB", "970431"), Map.entry("EXIMBANK", "970431"),
            Map.entry("SEAB", "970440"), Map.entry("SEABANK", "970440"),
            Map.entry("KLB", "970452"), Map.entry("KIENLONGBANK", "970452"),
            Map.entry("NCB", "970419"),
            Map.entry("LPB", "970449"), Map.entry("LPBANK", "970449"),
            Map.entry("VBA", "970405"), Map.entry("AGRIBANK", "970405"));

    private VietQr() {
    }

    /** Mã BIN NAPAS theo tên ngân hàng SePay ({@code MBBank}, {@code VCB}...) hoặc chính chuỗi BIN 6 số. */
    static Optional<String> binOf(String bank) {
        String key = bank.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        return key.matches("\\d{6}") ? Optional.of(key) : Optional.ofNullable(BINS.get(key));
    }

    /** @param content chỉ gồm ASCII, tối đa 25 ký tự (mã đơn thoả sẵn) */
    static String build(String bankBin, String accountNumber, int amountVnd, String content) {
        String beneficiary = field("00", bankBin) + field("01", accountNumber);
        String merchant = field("00", "A000000727") + field("01", beneficiary) + field("02", "QRIBFTTA");
        String body = field("00", "01")
                + field("01", "12")
                + field("38", merchant)
                + field("53", "704")
                + field("54", Integer.toString(amountVnd))
                + field("58", "VN")
                + field("62", field("08", content))
                + "6304";
        return body + String.format("%04X", crc16(body));
    }

    /** CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF). */
    static int crc16(String data) {
        int crc = 0xFFFF;
        for (byte b : data.getBytes(StandardCharsets.US_ASCII)) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
                crc &= 0xFFFF;
            }
        }
        return crc;
    }

    private static String field(String id, String value) {
        return id + String.format("%02d", value.length()) + value;
    }
}

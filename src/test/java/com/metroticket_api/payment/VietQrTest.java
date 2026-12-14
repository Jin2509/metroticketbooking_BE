package com.metroticket_api.payment;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class VietQrTest {

    @Test
    void buildsDynamicVietQrWithAmountAndOrderCode() {
        String qr = VietQr.build("970422", "0123456789", 40000, "MTQABCD2345");

        assertThat(qr).startsWith("000201010212"
                + "38540010A00000072701240006970422011001234567890208QRIBFTTA"
                + "5303704540540000" + "5802VN" + "62150811MTQABCD2345" + "6304");
        assertThat(qr.substring(qr.length() - 4))
                .isEqualTo(String.format("%04X", VietQr.crc16(qr.substring(0, qr.length() - 4))));
        assertThat(VietQr.crc16("123456789")).isEqualTo(0x29B1);
    }

    @Test
    void acceptsBankNameOrBin() {
        assertThat(VietQr.binOf("MBBank")).contains("970422");
        assertThat(VietQr.binOf("970436")).contains("970436");
        assertThat(VietQr.binOf("NoSuchBank")).isEmpty();
    }
}

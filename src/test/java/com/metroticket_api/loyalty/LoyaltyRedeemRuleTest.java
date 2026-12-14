package com.metroticket_api.loyalty;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LoyaltyRedeemRuleTest {

    @Test
    void usablePointsAreRoundedDownToWholeBlocksOf1000() {
        assertThat(LoyaltyService.usable(3500, 20_000, 40_000, 1000, 1000)).isEqualTo(3000);
        assertThat(LoyaltyService.usable(999, 20_000, 40_000, 1000, 1000)).as("chưa đủ 1000 điểm").isZero();
        assertThat(LoyaltyService.usable(50_000, 20_000, 40_000, 1000, 1000)).as("trần mỗi đơn").isEqualTo(20_000);
        assertThat(LoyaltyService.usable(50_000, 20_000, 7_500, 1000, 1000)).as("không quá giá đơn").isEqualTo(7_000);
        assertThat(LoyaltyService.usable(0, 20_000, 40_000, 1000, 1000)).isZero();
    }
}

package com.metroticket_api.external.bus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.metroticket_api.metro.station.StationService;

class BusDepartureServiceTest {

    @Test
    void keepsOnlyRoutesWithTripsLeftTodaySoonestFirst() {
        // 2026-12-14 là thứ Hai; 07:00 UTC = 14:00 giờ Việt Nam.
        Clock clock = Clock.fixed(Instant.parse("2026-12-14T07:00:00Z"), ZoneOffset.UTC);
        BusDepartureIndex index = mock(BusDepartureIndex.class);
        when(index.plansAt(eq(new BigDecimal("10.782")), eq(new BigDecimal("106.707")), eq("T2"))).thenReturn(List.of(
                plan("19", List.of(13 * 60 + 50, 14 * 60 + 20, 14 * 60 + 40, 15 * 60, 15 * 60 + 20)),
                plan("01", List.of(14 * 60 + 5, 14 * 60 + 25)),
                plan("88", List.of(9 * 60, 12 * 60))));

        List<BusDepartureDto> rows = new BusDepartureService(index, mock(StationService.class), clock)
                .upcomingAt(new BigDecimal("10.78172"), new BigDecimal("106.70651"));

        assertThat(rows).extracting(BusDepartureDto::code).containsExactly("01", "19");
        assertThat(rows.get(0).times()).containsExactly("14:05", "14:25");
        assertThat(rows.get(1).times()).containsExactly("14:20", "14:40", "15:00");
    }

    @Test
    void parsesClockText() {
        assertThat(BusDepartureIndex.minutes("05:30")).isEqualTo(330);
        assertThat(BusDepartureIndex.minutes("x")).isNull();
    }

    private static BusDepartureIndex.Plan plan(String code, List<Integer> arrivals) {
        return new BusDepartureIndex.Plan(code, code, "Tuyến " + code, null, true, "Bến cuối", "S1", "Trạm A",
                new BigDecimal("10.776"), new BigDecimal("106.700"), 120.0,
                "8 - 20", arrivals);
    }
}

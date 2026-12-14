package com.metroticket_api.parking;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class ParkingScanGuardTest {

    private static final Instant IN = Instant.parse("2026-12-01T01:00:00Z");

    @Test
    void rescanRightAfterCheckInIsRejected() {
        assertThatThrownBy(() -> ParkingService.requireNotJustScanned(IN, IN.plusSeconds(5)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("vừa vào bãi");
    }

    @Test
    void scanAfterGuardIsAllowed() {
        assertThatCode(() -> ParkingService.requireNotJustScanned(IN, IN.plus(ParkingService.RESCAN_GUARD)))
                .doesNotThrowAnyException();
        assertThatCode(() -> ParkingService.requireNotJustScanned(null, IN)).doesNotThrowAnyException();
    }

    @Test
    void plateIsOptionalButMustMatchWhenGiven() {
        assertThatCode(() -> ParkingService.requirePlateMatches("59A112345", null)).doesNotThrowAnyException();
        assertThatCode(() -> ParkingService.requirePlateMatches("59A112345", " ")).doesNotThrowAnyException();
        assertThatCode(() -> ParkingService.requirePlateMatches(PlateNumbers.normalize("59A1-12345"), "59a1-12345"))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> ParkingService.requirePlateMatches(PlateNumbers.normalize("59A1-12345"), "59A1-99999"))
                .hasMessageContaining("Biển số không khớp");
    }
}

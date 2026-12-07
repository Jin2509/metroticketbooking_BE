package com.metroticket_api.incident;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.content.ObjectStorage;
import com.metroticket_api.metro.common.StationStatus;
import com.metroticket_api.metro.staff.StaffStationService;
import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationRepository;

class IncidentStorageUnavailableTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void imageReportReturnsServiceUnavailableWhenStorageIsNotConfigured() {
        IncidentRepository incidents = Mockito.mock(IncidentRepository.class);
        StationRepository stations = Mockito.mock(StationRepository.class);
        StaffStationService staffStations = Mockito.mock(StaffStationService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<ObjectStorage> storage = Mockito.mock(ObjectProvider.class);
        AuditLogService audit = Mockito.mock(AuditLogService.class);
        UUID userId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of()));
        when(stations.findById(1L)).thenReturn(Optional.of(new Station(
                "ST001", "Bến Thành", BigDecimal.TEN, BigDecimal.TEN, null, null, null, false,
                StationStatus.ACTIVE)));
        when(storage.getIfAvailable()).thenReturn(null);

        IncidentService service = new IncidentService(incidents, stations, staffStations, storage, audit,
                Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"), ZoneOffset.UTC));
        MockMultipartFile image = new MockMultipartFile("image", "incident.png", "image/png",
                new byte[] {(byte) 0x89, 'P', 'N', 'G'});

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.report(1L, Incident.Type.EQUIPMENT, Incident.Severity.HIGH, "Cổng bị kẹt", image));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
        verify(staffStations).requireOnDutyAt(1L, null);
        Mockito.verifyNoInteractions(incidents);
    }
}

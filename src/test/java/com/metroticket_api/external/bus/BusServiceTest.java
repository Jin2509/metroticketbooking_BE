package com.metroticket_api.external.bus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.metro.station.StationService;

class BusServiceTest {

    private final BusProvider provider = mock(BusProvider.class);
    private final BusService service = new BusService(provider, mock(StationService.class));

    @Test
    void filtersByRealRadiusAndMeasuresFromTheExactCoordinate() {
        when(provider.getStopsAround(eq(new BigDecimal("10.773")), eq(new BigDecimal("106.698")), anyDouble()))
                .thenReturn(List.of(
                        stop("far", 10.7820, 106.6980),
                        stop("near", 10.7735, 106.6980),
                        stop("corner", 10.7790, 106.7045)));

        List<BusStopDto> stops = service.getNearbyStops(
                new BigDecimal("10.77312"), new BigDecimal("106.69804"), 0.5, 10);

        assertThat(stops).extracting(BusStopDto::stopId).containsExactly("near");
        assertThat(stops.get(0).distanceMeters()).isBetween(30.0, 60.0);
        assertThat(stops.get(0).key()).isEqualTo("BUS_STOP:near");
    }

    @Test
    void routeDetailAcceptsTheDisplayedRouteNumber() {
        when(provider.getRoutes()).thenReturn(List.of(new BusRouteDto("19", "Bến Thành - KCX Linh Trung", "", "42")));
        BusRouteDetailDto detail = new BusRouteDetailDto("42", "19", "Bến Thành - KCX Linh Trung", List.of());
        when(provider.getRouteDetail("42")).thenReturn(detail);

        assertThat(service.getRouteDetail("19")).isSameAs(detail);
        verify(provider).getRouteDetail("42");
    }

    @Test
    void providerWithoutBaseUrlFailsInsteadOfReturningSampleStops() {
        BusApiClient client = new BusApiClient(mock(RestTemplate.class), "", "/r", "/s", "/v", "/vs", "/vp");

        assertThatThrownBy(() -> client.getStopsAround(new BigDecimal("10.77"), new BigDecimal("106.69"), 1.0))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void providerFailureIsReportedAsBadGatewayAndStopNameIsNotUsedAsRouteName() {
        RestTemplate rest = mock(RestTemplate.class);
        BusApiClient client = new BusApiClient(rest, "https://bus.example", "/r", "/s", "/v", "/vs", "/vp");
        when(rest.getForObject(any(String.class), eq(Object.class)))
                .thenReturn(List.of(java.util.Map.of("StopId", 7, "Name", "Chợ Bến Thành", "Lat", 10.772,
                        "Lng", 106.698, "Routes", "01, 19, 19")));

        BusStopDto stop = client.getStopsAround(new BigDecimal("10.772"), new BigDecimal("106.698"), 0.5).get(0);
        assertThat(stop.routeName()).isEmpty();
        assertThat(stop.routes()).containsExactly("01", "19");
        assertThat(stop.arrivalMinutes()).isNull();

        when(rest.getForObject(any(String.class), eq(Object.class)))
                .thenThrow(new ResourceAccessException("timeout"));
        assertThatThrownBy(() -> client.getStopsAround(new BigDecimal("10.772"), new BigDecimal("106.698"), 0.5))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    private static BusStopDto stop(String id, double lat, double lng) {
        return new BusStopDto(BusStopDto.keyOf(id), id, id, BigDecimal.valueOf(lat), BigDecimal.valueOf(lng),
                null, "", "", List.of(), null);
    }
}

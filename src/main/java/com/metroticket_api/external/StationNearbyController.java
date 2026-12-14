package com.metroticket_api.external;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.external.bus.BusService;
import com.metroticket_api.external.facility.FacilityCategory;
import com.metroticket_api.external.facility.FacilityService;
import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationService;

/**
 * Mọi thứ quanh một ga trong một lần gọi, cùng định dạng {@link MapItem}: tiện ích + trạm bus, sắp theo khoảng cách.
 * Một nguồn lỗi không làm hỏng cả kết quả: loại bị lỗi được liệt kê trong {@code unavailable}.
 */
@RestController
@RequestMapping("/api/v1")
public class StationNearbyController {

    private static final Logger log = LoggerFactory.getLogger(StationNearbyController.class);

    public record NearbyResponse(MapItem station, List<MapItem> items, List<MapItem.Type> unavailable) {
    }

    private final StationService stations;
    private final FacilityService facilities;
    private final BusService buses;

    public StationNearbyController(StationService stations, FacilityService facilities, BusService buses) {
        this.stations = stations;
        this.facilities = facilities;
        this.buses = buses;
    }

    @GetMapping("/stations/{stationId}/nearby")
    public NearbyResponse nearby(
            @PathVariable Long stationId,
            @RequestParam(required = false) Set<MapItem.Type> types,
            @RequestParam(required = false) FacilityCategory category,
            @RequestParam(defaultValue = "500") @Min(50) @Max(3000) int radiusMeters,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int busLimit) {
        Station station = stations.getById(stationId);
        Set<MapItem.Type> wanted = types == null || types.isEmpty()
                ? EnumSet.of(MapItem.Type.FACILITY, MapItem.Type.BUS_STOP)
                : types;
        List<MapItem> items = new ArrayList<>();
        List<MapItem.Type> unavailable = new ArrayList<>();
        if (wanted.contains(MapItem.Type.FACILITY)) {
            try {
                facilities.getNearbyFacilities(stationId, category, radiusMeters).stream()
                        .map(MapItem::facility).forEach(items::add);
            } catch (ResponseStatusException exception) {
                log.warn("Facilities unavailable for station {}: {}", stationId, exception.getReason());
                unavailable.add(MapItem.Type.FACILITY);
            }
        }
        if (wanted.contains(MapItem.Type.BUS_STOP)) {
            try {
                buses.getNearbyStops(stationId, radiusMeters / 1000.0, busLimit).stream()
                        .map(MapItem::busStop).forEach(items::add);
            } catch (ResponseStatusException exception) {
                log.warn("Bus stops unavailable for station {}: {}", stationId, exception.getReason());
                unavailable.add(MapItem.Type.BUS_STOP);
            }
        }
        items.sort(Comparator.comparing(MapItem::distanceMeters, Comparator.nullsLast(Double::compareTo)));
        return new NearbyResponse(MapItem.station(station, 0.0), items, unavailable);
    }
}

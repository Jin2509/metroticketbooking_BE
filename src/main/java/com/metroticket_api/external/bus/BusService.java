package com.metroticket_api.external.bus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.external.GeoDistance;
import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationService;

/**
 * Trạm bus gần ga/toạ độ và chi tiết tuyến.
 *
 * <p>Tâm truy vấn được làm tròn ~100 m (và nới bán kính thêm 150 m) chỉ để dùng chung cache của nhà cung cấp;
 * khoảng cách và bộ lọc bán kính luôn tính lại từ toạ độ chính xác, nên kết quả không bị lệch.
 */
@Service
public class BusService {

    private static final double CACHE_MARGIN_KM = 0.15;

    private final BusProvider busProvider;
    private final StationService stationService;

    public BusService(BusProvider busProvider, StationService stationService) {
        this.busProvider = busProvider;
        this.stationService = stationService;
    }

    @Cacheable(value = "bus-routes")
    public List<BusRouteDto> getRoutes() {
        return busProvider.getRoutes();
    }

    public List<BusStopDto> getNearbyStops(Long stationId, double radiusKm, int limit) {
        Station station = stationService.getById(stationId);
        return getNearbyStops(station.getLatitude(), station.getLongitude(), radiusKm, limit);
    }

    public List<BusStopDto> getNearbyStops(BigDecimal lat, BigDecimal lng, double radiusKm, int limit) {
        double radiusMeters = radiusKm * 1000;
        BigDecimal roundedLat = lat.setScale(3, RoundingMode.HALF_UP);
        BigDecimal roundedLng = lng.setScale(3, RoundingMode.HALF_UP);
        double queryRadiusKm = Math.ceil((radiusKm + CACHE_MARGIN_KM) * 10) / 10;
        return busProvider.getStopsAround(roundedLat, roundedLng, queryRadiusKm).stream()
                .map(stop -> stop.withDistance(GeoDistance.rounded(
                        GeoDistance.meters(lat, lng, stop.latitude(), stop.longitude()))))
                .filter(stop -> stop.distanceMeters() <= radiusMeters)
                .sorted(Comparator.comparing(BusStopDto::distanceMeters))
                .limit(limit > 0 ? limit : 10)
                .toList();
    }

    /** Nhận {@code routeId} của nhà cung cấp hoặc số tuyến hiển thị (ví dụ "19"). */
    public BusRouteDetailDto getRouteDetail(String routeIdOrCode) {
        return busProvider.getRouteDetail(resolveRouteId(routeIdOrCode));
    }

    /** Đổi số tuyến hiển thị (ví dụ "19") hoặc {@code routeId} thành {@code routeId} của nhà cung cấp; 404 nếu không có. */
    public String resolveRouteId(String routeIdOrCode) {
        String value = routeIdOrCode == null ? "" : routeIdOrCode.trim();
        String routeId = getRoutes().stream()
                .filter(route -> value.equals(route.routeId()))
                .findFirst()
                .or(() -> getRoutes().stream()
                        .filter(route -> route.code() != null
                                && route.code().toLowerCase(Locale.ROOT).equals(value.toLowerCase(Locale.ROOT)))
                        .findFirst())
                .map(BusRouteDto::routeId)
                .orElse(null);
        if (routeId == null || routeId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến xe buýt");
        }
        return routeId;
    }
}

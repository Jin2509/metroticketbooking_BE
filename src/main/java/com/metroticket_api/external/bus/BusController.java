package com.metroticket_api.external.bus;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API bus lấy dữ liệu từ hệ thống giao thông bên ngoài. Khi nguồn lỗi trả 502/503, không trả dữ liệu mẫu.
 */
@RestController
@RequestMapping("/api/v1")
public class BusController {

    private final BusService service;

    public BusController(BusService service) {
        this.service = service;
    }

    @GetMapping("/bus/routes")
    public List<BusRouteDto> getRoutes() {
        return service.getRoutes();
    }

    /** Trạm và polyline từng chiều của tuyến, để vẽ tuyến lên bản đồ khi người dùng bấm vào. */
    @GetMapping("/bus/routes/{route}")
    public BusRouteDetailDto getRoute(@PathVariable @Pattern(regexp = "[A-Za-z0-9_-]{1,32}") String route) {
        return service.getRouteDetail(route);
    }

    @GetMapping("/bus/stops/nearby")
    public List<BusStopDto> getNearbyStops(
            @RequestParam @DecimalMin("-90") @DecimalMax("90") BigDecimal lat,
            @RequestParam @DecimalMin("-180") @DecimalMax("180") BigDecimal lng,
            @RequestParam(defaultValue = "1.0") @DecimalMin("0.1") @DecimalMax("5") double radiusKm,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int limit) {
        return service.getNearbyStops(lat, lng, radiusKm, limit);
    }

    @GetMapping("/stations/{stationId}/bus")
    public List<BusStopDto> getNearestBusForStation(
            @PathVariable Long stationId,
            @RequestParam(defaultValue = "1.0") @DecimalMin("0.1") @DecimalMax("5") double radiusKm,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int limit) {
        return service.getNearbyStops(stationId, radiusKm, limit);
    }
}

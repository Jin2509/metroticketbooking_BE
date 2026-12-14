package com.metroticket_api.external.bus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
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

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    private final BusService service;
    private final BusScheduleClient scheduleClient;
    private final BusDepartureService departures;

    public BusController(BusService service, BusScheduleClient scheduleClient, BusDepartureService departures) {
        this.service = service;
        this.scheduleClient = scheduleClient;
        this.departures = departures;
    }

    /**
     * Xe buýt sắp đến các trạm trong 500 m quanh ga: mỗi tuyến/chiều một dòng, kèm tối đa 3 giờ tới trạm dự kiến
     * trong hôm nay và giãn cách. Tuyến đã hết chuyến bị bỏ; chuyến gần nhất lên đầu.
     */
    /** Như {@link #getDepartures} nhưng quanh vị trí người dùng. */
    @GetMapping("/bus/departures")
    public List<BusDepartureDto> getDeparturesNear(
            @RequestParam @DecimalMin("-90") @DecimalMax("90") BigDecimal lat,
            @RequestParam @DecimalMin("-180") @DecimalMax("180") BigDecimal lng) {
        return departures.upcomingAt(lat, lng);
    }

    @GetMapping("/stations/{stationId}/bus/departures")
    public List<BusDepartureDto> getDepartures(@PathVariable Long stationId) {
        return departures.upcoming(stationId);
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

    /**
     * Giờ hoạt động, giãn cách, giá vé và giờ xuất bến từng chuyến (mỗi chiều) của tuyến trong ngày hôm nay
     * (giờ Việt Nam). Nhận {@code routeId} hoặc số tuyến hiển thị.
     */
    @GetMapping("/bus/routes/{route}/schedule")
    public BusScheduleDto getSchedule(@PathVariable @Pattern(regexp = "[A-Za-z0-9_-]{1,32}") String route) {
        String serviceDay = BusDepartureService.serviceDay(LocalDate.now(VN).getDayOfWeek());
        return scheduleClient.getSchedule(service.resolveRouteId(route), serviceDay);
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

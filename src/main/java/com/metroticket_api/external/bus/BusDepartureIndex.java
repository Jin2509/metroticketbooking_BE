package com.metroticket_api.external.bus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;

/**
 * Phần nặng của bảng "xe sắp đến": với mỗi tuyến dừng gần ga, tìm trạm gần ga trong từng chiều và giờ xe dự
 * kiến tới trạm đó cho cả ngày. Cache theo toạ độ + thứ trong tuần; lọc theo giờ hiện tại làm ở {@link BusDepartureService}.
 */
@Component
public class BusDepartureIndex {

    private static final Logger log = LoggerFactory.getLogger(BusDepartureIndex.class);
    static final double RADIUS_KM = 0.5;
    private static final int MAX_ROUTES = 20;

    /** Một tuyến theo một chiều, kèm giờ tới trạm (phút trong ngày) của mọi chuyến. */
    public record Plan(String routeId, String code, String name, String color, boolean outbound, String toward,
            String stopId, String stopName, BigDecimal stopLat, BigDecimal stopLng, Double distanceMeters,
            String headway, List<Integer> arrivals) {
    }

    private final BusService busService;
    private final BusProvider provider;
    private final BusScheduleClient scheduleClient;

    public BusDepartureIndex(BusService busService, BusProvider provider, BusScheduleClient scheduleClient) {
        this.busService = busService;
        this.provider = provider;
        this.scheduleClient = scheduleClient;
    }

    /** Toạ độ nên làm tròn ~100 m (3 chữ số) trước khi gọi để dùng chung cache. */
    @Cacheable(value = "bus-departure-plans",
            key = "#lat.toPlainString() + ':' + #lng.toPlainString() + ':' + #serviceDay")
    public List<Plan> plansAt(BigDecimal lat, BigDecimal lng, String serviceDay) {
        List<BusStopDto> near = busService.getNearbyStops(lat, lng, RADIUS_KM, 30);
        Map<String, BusStopDto> nearById = new LinkedHashMap<>();
        Set<String> codes = new LinkedHashSet<>();
        for (BusStopDto s : near) {
            nearById.put(s.stopId(), s);
            codes.addAll(s.routes());
        }
        if (codes.isEmpty()) {
            return List.of();
        }
        Map<String, String> idByCode = new LinkedHashMap<>();
        for (BusRouteDto r : busService.getRoutes()) {
            if (r.code() != null && r.routeId() != null) {
                idByCode.putIfAbsent(r.code().trim().toUpperCase(), r.routeId());
            }
        }
        return codes.stream().limit(MAX_ROUTES).parallel()
                .map(code -> idByCode.get(code.trim().toUpperCase()))
                .filter(Objects::nonNull)
                .distinct()
                .flatMap(routeId -> plansFor(routeId, serviceDay, nearById).stream())
                .toList();
    }

    private List<Plan> plansFor(String routeId, String serviceDay, Map<String, BusStopDto> nearById) {
        BusRouteDetailDto detail;
        BusScheduleDto schedule;
        try {
            detail = provider.getRouteDetail(routeId);
            schedule = scheduleClient.getSchedule(routeId, serviceDay);
        } catch (RuntimeException ex) {
            log.warn("Bỏ qua tuyến {} khi lập bảng xe sắp đến: {}", routeId, ex.getMessage());
            return List.of();
        }
        List<Plan> plans = new ArrayList<>();
        for (BusScheduleDto.Direction d : schedule.directions()) {
            BusRouteDetailDto.Variant v = detail.variants().stream()
                    .filter(x -> x.outbound() == d.outbound()).findFirst().orElse(null);
            if (v == null || v.stops().size() < 2) {
                continue;
            }
            int last = v.stops().size() - 1;
            Integer idx = null;
            for (int i = 0; i < last; i++) { // trạm cuối: xe kết thúc, không đón khách
                BusStopDto s = nearById.get(v.stops().get(i).stopId());
                if (s != null && (idx == null || s.distanceMeters() < nearById
                        .get(v.stops().get(idx).stopId()).distanceMeters())) {
                    idx = i;
                }
            }
            if (idx == null) {
                continue;
            }
            Integer running = d.runningMinutes() != null ? d.runningMinutes() : schedule.tripMinutes();
            int offset = running == null ? 0 : Math.round(running * (float) idx / last);
            List<Integer> arrivals = d.trips().stream()
                    .map(t -> minutes(t.start()))
                    .filter(Objects::nonNull)
                    .map(m -> m + offset)
                    .sorted(Comparator.naturalOrder())
                    .toList();
            BusStopDto stop = nearById.get(v.stops().get(idx).stopId());
            plans.add(new Plan(routeId, schedule.code(), schedule.name(), schedule.color(), d.outbound(),
                    d.endStop(), stop.stopId(), stop.name(), stop.latitude(), stop.longitude(), stop.distanceMeters(),
                    d.headway() != null ? d.headway() : schedule.headway(), arrivals));
        }
        return plans;
    }

    static Integer minutes(String hhmm) {
        if (hhmm == null || !hhmm.matches("\\d{1,2}:\\d{2}.*")) {
            return null;
        }
        String[] p = hhmm.split(":");
        return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1].substring(0, 2));
    }
}

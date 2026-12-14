package com.metroticket_api.external.bus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Service;

import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationService;

/** Bảng "xe buýt sắp đến" quanh một ga hoặc một toạ độ: các tuyến còn chuyến hôm nay, chuyến gần nhất lên đầu. */
@Service
public class BusDepartureService {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final int TIMES_PER_ROUTE = 3;

    private final BusDepartureIndex index;
    private final StationService stations;
    private final Clock clock;

    public BusDepartureService(BusDepartureIndex index, StationService stations, Clock clock) {
        this.index = index;
        this.stations = stations;
        this.clock = clock;
    }

    /** Quanh một ga metro. */
    public List<BusDepartureDto> upcoming(Long stationId) {
        Station s = stations.getById(stationId);
        return upcomingAt(s.getLatitude(), s.getLongitude());
    }

    /** Quanh một toạ độ (vị trí người dùng), làm tròn ~100 m để dùng chung cache. */
    public List<BusDepartureDto> upcomingAt(BigDecimal lat, BigDecimal lng) {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(VN));
        int nowMin = now.getHour() * 60 + now.getMinute();
        BigDecimal rLat = lat.setScale(3, RoundingMode.HALF_UP);
        BigDecimal rLng = lng.setScale(3, RoundingMode.HALF_UP);
        return index.plansAt(rLat, rLng, serviceDay(now.getDayOfWeek())).stream()
                .map(p -> new BusDepartureDto(p.routeId(), p.code(), p.name(), p.color(), p.outbound(),
                        p.toward(), p.stopId(), p.stopName(), p.stopLat(), p.stopLng(), p.distanceMeters(), p.headway(),
                        p.arrivals().stream().filter(m -> m >= nowMin && m < 24 * 60)
                                .limit(TIMES_PER_ROUTE).map(BusDepartureService::clock).toList()))
                .filter(d -> !d.times().isEmpty())
                .sorted(Comparator.comparing((BusDepartureDto d) -> d.times().get(0)))
                .toList();
    }

    static String serviceDay(DayOfWeek day) {
        return day == DayOfWeek.SUNDAY ? "CN" : "T" + (day.getValue() + 1);
    }

    private static String clock(int minuteOfDay) {
        return String.format("%02d:%02d", minuteOfDay / 60, minuteOfDay % 60);
    }
}

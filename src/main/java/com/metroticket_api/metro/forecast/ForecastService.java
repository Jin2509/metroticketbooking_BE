package com.metroticket_api.metro.forecast;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.metro.common.StationStatus;
import com.metroticket_api.metro.forecast.ForecastDtos.CrowdHour;
import com.metroticket_api.metro.forecast.ForecastDtos.NetworkCrowd;
import com.metroticket_api.metro.forecast.ForecastDtos.PeakWindow;
import com.metroticket_api.metro.forecast.ForecastDtos.StationForecast;
import com.metroticket_api.metro.forecast.ForecastDtos.Traffic;
import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationRepository;

@Service
public class ForecastService {

    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final List<PeakWindow> WEEKDAY_PEAKS = List.of(
            new PeakWindow("07:00", "09:00"), new PeakWindow("17:00", "19:00"));
    private static final List<PeakWindow> WEEKEND_PEAKS = List.of(
            new PeakWindow("10:00", "12:00"), new PeakWindow("16:00", "18:00"));

    private final StationRepository stations;
    private final Clock clock;

    public ForecastService(StationRepository stations, Clock clock) {
        this.stations = stations;
        this.clock = clock;
    }

    public StationForecast stationForecast(long stationId, LocalDate date) {
        Station station = stations.findById(stationId)
                .filter(s -> s.getStatus() == StationStatus.ACTIVE)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy nhà ga"));
        return forecast(station, date);
    }

    public List<NetworkCrowd> networkCrowdNow() {
        LocalDate today = LocalDate.now(clock.withZone(VIETNAM));
        int hour = LocalTime.now(clock.withZone(VIETNAM)).getHour();
        return stations.findByStatus(StationStatus.ACTIVE).stream()
                .map(station -> new NetworkCrowd(station.getId().toString(), crowdLevel(today, hour, station)))
                .toList();
    }

    private StationForecast forecast(Station station, LocalDate date) {
        List<CrowdHour> crowd = new ArrayList<>();
        for (int hour = 5; hour <= 23; hour++) {
            crowd.add(new CrowdHour(hour, crowdLevel(date, hour, station)));
        }
        return new StationForecast(station.getId().toString(), "RULE", crowd,
                new Traffic(roadLevel(date, LocalTime.now(clock.withZone(VIETNAM)).getHour())),
                peakWindows(date));
    }

    private static String crowdLevel(LocalDate date, int hour, Station station) {
        if (isPeak(date, hour)) {
            return "HIGH";
        }
        if (isShoulder(date, hour) || Boolean.TRUE.equals(station.getIsInterchange()) && hour >= 10 && hour < 16) {
            return "MEDIUM";
        }
        return "LOW";
    }

    private static String roadLevel(LocalDate date, int hour) {
        if (isPeak(date, hour)) {
            return "HIGH";
        }
        return isShoulder(date, hour) ? "MEDIUM" : "LOW";
    }

    private static boolean isPeak(LocalDate date, int hour) {
        if (isWeekend(date)) {
            return hour >= 10 && hour < 12 || hour >= 16 && hour < 18;
        }
        return hour >= 7 && hour < 9 || hour >= 17 && hour < 19;
    }

    private static boolean isShoulder(LocalDate date, int hour) {
        if (isWeekend(date)) {
            return hour == 9 || hour == 12 || hour == 15 || hour == 18;
        }
        return hour == 6 || hour == 9 || hour == 16 || hour == 19 || hour >= 11 && hour < 14;
    }

    private static boolean isWeekend(LocalDate date) {
        return date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    private static List<PeakWindow> peakWindows(LocalDate date) {
        return (isWeekend(date) ? WEEKEND_PEAKS : WEEKDAY_PEAKS).stream()
                .map(window -> new PeakWindow(
                        LocalTime.parse(window.from()).format(TIME),
                        LocalTime.parse(window.to()).format(TIME)))
                .toList();
    }
}

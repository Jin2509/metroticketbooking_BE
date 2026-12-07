package com.metroticket_api.metro.forecast;

import java.util.List;

public final class ForecastDtos {

    private ForecastDtos() {
    }

    public record StationForecast(String stationId, String source, List<CrowdHour> crowd,
            Traffic roadTraffic, List<PeakWindow> peakWindows) {
    }

    public record NetworkCrowd(String stationId, String level) {
    }

    public record CrowdHour(int hour, String level) {
    }

    public record Traffic(String level) {
    }

    public record PeakWindow(String from, String to) {
    }
}

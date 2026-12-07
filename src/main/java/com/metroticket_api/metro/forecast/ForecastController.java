package com.metroticket_api.metro.forecast;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.metroticket_api.metro.forecast.ForecastDtos.NetworkCrowd;
import com.metroticket_api.metro.forecast.ForecastDtos.StationForecast;

@RestController
@RequestMapping("/api/v1/stations")
public class ForecastController {

    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    private final ForecastService service;

    public ForecastController(ForecastService service) {
        this.service = service;
    }

    @GetMapping("/{stationId}/forecast")
    public StationForecast stationForecast(
            @PathVariable long stationId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return service.stationForecast(stationId, date == null ? LocalDate.now(VIETNAM) : date);
    }

    @GetMapping("/forecast/now")
    public List<NetworkCrowd> networkCrowdNow() {
        return service.networkCrowdNow();
    }
}

package com.metroticket_api.external.facility;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.security.CurrentUser;
import com.metroticket_api.external.facility.GeoapifyGeocodingClient.PlaceCandidate;

/** Tìm địa điểm theo tên cho ô "Bạn muốn đi đâu?". Khoá Geoapify nằm ở server, app không giữ. */
@RestController
@RequestMapping("/api/v1/places")
public class PlaceController {

    private final GeoapifyGeocodingClient geocoding;
    private final PlaceSearchLimiter limiter;

    public PlaceController(GeoapifyGeocodingClient geocoding, PlaceSearchLimiter limiter) {
        this.limiter = limiter;
        this.geocoding = geocoding;
    }

    @GetMapping
    public List<PlaceCandidate> search(@RequestParam("q") String query) {
        String text = query.trim();
        if (text.length() < 3 || text.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Từ khoá cần từ 3 đến 100 ký tự");
        }
        limiter.acquire(CurrentUser.id());
        return geocoding.search(text);
    }
}

package com.metroticket_api.external.facility;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import com.metroticket_api.external.GeoDistance;
import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationService;

/**
 * Tiện ích quanh ga: một lần gọi Geoapify cho mỗi yêu cầu, sắp xếp theo khoảng cách thật tới ga.
 *
 * <p>Mỗi tiện ích giữ {@code place_id} của Geoapify làm id, nên cùng một địa điểm có cùng id dù xem ở
 * "Tất cả" hay ở một danh mục; frontend dùng id/key đó để highlight đúng marker.
 */
@Service
public class FacilityService {

    static final int MAX_RESULTS = 10;
    /** Lấy dư để còn đủ địa điểm cho từng danh mục khi chia đều ở chế độ "Tất cả". */
    static final int ALL_CATEGORY_FETCH_LIMIT = 60;
    static final int CATEGORY_FETCH_LIMIT = 30;
    private static final String SOURCE = "GEOAPIFY";

    private final FacilityProvider facilityProvider;
    private final StationService stationService;

    public FacilityService(FacilityProvider facilityProvider, StationService stationService) {
        this.facilityProvider = facilityProvider;
        this.stationService = stationService;
    }

    @Cacheable(value = "facility-nearby",
            key = "'v4:station:' + #stationId + ':category:' + (#category != null ? #category.name() : 'ALL') + ':radius:' + #radiusMeters")
    public List<FacilityDto> getNearbyFacilities(Long stationId, FacilityCategory category, int radiusMeters) {
        Station station = stationService.getById(stationId);
        BigDecimal latitude = station.getLatitude();
        BigDecimal longitude = station.getLongitude();
        List<FacilityFeature> features = facilityProvider.getNearbyFacilities(latitude, longitude, radiusMeters,
                category, category == null ? ALL_CATEGORY_FETCH_LIMIT : CATEGORY_FETCH_LIMIT);

        List<FacilityDto> nearby = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (FacilityFeature feature : features) {
            if (feature.placeId() == null || !seen.add(feature.placeId())) {
                continue;
            }
            FacilityCategory mapped = category != null && category.matches(feature.categories())
                    ? category
                    : FacilityCategory.classify(feature.categories());
            if (category != null && mapped != category) {
                continue;
            }
            double distance = GeoDistance.meters(latitude, longitude, feature.latitude(), feature.longitude());
            if (distance > radiusMeters) {
                continue;
            }
            nearby.add(new FacilityDto(
                    feature.placeId(),
                    FacilityDto.keyOf(feature.placeId()),
                    feature.name(),
                    mapped,
                    feature.mostSpecificCategory(),
                    feature.latitude(),
                    feature.longitude(),
                    GeoDistance.rounded(distance),
                    feature.address(),
                    SOURCE));
        }
        nearby.sort(Comparator.comparing(FacilityDto::distanceMeters));
        return category == null ? selectRoundRobin(nearby) : nearby.stream().limit(MAX_RESULTS).toList();
    }

    /** Chia đều giữa các danh mục (mỗi vòng lấy điểm gần nhất còn lại của từng danh mục), rồi xếp theo khoảng cách. */
    private static List<FacilityDto> selectRoundRobin(List<FacilityDto> sortedByDistance) {
        EnumMap<FacilityCategory, List<FacilityDto>> byCategory = new EnumMap<>(FacilityCategory.class);
        for (FacilityDto facility : sortedByDistance) {
            byCategory.computeIfAbsent(facility.category(), ignored -> new ArrayList<>()).add(facility);
        }
        List<FacilityDto> result = new ArrayList<>(MAX_RESULTS);
        for (int round = 0; result.size() < MAX_RESULTS; round++) {
            boolean added = false;
            for (List<FacilityDto> categoryResults : byCategory.values()) {
                if (round < categoryResults.size() && result.size() < MAX_RESULTS) {
                    result.add(categoryResults.get(round));
                    added = true;
                }
            }
            if (!added) {
                break;
            }
        }
        result.sort(Comparator.comparing(FacilityDto::distanceMeters));
        return List.copyOf(result);
    }
}

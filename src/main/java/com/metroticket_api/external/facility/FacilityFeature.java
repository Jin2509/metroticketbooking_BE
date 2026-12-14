package com.metroticket_api.external.facility;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Normalized place properties returned by Geoapify.
 */
public record FacilityFeature(
        String placeId,
        String name,
        BigDecimal latitude,
        BigDecimal longitude,
        List<String> categories,
        String address) {

    public static FacilityFeature fromGeoJson(Map<?, ?> feature) {
        Map<?, ?> properties = feature.get("properties") instanceof Map<?, ?> values ? values : Map.of();
        List<String> categories = new ArrayList<>();
        if (properties.get("categories") instanceof List<?> values) {
            for (Object value : values) {
                if (value != null) {
                    categories.add(value.toString());
                }
            }
        }
        BigDecimal latitude = asBigDecimal(properties.get("lat"));
        BigDecimal longitude = asBigDecimal(properties.get("lon"));
        String placeId = asString(properties.get("place_id"));
        if ((placeId == null || placeId.isBlank()) && latitude != null && longitude != null) {
            // Dự phòng ổn định theo toạ độ khi Geoapify không trả place_id.
            placeId = "@" + latitude.stripTrailingZeros().toPlainString() + ","
                    + longitude.stripTrailingZeros().toPlainString();
        }

        return new FacilityFeature(
                placeId,
                asString(properties.get("name")),
                latitude,
                longitude,
                List.copyOf(categories),
                firstNonBlank(properties.get("formatted"), properties.get("address_line2")));
    }

    /** Category chi tiết nhất (nhiều dấu chấm nhất), dùng chọn icon. */
    public String mostSpecificCategory() {
        return categories.stream()
                .max((a, b) -> Long.compare(a.chars().filter(c -> c == '.').count(),
                        b.chars().filter(c -> c == '.').count()))
                .orElse(null);
    }

    private static String firstNonBlank(Object first, Object second) {
        String value = asString(first);
        return value == null || value.isBlank() ? asString(second) : value;
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString().trim();
    }

    private static BigDecimal asBigDecimal(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException exception) {
            return null;
        }
    }
}

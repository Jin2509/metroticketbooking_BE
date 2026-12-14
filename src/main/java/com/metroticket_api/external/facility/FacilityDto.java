package com.metroticket_api.external.facility;

import java.math.BigDecimal;

/**
 * Tiện ích quanh ga.
 *
 * <p>{@code id} là {@code place_id} của Geoapify: ổn định giữa các lần gọi và giữa các bộ lọc danh mục, nên
 * frontend tìm marker theo {@code id}/{@code key} luôn trúng. {@code latitude/longitude} là WGS84 của chính
 * địa điểm; frontend đặt marker/flyTo bằng hai trường này, không geocode lại theo tên.
 * {@code subCategory} là category Geoapify chi tiết nhất (ví dụ {@code catering.cafe}) để chọn icon.
 */
public record FacilityDto(
        String id,
        String key,
        String name,
        FacilityCategory category,
        String subCategory,
        BigDecimal latitude,
        BigDecimal longitude,
        Double distanceMeters,
        String address,
        String source) {

    static String keyOf(String id) {
        return "FACILITY:" + id;
    }
}

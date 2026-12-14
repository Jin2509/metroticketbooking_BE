package com.metroticket_api.external.facility;

import java.math.BigDecimal;
import java.util.List;

public interface FacilityProvider {
    /**
     * Các tiện ích quanh toạ độ trong bán kính, ưu tiên điểm gần tâm. {@code category == null} nghĩa là mọi
     * nhóm, gộp trong một lần gọi Geoapify.
     */
    List<FacilityFeature> getNearbyFacilities(
            BigDecimal lat, BigDecimal lng, int radiusMeters, FacilityCategory category, int limit);
}

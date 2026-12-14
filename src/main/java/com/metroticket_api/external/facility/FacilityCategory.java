package com.metroticket_api.external.facility;

import java.util.List;

/**
 * Phân loại tiện ích xung quanh ga Metro, kèm các nhóm Geoapify tương ứng.
 *
 * <p>Cùng một danh sách prefix vừa dùng để truy vấn Geoapify vừa dùng để phân loại kết quả, nên một địa điểm
 * truy vấn theo nhóm nào thì không bị loại vì "thuộc nhóm khác". Khi một địa điểm thuộc nhiều nhóm (chế độ
 * "Tất cả"), {@link #CLASSIFY_PRIORITY} quyết định nhóm hiển thị.
 */
public enum FacilityCategory {
    FOOD(List.of("catering")),
    HEALTH(List.of("healthcare")),
    EDUCATION(List.of("education")),
    SHOP(List.of("commercial")),
    PARK(List.of("leisure")),
    BANK(List.of("service.financial", "office.financial")),
    TRANSPORT(List.of("public_transport", "parking", "rental")),
    ENTERTAINMENT(List.of("entertainment", "tourism", "accommodation")),
    OTHER(List.of("activity", "heritage", "religion", "office"));

    /** Nhóm cụ thể đứng trước nhóm rộng: siêu thị có cả "commercial" lẫn "catering" vẫn là ăn uống. */
    private static final List<FacilityCategory> CLASSIFY_PRIORITY =
            List.of(FOOD, HEALTH, EDUCATION, BANK, TRANSPORT, SHOP, PARK, ENTERTAINMENT);

    private final List<String> geoapifyCategories;

    FacilityCategory(List<String> geoapifyCategories) {
        this.geoapifyCategories = geoapifyCategories;
    }

    public List<String> geoapifyCategories() {
        return geoapifyCategories;
    }

    /** Địa điểm có thuộc nhóm này không, theo danh sách category Geoapify của nó. */
    public boolean matches(List<String> categories) {
        return categories != null && categories.stream().anyMatch(value -> geoapifyCategories.stream()
                .anyMatch(prefix -> value.equals(prefix) || value.startsWith(prefix + ".")));
    }

    /** Nhóm ưu tiên cao nhất mà địa điểm thuộc về; {@link #OTHER} nếu không khớp nhóm nào. */
    public static FacilityCategory classify(List<String> categories) {
        for (FacilityCategory category : CLASSIFY_PRIORITY) {
            if (category.matches(categories)) {
                return category;
            }
        }
        return OTHER;
    }
}

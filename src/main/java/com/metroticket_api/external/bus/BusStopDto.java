package com.metroticket_api.external.bus;

import java.math.BigDecimal;
import java.util.List;

/**
 * Trạm dừng xe buýt. {@code key} ổn định giữa các lần gọi ({@code BUS_STOP:<stopId>}) để frontend tìm đúng marker;
 * {@code latitude/longitude} là WGS84, frontend dùng trực tiếp để đặt marker và flyTo.
 * {@code routeCode} giữ dạng chuỗi "8,19" để tương thích; {@code routes} là danh sách đã tách.
 * {@code arrivalMinutes} chỉ có khi nhà cung cấp trả về giờ xe đến thật, không bao giờ tự đặt.
 */
public record BusStopDto(
        String key,
        String stopId,
        String name,
        BigDecimal latitude,
        BigDecimal longitude,
        Double distanceMeters,
        String routeCode,
        String routeName,
        List<String> routes,
        Integer arrivalMinutes) {

    public BusStopDto {
        routes = routes == null ? List.of() : List.copyOf(routes);
    }

    static String keyOf(String stopId) {
        return "BUS_STOP:" + stopId;
    }

    BusStopDto withDistance(Double meters) {
        return new BusStopDto(key, stopId, name, latitude, longitude, meters, routeCode, routeName, routes,
                arrivalMinutes);
    }
}

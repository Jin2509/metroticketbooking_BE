package com.metroticket_api.external.bus;

import java.util.List;

/**
 * Thông tin vận hành và lịch chạy của một tuyến bus (nguồn EBMS): giờ hoạt động, giãn cách, giá vé và giờ
 * xuất bến từng chuyến theo mỗi chiều. Lịch là lịch áp dụng cho {@code serviceDay} (T2…CN, giờ Việt Nam);
 * không phải vị trí xe thời gian thực.
 *
 * @param distanceKm  độ dài tuyến (km), null nếu nguồn không có
 * @param tripMinutes thời gian một chuyến (phút)
 * @param tripsPerDay tổng số chuyến trong ngày của cả hai chiều
 * @param fares       từng dòng giá vé, ví dụ "Vé lượt: 7,000 VNĐ"
 */
public record BusScheduleDto(
        String routeId,
        String code,
        String name,
        String color,
        String type,
        Double distanceKm,
        String operator,
        String operationTime,
        String headway,
        Integer tripMinutes,
        Integer tripsPerDay,
        Integer seats,
        List<String> fares,
        String serviceDay,
        List<Direction> directions) {

    public BusScheduleDto {
        fares = fares == null ? List.of() : List.copyOf(fares);
        directions = directions == null ? List.of() : List.copyOf(directions);
    }

    /**
     * Một chiều chạy (lượt đi / lượt về).
     *
     * @param applyDates ngày áp dụng của lịch này, ví dụ "T2, T3, T4, T5, T6"
     * @param path       lộ trình dạng chữ "Đường A - Đường B - …"
     */
    public record Direction(
            String variantId,
            boolean outbound,
            String startStop,
            String endStop,
            String operationTime,
            String headway,
            Integer runningMinutes,
            String applyDates,
            String path,
            List<Trip> trips) {

        public Direction {
            trips = trips == null ? List.of() : List.copyOf(trips);
        }
    }

    /** Giờ xuất bến và giờ đến bến cuối dự kiến, dạng "HH:mm". */
    public record Trip(String start, String end) {
    }
}

package com.metroticket_api.external.bus;

import java.util.List;

/**
 * Chi tiết một tuyến bus để vẽ lên bản đồ: mỗi chiều (lượt đi/lượt về) có danh sách trạm theo thứ tự
 * và polyline đường đi. Toạ độ polyline ghi rõ {@code lat}/{@code lng} để frontend không đảo nhầm thứ tự.
 */
public record BusRouteDetailDto(
        String routeId,
        String code,
        String name,
        List<Variant> variants) {

    public record Variant(
            String variantId,
            String name,
            boolean outbound,
            List<BusStopDto> stops,
            List<LatLng> path) {
    }

    public record LatLng(double lat, double lng) {
    }
}

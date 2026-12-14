package com.metroticket_api.external.bus;

/**
 * Tuyến xe buýt. {@code routeId} là mã nội bộ của nhà cung cấp, dùng cho {@code GET /bus/routes/{routeId}}
 * để lấy trạm và đường đi vẽ lên bản đồ; {@code code} là số tuyến hiển thị cho người dùng (ví dụ "19").
 */
public record BusRouteDto(
        String code,
        String name,
        String description,
        String routeId) {
}

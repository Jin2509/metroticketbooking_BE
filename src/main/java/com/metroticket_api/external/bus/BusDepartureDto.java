package com.metroticket_api.external.bus;

import java.math.BigDecimal;
import java.util.List;

/**
 * Một tuyến (theo một chiều) sắp đến trạm gần ga metro.
 *
 * @param outbound       chiều đi ({@code true}) hay chiều về, để app chọn đúng đường vẽ
 * @param toward         bến cuối của chiều này
 * @param stopId         mã trạm đón (khớp {@code stopId} trong {@code /bus/routes/{route}})
 * @param stopName       trạm buýt gần ga mà xe dừng
 * @param stopLat        vĩ độ trạm đón (WGS84)
 * @param stopLng        kinh độ trạm đón (WGS84)
 * @param distanceMeters khoảng cách từ ga tới trạm
 * @param headway        giãn cách giữa các chuyến, phút (ví dụ "8 - 20")
 * @param times          giờ xe dự kiến tới trạm trong hôm nay, tăng dần ("HH:mm", tối đa 3). Ước tính từ giờ
 *                       xuất bến theo biểu đồ chạy xe cộng thời gian chạy tới trạm, không phải GPS.
 */
public record BusDepartureDto(
        String routeId,
        String code,
        String name,
        String color,
        boolean outbound,
        String toward,
        String stopId,
        String stopName,
        BigDecimal stopLat,
        BigDecimal stopLng,
        Double distanceMeters,
        String headway,
        List<String> times) {

    public BusDepartureDto {
        times = times == null ? List.of() : List.copyOf(times);
    }
}

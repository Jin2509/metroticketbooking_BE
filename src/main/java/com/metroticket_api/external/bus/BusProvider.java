package com.metroticket_api.external.bus;

import java.math.BigDecimal;
import java.util.List;

/**
 * Nguồn dữ liệu xe buýt. Khi nguồn chưa cấu hình hoặc lỗi, triển khai phải ném
 * {@link org.springframework.web.server.ResponseStatusException} (503/502) thay vì trả dữ liệu mẫu:
 * dữ liệu giả sẽ bị hiển thị sai vị trí trên bản đồ và bị chatbot nói lại như thật.
 */
public interface BusProvider {

    /** Danh sách tuyến bus. */
    List<BusRouteDto> getRoutes();

    /**
     * Các trạm trong khung bao quanh tâm với bán kính {@code radiusKm}. Chưa lọc theo bán kính tròn và chưa
     * tính khoảng cách: {@link BusService} làm việc đó từ toạ độ chính xác của người gọi.
     */
    List<BusStopDto> getStopsAround(BigDecimal lat, BigDecimal lng, double radiusKm);

    /** Trạm và đường đi của từng chiều trong một tuyến. */
    BusRouteDetailDto getRouteDetail(String routeId);
}

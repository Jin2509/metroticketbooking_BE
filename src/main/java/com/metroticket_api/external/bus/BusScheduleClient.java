package com.metroticket_api.external.bus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Đọc thông tin tuyến, lịch chạy và giờ từng chuyến từ API EBMS (buyttphcm):
 * {@code getroutebyid}, {@code gettimetablebyroute}, {@code gettripsbytimetable}.
 * Lỗi nguồn thì ném 502/503, không trả dữ liệu mẫu (giống {@link BusApiClient}).
 */
@Component
public class BusScheduleClient {

    private static final Logger log = LoggerFactory.getLogger(BusScheduleClient.class);

    private final RestTemplate restTemplate;
    private final String baseUrl;

    public BusScheduleClient(RestTemplate restTemplate,
            @Value("${app.external.bus.base-url:}") String baseUrl) {
        this.restTemplate = restTemplate;
        String url = baseUrl == null ? "" : baseUrl.trim();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /**
     * Lịch của tuyến cho một ngày trong tuần.
     *
     * @param routeId    mã tuyến của nhà cung cấp (đã chuẩn hoá, chỉ gồm chữ/số)
     * @param serviceDay "T2" … "T7" hoặc "CN": chọn bảng giờ áp dụng cho ngày đó
     */
    @Cacheable(value = "bus-schedule", key = "#routeId + ':' + #serviceDay")
    public BusScheduleDto getSchedule(String routeId, String serviceDay) {
        if (baseUrl.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Nguồn dữ liệu xe buýt chưa được cấu hình");
        }
        if (routeId == null || !routeId.matches("[A-Za-z0-9_-]{1,32}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mã tuyến không hợp lệ");
        }
        Map<String, Object> info = asMap(call("getRouteById",
                () -> restTemplate.getForObject(baseUrl + "/businfo/getroutebyid/" + routeId, Object.class)));
        if (info.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến xe buýt");
        }
        List<Map<String, Object>> tables = asList(call("getTimetables",
                () -> restTemplate.getForObject(baseUrl + "/businfo/gettimetablebyroute/" + routeId, Object.class)));

        // Mỗi chiều (RouteVarId) có thể có nhiều bảng giờ (ngày thường / cuối tuần, cũ / mới).
        Map<String, List<Map<String, Object>>> byVariant = new LinkedHashMap<>();
        for (Map<String, Object> t : tables) {
            String variant = text(t, "RouteVarId");
            if (variant != null) {
                byVariant.computeIfAbsent(variant, k -> new ArrayList<>()).add(t);
            }
        }
        List<BusScheduleDto.Direction> directions = new ArrayList<>();
        int index = 0;
        for (Map.Entry<String, List<Map<String, Object>>> e : byVariant.entrySet()) {
            Map<String, Object> table = pickTable(e.getValue(), serviceDay);
            String tableId = text(table, "TimeTableId");
            List<BusScheduleDto.Trip> trips = tableId == null || !tableId.matches("\\d{1,10}") ? List.of()
                    : asList(call("getTrips", () -> restTemplate.getForObject(
                            baseUrl + "/businfo/gettripsbytimetable/" + routeId + "/" + tableId, Object.class)))
                            .stream()
                            .map(r -> new BusScheduleDto.Trip(text(r, "StartTime"), text(r, "EndTime")))
                            .filter(t -> t.start() != null)
                            .sorted((a, b) -> a.start().compareTo(b.start()))
                            .toList();
            // EBMS trả lượt đi (RouteVarId lẻ, đứng trước) rồi lượt về.
            boolean outbound = index++ == 0;
            directions.add(new BusScheduleDto.Direction(
                    e.getKey(),
                    outbound,
                    clean(text(table, "StartStop")),
                    clean(text(table, "EndStop")),
                    text(table, "OperationTime"),
                    text(table, "Headway"),
                    integer(text(table, "RunningTime")),
                    text(table, "ApplyDates"),
                    clean(text(info, outbound ? "OutBoundDescription" : "InBoundDescription")),
                    trips));
        }
        Double distance = number(text(info, "Distance"));
        return new BusScheduleDto(
                routeId,
                text(info, "RouteNo"),
                clean(text(info, "RouteName")),
                text(info, "Color"),
                text(info, "Type"),
                distance == null ? null : Math.round(distance / 100.0) / 10.0,
                firstLine(text(info, "Orgs")),
                text(info, "OperationTime"),
                text(info, "Headway"),
                integer(text(info, "TimeOfTrip")),
                integer(text(info, "TotalTrip")),
                integer(text(info, "NumOfSeats")),
                lines(text(info, "Tickets")),
                serviceDay,
                directions);
    }

    /** Ưu tiên bảng áp dụng cho ngày đó và đang hiệu lực; không có thì bảng đang hiệu lực, rồi bảng đầu tiên. */
    static Map<String, Object> pickTable(List<Map<String, Object>> tables, String serviceDay) {
        return tables.stream()
                .filter(t -> appliesOn(t, serviceDay))
                .sorted((a, b) -> Boolean.compare(isCurrent(b), isCurrent(a)))
                .findFirst()
                .or(() -> tables.stream().filter(BusScheduleClient::isCurrent).findFirst())
                .orElse(tables.get(0));
    }

    private static boolean appliesOn(Map<String, Object> table, String serviceDay) {
        String days = text(table, "ApplyDates");
        return days != null && Arrays.stream(days.split(",")).map(String::trim).anyMatch(serviceDay::equalsIgnoreCase);
    }

    private static boolean isCurrent(Map<String, Object> table) {
        return Boolean.parseBoolean(text(table, "IsCurrent"));
    }

    private <T> T call(String action, Supplier<T> supplier) {
        try {
            return supplier.get();
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Bus schedule call failed for {}: {}", action, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Dữ liệu xe buýt tạm thời không truy xuất được", ex);
        }
    }

    private static Map<String, Object> asMap(Object payload) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (payload instanceof Map<?, ?> map) {
            map.forEach((k, v) -> row.put(String.valueOf(k), v));
        }
        return row;
    }

    private static List<Map<String, Object>> asList(Object payload) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (payload instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?>) {
                    rows.add(asMap(item));
                }
            }
        }
        return rows;
    }

    private static String text(Map<String, Object> row, String key) {
        Object v = row.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    /** Bỏ ký tự rác "¿" mà EBMS hay gắn cuối chuỗi. */
    static String clean(String s) {
        if (s == null) {
            return null;
        }
        String out = s.replace("¿", "").trim();
        return out.isEmpty() ? null : out;
    }

    /** "<br/>&nbsp&nbsp- Vé lượt: 7,000 VNĐ<br/>…" → ["Vé lượt: 7,000 VNĐ", …]. */
    static List<String> lines(String html) {
        if (html == null) {
            return List.of();
        }
        return Arrays.stream(html.split("(?i)<br\\s*/?>"))
                .map(l -> l.replaceAll("(?i)&nbsp;?", " ").replaceAll("<[^>]+>", ""))
                .map(l -> l.replaceFirst("^\\s*[-•]\\s*", "").trim())
                .map(BusScheduleClient::clean)
                .filter(Objects::nonNull)
                .toList();
    }

    private static String firstLine(String html) {
        List<String> all = lines(html);
        return all.isEmpty() ? null : all.get(0);
    }

    private static Integer integer(String s) {
        if (s == null) {
            return null;
        }
        String digits = s.replaceAll("^\\D*(\\d+).*$", "$1");
        try {
            return Integer.valueOf(digits);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Double number(String s) {
        try {
            return s == null ? null : Double.valueOf(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}

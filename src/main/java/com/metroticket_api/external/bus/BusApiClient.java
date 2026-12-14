package com.metroticket_api.external.bus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 * Client gọi API bus EBMS (buyttphcm). Không có dữ liệu mẫu: khi chưa cấu hình hoặc gọi lỗi thì ném 503/502,
 * để bản đồ không hiện trạm giả và kết quả lỗi không bị cache.
 */
@Component
public class BusApiClient implements BusProvider {

    private static final Logger log = LoggerFactory.getLogger(BusApiClient.class);
    private static final int MAX_RETRIES = 1;
    private static final double KM_PER_DEGREE = 111.32;

    private final RestTemplate restTemplate;
    private final String baseUrl;
    private final String routesPath;
    private final String nearbyStopsPath;
    private final String routeVariantsPath;
    private final String variantStopsPath;
    private final String variantPathsPath;

    public BusApiClient(RestTemplate restTemplate,
            @Value("${app.external.bus.base-url:}") String baseUrl,
            @Value("${app.external.bus.routes-path:/businfo/getallroute}") String routesPath,
            @Value("${app.external.bus.nearby-stops-path:/businfo/getstopsinbounds}") String nearbyStopsPath,
            @Value("${app.external.bus.route-variants-path:/businfo/getvarsbyroute}") String routeVariantsPath,
            @Value("${app.external.bus.variant-stops-path:/businfo/getstopsbyvar}") String variantStopsPath,
            @Value("${app.external.bus.variant-paths-path:/businfo/getpathsbyvar}") String variantPathsPath) {
        this.restTemplate = restTemplate;
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.routesPath = normalizePath(routesPath);
        this.nearbyStopsPath = normalizePath(nearbyStopsPath);
        this.routeVariantsPath = normalizePath(routeVariantsPath);
        this.variantStopsPath = normalizePath(variantStopsPath);
        this.variantPathsPath = normalizePath(variantPathsPath);
    }

    @Override
    public List<BusRouteDto> getRoutes() {
        requireConfigured();
        return executeWithRetry("getRoutes", () -> parseRoutes(
                restTemplate.getForObject(baseUrl + routesPath, Object.class)));
    }

    @Override
    @Cacheable(value = "bus-nearby",
            key = "'bounds:' + #lat.stripTrailingZeros().toPlainString() + ':' + #lng.stripTrailingZeros().toPlainString() + ':' + #radiusKm")
    public List<BusStopDto> getStopsAround(BigDecimal lat, BigDecimal lng, double radiusKm) {
        requireConfigured();
        double latDelta = radiusKm / KM_PER_DEGREE;
        // Một độ kinh tuyến ngắn lại theo cos(vĩ độ); không bù thì khung bao bị hẹp theo chiều đông-tây.
        double lngDelta = radiusKm / (KM_PER_DEGREE * Math.max(0.01, Math.cos(Math.toRadians(lat.doubleValue()))));
        String url = baseUrl + nearbyStopsPath
                + "/" + formatCoordinate(lng.doubleValue() - lngDelta)
                + "/" + formatCoordinate(lat.doubleValue() - latDelta)
                + "/" + formatCoordinate(lng.doubleValue() + lngDelta)
                + "/" + formatCoordinate(lat.doubleValue() + latDelta);
        return executeWithRetry("getStopsAround", () -> parseStops(restTemplate.getForObject(url, Object.class)));
    }

    @Override
    @Cacheable(value = "bus-route-detail", key = "#routeId")
    public BusRouteDetailDto getRouteDetail(String routeId) {
        requireConfigured();
        String encodedRoute = encodeSegment(routeId);
        List<Map<String, Object>> variantRows = executeWithRetry("getRouteVariants", () -> extractList(
                restTemplate.getForObject(baseUrl + routeVariantsPath + "/" + encodedRoute, Object.class)));
        if (variantRows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến xe buýt");
        }
        String code = firstNonBlank(variantRows.get(0), "RouteNo", "routeNo", "code");
        String name = firstNonBlank(variantRows.get(0), "RouteName", "routeName");
        List<BusRouteDetailDto.Variant> variants = new ArrayList<>();
        for (Map<String, Object> row : variantRows) {
            String variantId = firstNonBlank(row, "RouteVarId", "routeVarId", "variantId", "id");
            if (variantId == null) {
                continue;
            }
            String encodedVariant = encodeSegment(variantId);
            List<BusStopDto> stops = executeWithRetry("getVariantStops", () -> parseStops(restTemplate.getForObject(
                    baseUrl + variantStopsPath + "/" + encodedRoute + "/" + encodedVariant, Object.class)));
            List<BusRouteDetailDto.LatLng> path = executeWithRetry("getVariantPath", () -> parsePath(
                    restTemplate.getForObject(
                            baseUrl + variantPathsPath + "/" + encodedRoute + "/" + encodedVariant, Object.class)));
            String variantName = firstNonBlank(row, "RouteVarName", "routeVarName", "RouteVarShortName", "name");
            variants.add(new BusRouteDetailDto.Variant(variantId, variantName == null ? "" : variantName,
                    Boolean.parseBoolean(firstNonBlank(row, "Outbound", "outbound")), stops, path));
        }
        // Lượt đi trước, lượt về sau để frontend mặc định vẽ chiều đi.
        variants.sort((a, b) -> Boolean.compare(b.outbound(), a.outbound()));
        return new BusRouteDetailDto(routeId, code == null ? routeId : code, name == null ? "" : name,
                List.copyOf(variants));
    }

    private List<BusRouteDto> parseRoutes(Object payload) {
        List<BusRouteDto> routes = new ArrayList<>();
        for (Map<String, Object> row : extractList(payload)) {
            String code = firstNonBlank(row, "RouteNo", "routeNo", "routeShortName", "shortName", "code");
            String name = firstNonBlank(row, "RouteName", "routeName", "route_name", "name", "title");
            String routeId = firstNonBlank(row, "RouteId", "routeId", "route_id", "id");
            String description = firstNonBlank(row, "description", "routeDescription", "note");
            if (code == null && name == null) {
                continue;
            }
            routes.add(new BusRouteDto(
                    code == null ? routeId : code,
                    name == null ? code : name,
                    description == null ? "" : description,
                    routeId));
        }
        return routes;
    }

    private List<BusStopDto> parseStops(Object payload) {
        List<BusStopDto> stops = new ArrayList<>();
        for (Map<String, Object> row : extractList(payload)) {
            BigDecimal stopLat = asBigDecimal(firstNonBlank(row, "Lat", "lat", "latitude", "Latitude"));
            BigDecimal stopLng = asBigDecimal(firstNonBlank(row, "Lng", "lng", "longitude", "Longitude"));
            if (stopLat == null || stopLng == null) {
                continue;
            }
            String name = firstNonBlank(row, "Name", "stopName", "stop_name", "name");
            String stopId = firstNonBlank(row, "StopId", "stopId", "stop_id", "Code", "stopCode", "id");
            if (stopId == null) {
                // Id dựa trên toạ độ: ổn định giữa các lần gọi, khác với đánh số theo thứ tự.
                stopId = "@" + stopLat.stripTrailingZeros().toPlainString() + ","
                        + stopLng.stripTrailingZeros().toPlainString();
            }
            List<String> routes = splitRoutes(firstNonBlank(row, "Routes", "routes", "routeNo", "RouteNo"));
            // Không lấy "name" làm tên tuyến: đó là tên trạm.
            String routeName = firstNonBlank(row, "RouteName", "routeName", "route_name");
            stops.add(new BusStopDto(
                    BusStopDto.keyOf(stopId),
                    stopId,
                    name == null ? "Trạm xe buýt" : name,
                    stopLat,
                    stopLng,
                    null,
                    String.join(",", routes),
                    routeName == null ? "" : routeName,
                    routes,
                    null));
        }
        return stops;
    }

    private static List<BusRouteDetailDto.LatLng> parsePath(Object payload) {
        List<BusRouteDetailDto.LatLng> path = new ArrayList<>();
        if (payload instanceof Map<?, ?> map && map.get("lat") instanceof List<?> lats
                && map.get("lng") instanceof List<?> lngs) {
            for (int i = 0; i < Math.min(lats.size(), lngs.size()); i++) {
                BigDecimal lat = asBigDecimal(String.valueOf(lats.get(i)));
                BigDecimal lng = asBigDecimal(String.valueOf(lngs.get(i)));
                if (lat != null && lng != null) {
                    path.add(new BusRouteDetailDto.LatLng(lat.doubleValue(), lng.doubleValue()));
                }
            }
            return path;
        }
        for (Map<String, Object> row : extractList(payload)) {
            BigDecimal lat = asBigDecimal(firstNonBlank(row, "Lat", "lat", "latitude"));
            BigDecimal lng = asBigDecimal(firstNonBlank(row, "Lng", "lng", "longitude"));
            if (lat != null && lng != null) {
                path.add(new BusRouteDetailDto.LatLng(lat.doubleValue(), lng.doubleValue()));
            }
        }
        return path;
    }

    private static List<Map<String, Object>> extractList(Object payload) {
        if (payload instanceof List<?> list) {
            List<Map<String, Object>> result = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    map.forEach((key, value) -> row.put(String.valueOf(key), value));
                    result.add(row);
                }
            }
            return result;
        }
        if (payload instanceof Map<?, ?> map) {
            if (map.get("data") instanceof List<?> list) {
                return extractList(list);
            }
            for (Object value : map.values()) {
                if (value instanceof List<?> list) {
                    return extractList(list);
                }
            }
        }
        return List.of();
    }

    private void requireConfigured() {
        if (baseUrl.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Nguồn dữ liệu xe buýt chưa được cấu hình");
        }
    }

    private <T> T executeWithRetry(String action, Supplier<T> supplier) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= MAX_RETRIES + 1; attempt++) {
            try {
                return supplier.get();
            } catch (ResponseStatusException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                last = ex;
                log.warn("Bus provider call failed for {} (attempt {}/{}): {}",
                        action, attempt, MAX_RETRIES + 1, ex.getMessage());
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "Dữ liệu xe buýt tạm thời không truy xuất được", last);
    }

    private static List<String> splitRoutes(String routes) {
        if (routes == null || routes.isBlank()) {
            return List.of();
        }
        return Arrays.stream(routes.split("[,;]"))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .distinct()
                .toList();
    }

    private static String encodeSegment(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{1,32}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mã tuyến không hợp lệ");
        }
        return value;
    }

    private static String formatCoordinate(double value) {
        return String.format(Locale.US, "%.6f", value);
    }

    private static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "";
        }
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        return path.startsWith("/") ? path : "/" + path;
    }

    private static String firstNonBlank(Map<String, Object> row, String... keys) {
        for (String key : keys) {
            Object value = row.get(key);
            if (value != null) {
                String text = String.valueOf(value).trim();
                if (!text.isBlank()) {
                    return text;
                }
            }
        }
        return null;
    }

    private static BigDecimal asBigDecimal(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(text.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}

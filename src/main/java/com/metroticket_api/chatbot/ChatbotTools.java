package com.metroticket_api.chatbot;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.metroticket_api.external.GeoDistance;
import com.metroticket_api.external.MapItem;
import com.metroticket_api.external.bus.BusService;
import com.metroticket_api.external.facility.FacilityService;
import com.metroticket_api.external.facility.GeoapifyGeocodingClient;
import com.metroticket_api.external.facility.GeoapifyGeocodingClient.PlaceCandidate;
import com.metroticket_api.loyalty.LoyaltyService;
import com.metroticket_api.metro.announcement.AnnouncementDtos.AnnouncementResponse;
import com.metroticket_api.metro.announcement.AnnouncementService;
import com.metroticket_api.metro.common.MetroLineStatus;
import com.metroticket_api.metro.common.StationStatus;
import com.metroticket_api.metro.line.MetroLine;
import com.metroticket_api.metro.line.MetroLineRepository;
import com.metroticket_api.metro.map.MapService;
import com.metroticket_api.metro.map.RoutePlanner;
import com.metroticket_api.metro.operation.OperationConfigDtos.OperationConfigResponse;
import com.metroticket_api.metro.operation.OperationConfigService;
import com.metroticket_api.metro.station.LineStation;
import com.metroticket_api.metro.station.LineStationRepository;
import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationRepository;
import com.metroticket_api.metro.train.TrainPositionService;
import com.metroticket_api.ticket.FareService;
import com.metroticket_api.ticket.TicketProductService;
import com.metroticket_api.ticket.TicketRepository;

import tools.jackson.databind.JsonNode;

/**
 * Các hàm chỉ đọc cung cấp cho chatbot. Mã người dùng luôn lấy từ phiên đăng nhập, không lấy từ tham số do mô hình sinh
 * ra, nên chatbot không thể đọc dữ liệu của tài khoản khác. Không hàm nào trả mã QR hay thông tin thanh toán.
 *
 * <p>{@code find_place_and_nearest_stations} geocodes địa danh qua Geoapify rồi tìm ga
 * ACTIVE gần tọa độ bằng khoảng cách đường thẳng. Kết quả mơ hồ trả
 * {@code CLARIFICATION_REQUIRED}, để người dùng xác nhận thay vì tự chọn địa danh.
 *
 * <p>Kết quả mỗi hàm có thể kèm khoá {@value #MAP_ITEMS_KEY}: danh sách {@link MapItem} (ga, địa danh, tiện ích,
 * trạm bus) mà {@link ChatbotService} tách ra trả cho frontend để bấm xem trên bản đồ; khoá này không gửi cho mô hình.
 */
@Component
public class ChatbotTools {

    private static final Logger log = LoggerFactory.getLogger(ChatbotTools.class);
    private static final int NEARBY_RADIUS_METERS = 800;
    private static final double BUS_RADIUS_KM = 0.8;
    private static final int MAX_ITEMS = 10;
    private static final int MAX_GEOCODE_CHOICES = 5;
    private static final int MAX_STATION_DISTANCE_METERS = 5000;
    private static final double AMBIGUOUS_CONFIDENCE_GAP = 0.15;
    /** Dưới ngưỡng này mới hỏi lại; Geoapify thường cho 0.5–0.8 với tên địa danh tiếng Việt viết tắt. */
    private static final double MIN_CONFIDENT_SCORE = 0.5;
    /** Hai kết quả gần nhau hơn mức này coi là cùng một nơi, không hỏi lại. */
    private static final double SAME_PLACE_METERS = 1000;
    private static final int MAX_STATION_MATCHES = 3;
    static final String MAP_ITEMS_KEY = "mapItems";
    private static final Set<String> STATION_PREFIXES = Set.of("ga", "tram", "nha ga", "station", "metro", "ga metro");

    private final TicketProductService products;
    private final TicketRepository tickets;
    private final LoyaltyService loyalty;
    private final StationRepository stations;
    private final LineStationRepository lineStations;
    private final MapService map;
    private final TrainPositionService trainPositions;
    private final FacilityService facilities;
    private final BusService buses;
    private final TransactionTemplate readOnly;
    private final FareService fares;
    private final GeoapifyGeocodingClient geocoding;
    private final MetroLineRepository metroLines;
    private final OperationConfigService operationConfigs;
    private final AnnouncementService announcements;

    public ChatbotTools(TicketProductService products, TicketRepository tickets, LoyaltyService loyalty,
            StationRepository stations, LineStationRepository lineStations, MapService map,
            TrainPositionService trainPositions, FacilityService facilities, BusService buses, FareService fares,
            GeoapifyGeocodingClient geocoding, MetroLineRepository metroLines,
            OperationConfigService operationConfigs, AnnouncementService announcements,
            PlatformTransactionManager transactionManager) {
        this.fares = fares;
        this.geocoding = geocoding;
        this.metroLines = metroLines;
        this.operationConfigs = operationConfigs;
        this.announcements = announcements;
        this.products = products;
        this.tickets = tickets;
        this.loyalty = loyalty;
        this.stations = stations;
        this.lineStations = lineStations;
        this.map = map;
        this.trainPositions = trainPositions;
        this.facilities = facilities;
        this.buses = buses;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
    }

    public List<Map<String, Object>> declarations() {
        return List.of(
                function("get_ticket_prices", "Danh sách loại vé đang bán và giá", Map.of()),
                function("get_single_fare", "Giá vé lượt giữa hai ga", Map.of(
                        "from_station", stringParam("Tên ga đi"), "to_station", stringParam("Tên ga đến"))),
                function("search_route", "Tìm lộ trình giữa hai ga", Map.of(
                        "from_station", stringParam("Tên ga đi"), "to_station", stringParam("Tên ga đến"))),
                function("get_next_trains", "Các chuyến tàu sắp đến một ga", Map.of("station", stringParam("Tên ga"))),
                function("get_operation_schedule", "Khung giờ vận hành và tần suất chuyến của tuyến đang hoạt động",
                        Map.of("line_name", stringParam("Tên hoặc mã tuyến metro"))),
                optionalFunction("get_service_announcements",
                        "Thông báo vận hành đã được duyệt và đang có hiệu lực; có thể lọc theo tuyến hoặc ga nếu biết tên",
                        Map.of("line_name", stringParam("Tên hoặc mã tuyến, nếu người dùng nêu tuyến"),
                                "station_name", stringParam("Tên ga, nếu người dùng nêu ga"))),
                function("get_nearby_places", "Tiện ích và trạm xe buýt quanh một ga", Map.of("station", stringParam("Tên ga"))),
                function("find_place_and_nearest_stations",
                        "Xác định địa danh người dùng nhắc đến ở Việt Nam và tìm ga metro đang hoạt động gần nhất. Nếu kết quả mơ hồ, hỏi người dùng chọn một địa chỉ.",
                        Map.of("place_name", stringParam("Tên địa danh, địa chỉ hoặc điểm đến"))),
                function("get_my_tickets", "Vé của người dùng đang đăng nhập", Map.of()),
                function("get_my_points", "Điểm CPoint và hạng của người dùng đang đăng nhập", Map.of()));
    }

    /** Lỗi tool được trả thành dữ liệu rõ ràng để chatbot không suy đoán kết quả. */
    public Map<String, Object> execute(String name, JsonNode args, UUID userId) {
        List<MapItem> mapItems = new ArrayList<>();
        try {
            Object result = "find_place_and_nearest_stations".equals(name)
                    ? locatePlace(text(args, "place_name"), mapItems)
                    : readOnly.execute(status -> run(name, args, userId, mapItems));
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("result", result);
            if (!mapItems.isEmpty()) {
                response.put(MAP_ITEMS_KEY, List.copyOf(mapItems));
            }
            return response;
        } catch (RuntimeException e) {
            log.warn("Chatbot tool {} failed: {}", name, e.getMessage());
            return Map.of("error", "Không lấy được dữ liệu");
        }
    }

    private Object run(String name, JsonNode args, UUID userId, List<MapItem> mapItems) {
        return switch (name) {
            case "get_ticket_prices" -> products.listActive();
            case "get_single_fare" -> fare(text(args, "from_station"), text(args, "to_station"), mapItems);
            case "search_route" -> route(text(args, "from_station"), text(args, "to_station"), mapItems);
            case "get_next_trains" -> nextTrains(text(args, "station"), mapItems);
            case "get_operation_schedule" -> operationSchedule(text(args, "line_name"));
            case "get_service_announcements" ->
                serviceAnnouncements(text(args, "line_name"), text(args, "station_name"));
            case "get_nearby_places" -> nearby(text(args, "station"), mapItems);
            case "get_my_tickets" -> myTickets(userId);
            case "get_my_points" -> loyalty.summary(userId);
            default -> Map.of("message", "Hàm không được hỗ trợ");
        };
    }

    private Map<String, Object> locatePlace(String query, List<MapItem> mapItems) {
        List<PlaceCandidate> candidates = geocoding.search(query).stream().limit(MAX_GEOCODE_CHOICES).toList();
        if (candidates.isEmpty()) {
            return Map.of("status", "NOT_FOUND", "query", query == null ? "" : query);
        }
        if (isAmbiguous(candidates)) {
            return Map.of("status", "CLARIFICATION_REQUIRED", "query", query,
                    "choices", candidates.stream().map(this::placeChoice).toList());
        }
        Map<String, Object> resolved = resolveSelectedPlace(candidates.get(0));
        if (resolved.get(MAP_ITEMS_KEY) instanceof List<?> items) {
            items.stream().filter(MapItem.class::isInstance).map(MapItem.class::cast).forEach(mapItems::add);
        }
        Map<String, Object> withoutItems = new LinkedHashMap<>(resolved);
        withoutItems.remove(MAP_ITEMS_KEY);
        return withoutItems;
    }

    /**
     * Tra ga gần địa danh đã chốt. Kết quả kèm {@value #MAP_ITEMS_KEY} (địa danh + các ga gần) để hiển thị
     * trên bản đồ; nơi gọi tự tách khoá này ra trước khi gửi cho mô hình.
     */
    public Map<String, Object> resolveSelectedPlace(PlaceCandidate selected) {
        List<Map.Entry<Station, Double>> nearby = nearestStationEntries(selected);
        List<MapItem> items = new ArrayList<>();
        items.add(MapItem.place(selected.name(), selected.formatted(), selected.latitude(), selected.longitude()));
        nearby.forEach(entry -> items.add(MapItem.station(entry.getKey(), (double) Math.round(entry.getValue()))));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("place", selected.formatted());
        if (nearby.isEmpty()) {
            result.put("status", "NO_NEARBY_STATION");
            result.put("message", "Không có ga metro đang hoạt động trong bán kính 5 km");
        } else {
            result.put("status", "RESOLVED");
            result.put("distanceType", "STRAIGHT_LINE");
            result.put("nearestStations", nearby.stream().map(ChatbotTools::stationSummary).toList());
        }
        result.put(MAP_ITEMS_KEY, List.copyOf(items));
        return result;
    }

    /**
     * Chỉ hỏi lại khi kết quả đầu thật sự kém tin cậy, hoặc hai kết quả đầu sát điểm nhau mà lại ở hai nơi khác nhau.
     * Hai kết quả cách nhau dưới 1 km (cùng một toà nhà/khu) không cần hỏi.
     */
    private boolean isAmbiguous(List<PlaceCandidate> candidates) {
        PlaceCandidate top = candidates.get(0);
        if (top.confidence() < MIN_CONFIDENT_SCORE) {
            return true;
        }
        if (candidates.size() < 2) {
            return false;
        }
        PlaceCandidate second = candidates.get(1);
        return top.confidence() - second.confidence() <= AMBIGUOUS_CONFIDENCE_GAP
                && GeoDistance.meters(top.latitude(), top.longitude(), second.latitude(), second.longitude())
                        > SAME_PLACE_METERS;
    }

    private Map<String, Object> placeChoice(PlaceCandidate candidate) {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("name", candidate.name());
        choice.put("address", candidate.formatted());
        choice.put("latitude", candidate.latitude());
        choice.put("longitude", candidate.longitude());
        choice.put("confidence", candidate.confidence());
        choice.put("nearestStations", nearestStationEntries(candidate).stream()
                .map(ChatbotTools::stationSummary).toList());
        return choice;
    }

    private List<Map.Entry<Station, Double>> nearestStationEntries(PlaceCandidate place) {
        return stations.findByStatus(StationStatus.ACTIVE).stream()
                .filter(station -> station.getLatitude() != null && station.getLongitude() != null)
                .map(station -> Map.entry(station, GeoDistance.meters(place.latitude(), place.longitude(),
                        station.getLatitude(), station.getLongitude())))
                .filter(entry -> entry.getValue() <= MAX_STATION_DISTANCE_METERS)
                .sorted(Map.Entry.comparingByValue())
                .limit(3)
                .toList();
    }

    private static Map<String, Object> stationSummary(Map.Entry<Station, Double> entry) {
        Map<String, Object> station = new LinkedHashMap<>();
        station.put("name", entry.getKey().getNameStation());
        station.put("code", entry.getKey().getCode());
        station.put("distanceMeters", Math.round(entry.getValue()));
        if (entry.getKey().getDistrict() != null) {
            station.put("district", entry.getKey().getDistrict());
        }
        return station;
    }

    private Object fare(String from, String to, List<MapItem> mapItems) {
        StationMatch origin = station(from);
        StationMatch destination = station(to);
        Optional<Map<String, Object>> problem = stationProblem(origin, "from_station")
                .or(() -> stationProblem(destination, "to_station"));
        if (problem.isPresent()) {
            return problem.get();
        }
        mapItems.add(MapItem.station(origin.single(), null));
        mapItems.add(MapItem.station(destination.single(), null));
        return fares.quote(origin.single().getId(), destination.single().getId())
                .<Object>map(q -> q).orElse(Map.of("status", "NO_ROUTE", "message", "Không tìm thấy lộ trình"));
    }

    private Object route(String from, String to, List<MapItem> mapItems) {
        StationMatch origin = station(from);
        StationMatch destination = station(to);
        Optional<Map<String, Object>> problem = stationProblem(origin, "from_station")
                .or(() -> stationProblem(destination, "to_station"));
        if (problem.isPresent()) {
            return problem.get();
        }
        mapItems.add(MapItem.station(origin.single(), null));
        mapItems.add(MapItem.station(destination.single(), null));
        try {
            RoutePlanner.Journey journey = map.route(origin.single().getId(), destination.single().getId(),
                    RoutePlanner.Optimize.SHORTEST);
            return journey == null ? Map.of("status", "NO_ROUTE", "message", "Không tìm thấy lộ trình") : journey;
        } catch (ResponseStatusException exception) {
            // Không có đường nối giữa hai ga là kết quả hợp lệ, không phải lỗi hệ thống.
            return Map.of("status", "NO_ROUTE", "message",
                    exception.getReason() == null ? "Không tìm thấy lộ trình" : exception.getReason());
        }
    }

    /** Ga trung chuyển có nhiều tuyến: trả giờ tàu của từng tuyến thay vì chỉ tuyến đầu tiên. */
    private Object nextTrains(String name, List<MapItem> mapItems) {
        StationMatch found = station(name);
        Optional<Map<String, Object>> problem = stationProblem(found, "station");
        if (problem.isPresent()) {
            return problem.get();
        }
        Station station = found.single();
        mapItems.add(MapItem.station(station, null));
        List<LineStation> lines = lineStations.findByStationId(station.getId());
        if (lines.isEmpty()) {
            return Map.of("status", "NO_LINE", "message", "Ga chưa thuộc tuyến nào");
        }
        Map<String, Object> byLine = new LinkedHashMap<>();
        for (LineStation lineStation : lines) {
            String lineCode = lineStation.getLine().getCode();
            if (!byLine.containsKey(lineCode)) {
                byLine.put(lineCode, trainPositions.getArrivals(lineCode, station.getCode(), 3));
            }
        }
        return Map.of("station", station.getNameStation(), "arrivalsByLine", byLine);
    }

    private Map<String, Object> operationSchedule(String name) {
        List<MetroLine> matches = lineMatches(name);
        if (matches.isEmpty()) {
            return Map.of("status", "LINE_NOT_FOUND", "query", name == null ? "" : name);
        }
        if (matches.size() > 1) {
            return Map.of("status", "NEEDS_CLARIFICATION", "lines", matches.stream()
                    .map(line -> Map.of("name", line.getNameLine(), "code", line.getCode()))
                    .toList());
        }
        MetroLine line = matches.get(0);
        if (line.getStatus() != MetroLineStatus.ACTIVE) {
            return Map.of("status", "LINE_NOT_ACTIVE", "line", line.getNameLine());
        }
        Optional<OperationConfigResponse> current = operationConfigs.currentActiveForLine(line.getId());
        if (current.isEmpty()) {
            return Map.of("status", "NO_CURRENT_SCHEDULE", "line", line.getNameLine());
        }
        OperationConfigResponse schedule = current.get();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "AVAILABLE");
        result.put("line", line.getNameLine());
        result.put("lineCode", line.getCode());
        result.put("serviceStartTime", schedule.startTime());
        result.put("serviceEndTime", schedule.endTime());
        result.put("headwayMinutes", schedule.headwayMinutes());
        result.put("effectiveFrom", schedule.effectiveFrom());
        result.put("effectiveTo", schedule.effectiveTo());
        result.put("timezone", "Asia/Ho_Chi_Minh");
        result.put("note", "Đây là khung giờ vận hành chung của tuyến, không phải giờ tàu đầu/cuối chính xác tại từng ga.");
        return result;
    }

    private Map<String, Object> serviceAnnouncements(String lineName, String stationName) {
        Long lineId = null;
        Long stationId = null;
        if (lineName != null && !lineName.isBlank()) {
            List<MetroLine> matches = lineMatches(lineName);
            if (matches.isEmpty()) {
                return Map.of("status", "LINE_NOT_FOUND", "query", lineName);
            }
            if (matches.size() > 1) {
                return Map.of("status", "NEEDS_CLARIFICATION", "lines", matches.stream()
                        .map(line -> Map.of("name", line.getNameLine(), "code", line.getCode()))
                        .toList());
            }
            lineId = matches.get(0).getId();
        }
        if (stationName != null && !stationName.isBlank()) {
            List<Station> matches = findStations(stationName).stream()
                    .filter(station -> station.getStatus() == StationStatus.ACTIVE)
                    .toList();
            if (matches.isEmpty()) {
                return Map.of("status", "STATION_NOT_FOUND", "query", stationName);
            }
            if (matches.size() > 1) {
                return Map.of("status", "NEEDS_CLARIFICATION", "stations", matches.stream()
                        .map(station -> Map.of("name", station.getNameStation(), "code", station.getCode()))
                        .toList());
            }
            stationId = matches.get(0).getId();
        }

        Set<Long> lineIds = new HashSet<>();
        if (lineId != null) {
            lineIds.add(lineId);
        }
        if (stationId != null) {
            lineStations.findByStationId(stationId).stream()
                    .map(lineStation -> lineStation.getLine().getId())
                    .forEach(lineIds::add);
        }
        List<Map<String, Object>> items = announcements.listPublishedForChatbot(lineIds, stationId).stream()
                .map(ChatbotTools::announcementSummary)
                .toList();
        return Map.of("status", items.isEmpty() ? "NO_CURRENT_ANNOUNCEMENTS" : "AVAILABLE",
                "announcements", items);
    }

    private List<MetroLine> lineMatches(String name) {
        if (name == null || name.isBlank()) {
            return List.of();
        }
        String query = name.trim();
        Optional<MetroLine> byCode = metroLines.findByCode(query.toUpperCase(java.util.Locale.ROOT));
        if (byCode.isPresent()) {
            return List.of(byCode.get());
        }
        List<MetroLine> byName = metroLines.findByNameLineContainingIgnoreCase(query, PageRequest.of(0, 3)).getContent();
        if (!byName.isEmpty()) {
            return byName;
        }
        String number = query.replaceAll("\\D", "");
        if (number.isEmpty()) {
            return List.of();
        }
        java.util.regex.Pattern lineNumber = java.util.regex.Pattern.compile(
                "(?<!\\d)" + number + "(?!\\d)");
        return metroLines.findAll(PageRequest.of(0, 100)).getContent().stream()
                .filter(line -> lineNumber.matcher(
                        line.getNameLine() + " " + line.getCode() + " " + line.getDescription()).find())
                .limit(3)
                .toList();
    }

    private static Map<String, Object> announcementSummary(AnnouncementResponse announcement) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("title", announcement.title());
        summary.put("content", announcement.content());
        summary.put("severity", announcement.severity());
        summary.put("startsAt", announcement.startsAt());
        summary.put("endsAt", announcement.endsAt());
        return summary;
    }

    /** Tiện ích và bus lấy riêng: một nguồn lỗi vẫn trả được nguồn còn lại, và báo rõ phần nào không có dữ liệu. */
    private Object nearby(String name, List<MapItem> mapItems) {
        StationMatch found = station(name);
        Optional<Map<String, Object>> problem = stationProblem(found, "station");
        if (problem.isPresent()) {
            return problem.get();
        }
        Station station = found.single();
        mapItems.add(MapItem.station(station, 0.0));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("station", station.getNameStation());
        try {
            var nearbyFacilities = facilities.getNearbyFacilities(station.getId(), null, NEARBY_RADIUS_METERS)
                    .stream().limit(MAX_ITEMS).toList();
            nearbyFacilities.forEach(facility -> mapItems.add(MapItem.facility(facility)));
            result.put("facilities", nearbyFacilities.stream().map(facility -> Map.of(
                    "name", facility.name(),
                    "category", facility.category().name(),
                    "distanceMeters", facility.distanceMeters())).toList());
        } catch (RuntimeException exception) {
            log.warn("Chatbot nearby facilities failed for station {}: {}", station.getId(), exception.getMessage());
            result.put("facilities", "UNAVAILABLE");
        }
        try {
            var stops = buses.getNearbyStops(station.getId(), BUS_RADIUS_KM, MAX_ITEMS);
            stops.forEach(stop -> mapItems.add(MapItem.busStop(stop)));
            result.put("busStops", stops.stream().map(stop -> Map.of(
                    "name", stop.name(),
                    "routes", stop.routes(),
                    "distanceMeters", stop.distanceMeters())).toList());
        } catch (RuntimeException exception) {
            log.warn("Chatbot nearby bus stops failed for station {}: {}", station.getId(), exception.getMessage());
            result.put("busStops", "UNAVAILABLE");
        }
        result.put("distanceType", "STRAIGHT_LINE");
        return result;
    }

    private List<Map<String, Object>> myTickets(UUID userId) {
        return tickets.findByUserIdOrderByPurchasedAtDesc(userId, PageRequest.of(0, MAX_ITEMS)).stream()
                .map(t -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("ticketCode", t.getTicketCode());
                    row.put("product", t.getProduct().getName());
                    row.put("status", t.getStatus().name());
                    row.put("validUntil", t.getValidUntil().toString());
                    return row;
                }).toList();
    }

    record StationMatch(List<Station> matches) {
        Station single() {
            return matches.get(0);
        }
    }

    private StationMatch station(String name) {
        return new StationMatch(findStations(name));
    }

    private static Optional<Map<String, Object>> stationProblem(StationMatch match, String argument) {
        if (match.matches().isEmpty()) {
            return Optional.of(Map.of("status", "STATION_NOT_FOUND", "argument", argument,
                    "message", "Không tìm thấy ga"));
        }
        if (match.matches().size() > 1) {
            return Optional.of(Map.of("status", "NEEDS_CLARIFICATION", "argument", argument,
                    "stations", match.matches().stream()
                            .map(station -> Map.of("name", station.getNameStation(), "code", station.getCode()))
                            .toList()));
        }
        return Optional.empty();
    }

    /**
     * Tìm ga theo mã hoặc tên, không phân biệt dấu/hoa thường, bỏ tiền tố "ga", "trạm"... Ưu tiên khớp mã, rồi
     * khớp đúng tên, rồi tên chứa đủ các từ của truy vấn. Nhiều ga cùng khớp thì trả hết để hỏi lại người dùng.
     */
    List<Station> findStations(String name) {
        String query = stripStationPrefix(normalize(name));
        if (query.isBlank()) {
            return List.of();
        }
        List<Station> all = stations.findAll();
        List<Station> byCode = all.stream()
                .filter(station -> station.getCode() != null && normalize(station.getCode()).equals(query))
                .toList();
        if (!byCode.isEmpty()) {
            return byCode.subList(0, 1);
        }
        List<Station> exact = all.stream()
                .filter(station -> stripStationPrefix(normalize(station.getNameStation())).equals(query))
                .toList();
        if (!exact.isEmpty()) {
            return exact.subList(0, 1);
        }
        List<String> words = List.of(query.split(" "));
        return all.stream()
                .filter(station -> {
                    List<String> nameWords = List.of(stripStationPrefix(normalize(station.getNameStation())).split(" "));
                    return nameWords.containsAll(words);
                })
                .sorted(Comparator.comparing(station -> normalize(station.getNameStation()).length()))
                .limit(MAX_STATION_MATCHES)
                .toList();
    }

    private static String stripStationPrefix(String normalized) {
        for (String prefix : List.of("nha ga ", "ga metro ", "ga ", "tram ", "station ", "metro ")) {
            if (normalized.startsWith(prefix) && normalized.length() > prefix.length()) {
                return normalized.substring(prefix.length());
            }
        }
        return STATION_PREFIXES.contains(normalized) ? "" : normalized;
    }

    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(value.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
        return decomposed.replaceAll("[^a-z0-9]+", " ").trim().replaceAll("\\s+", " ");
    }

    private static String text(JsonNode args, String field) {
        return args == null ? null : args.path(field).asString(null);
    }

    private static Map<String, Object> stringParam(String description) {
        return Map.of("type", "string", "description", description);
    }

    private static Map<String, Object> function(String name, String description, Map<String, Object> properties) {
        Map<String, Object> declaration = new LinkedHashMap<>();
        declaration.put("name", name);
        declaration.put("description", description);
        if (!properties.isEmpty()) {
            declaration.put("parameters", Map.of("type", "object", "properties", properties, "required", List.copyOf(properties.keySet())));
        }
        return declaration;
    }

    private static Map<String, Object> optionalFunction(
            String name, String description, Map<String, Object> properties) {
        Map<String, Object> declaration = new LinkedHashMap<>();
        declaration.put("name", name);
        declaration.put("description", description);
        declaration.put("parameters", Map.of("type", "object", "properties", properties));
        return declaration;
    }
}

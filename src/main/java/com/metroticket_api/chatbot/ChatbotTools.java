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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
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
    /** Số tuyến trong câu đã bỏ dấu: "tuyen so 3a", "metro 1", "line 2", hoặc chỉ "3a". */
    private static final Pattern LINE_NUMBER = Pattern.compile(
            "(?:^|\\b(?:tuyen|metro|line|so)\\s*)(\\d{1,2}[a-z]?)\\b");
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
    /**
     * Thử nghiệm nâng độ chính xác (tra ga/tuyến gần đúng, viết tắt, hàm get_metro_lines). Mặc định tắt: chỉ bật khi
     * bộ đánh giá trong chatbot-ml cho kết quả đạt và nhóm đồng ý (chatbot.md, "Nguyên tắc đưa vào hoạt động").
     */
    private boolean accuracyEnabled;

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

    @Value("${app.chatbot.accuracy.enabled:false}")
    void setAccuracyEnabled(boolean accuracyEnabled) {
        this.accuracyEnabled = accuracyEnabled;
    }

    public List<Map<String, Object>> declarations() {
        List<Map<String, Object>> declared = new ArrayList<>(List.of(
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
                function("get_my_points", "Điểm CPoint và hạng của người dùng đang đăng nhập", Map.of())));
        if (accuracyEnabled) {
            declared.add(4, optionalFunction("get_metro_lines",
                    "Danh sách các tuyến metro theo quy hoạch TP.HCM: tuyến nào đang khai thác, tuyến nào đang xây dựng/quy hoạch, năm dự kiến hoạt động, chiều dài, số ga. Có thể lọc một tuyến.",
                    Map.of("line_name", stringParam("Tên, số hoặc mã tuyến nếu người dùng hỏi một tuyến cụ thể"))));
        }
        return List.copyOf(declared);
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
            case "get_metro_lines" -> accuracyEnabled ? metroLinesOverview(text(args, "line_name"))
                    : Map.of("status", "UNSUPPORTED_FUNCTION", "name", name);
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
        return stations.findServedStations().stream()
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
                .or(() -> stationProblem(destination, "to_station"))
                .or(() -> notOperating(origin.single(), "from_station"))
                .or(() -> notOperating(destination.single(), "to_station"));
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
                .or(() -> stationProblem(destination, "to_station"))
                .or(() -> notOperating(origin.single(), "from_station"))
                .or(() -> notOperating(destination.single(), "to_station"));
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
        Optional<Map<String, Object>> problem = stationProblem(found, "station")
                .or(() -> notOperating(found.single(), "station"));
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
            Map<String, Object> notActive = new LinkedHashMap<>();
            notActive.put("status", "LINE_NOT_ACTIVE");
            notActive.put("line", line.getNameLine());
            notActive.putAll(lineState(line));
            return notActive;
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

    /**
     * Tra tuyến theo mã ("BTS-03A"), số tuyến ("tuyến 3A", "metro số 1", "line 2"), hoặc tên/hai đầu tuyến
     * ("Bến Thành - Suối Tiên", "suoi tien"), không phân biệt dấu. Hỏi "tuyến 3" khi có 3A và 3B thì trả cả hai để hỏi
     * lại, thay vì tự chọn một tuyến.
     */
    List<MetroLine> lineMatches(String name) {
        if (name == null || name.isBlank()) {
            return List.of();
        }
        String query = name.trim();
        Optional<MetroLine> byCode = metroLines.findByCode(query.toUpperCase(Locale.ROOT));
        if (byCode.isPresent()) {
            return List.of(byCode.get());
        }
        if (!accuracyEnabled) {
            return legacyLineMatches(query);
        }
        List<MetroLine> all = metroLines.findAll(PageRequest.of(0, 100)).getContent();
        String folded = ChatText.fold(query);
        List<MetroLine> codeMatches = all.stream()
                .filter(line -> line.getCode() != null && ChatText.fold(line.getCode()).equals(folded))
                .toList();
        if (!codeMatches.isEmpty()) {
            return codeMatches.subList(0, 1);
        }
        Matcher number = LINE_NUMBER.matcher(folded);
        if (number.find()) {
            String wanted = number.group(1);
            List<MetroLine> exact = all.stream().filter(line -> wanted.equals(lineNumberOf(line))).toList();
            if (!exact.isEmpty()) {
                return exact.subList(0, 1);
            }
            // "tuyến 3" khi chỉ có 3A, 3B: hỏi lại người dùng.
            List<MetroLine> variants = all.stream()
                    .filter(line -> lineNumberOf(line).matches(Pattern.quote(wanted) + "[a-z]"))
                    .sorted(Comparator.comparing(ChatbotTools::lineNumberOf))
                    .limit(MAX_STATION_MATCHES)
                    .toList();
            if (!variants.isEmpty()) {
                return variants;
            }
        }
        List<String> words = List.of(stripLinePrefix(ChatText.placeKey(query)).split(" "));
        if (words.size() == 1 && words.get(0).isBlank()) {
            return List.of();
        }
        List<MetroLine> byName = all.stream()
                .filter(line -> List.of(ChatText.placeKey(line.getNameLine()).split(" ")).containsAll(words))
                .limit(MAX_STATION_MATCHES)
                .toList();
        if (byName.isEmpty()) {
            byName = all.stream()
                    .filter(line -> ChatText.coversFuzzy(List.of(ChatText.placeKey(line.getNameLine()).split(" ")), words))
                    .limit(MAX_STATION_MATCHES)
                    .toList();
        }
        if (!byName.isEmpty()) {
            return byName;
        }
        // Dữ liệu cũ chỉ ghi số tuyến trong mô tả ("Tuyến Metro số 1").
        String digits = query.replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return List.of();
        }
        Pattern inText = Pattern.compile("(?<!\\d)" + digits + "(?!\\d)");
        return all.stream()
                .filter(line -> inText.matcher(line.getNameLine() + " " + line.getCode() + " "
                        + (line.getDescription() == null ? "" : line.getDescription())).find())
                .limit(MAX_STATION_MATCHES)
                .toList();
    }

    /** Cách tra tuyến đang chạy thật khi thử nghiệm độ chính xác tắt: tên chứa chuỗi, rồi số trong tên/mã/mô tả. */
    private List<MetroLine> legacyLineMatches(String query) {
        List<MetroLine> byName = metroLines.findByNameLineContainingIgnoreCase(query, PageRequest.of(0, 3)).getContent();
        if (!byName.isEmpty()) {
            return byName;
        }
        String number = query.replaceAll("\\D", "");
        if (number.isEmpty()) {
            return List.of();
        }
        Pattern lineNumber = Pattern.compile("(?<!\\d)" + number + "(?!\\d)");
        return metroLines.findAll(PageRequest.of(0, 100)).getContent().stream()
                .filter(line -> lineNumber.matcher(line.getNameLine() + " " + line.getCode() + " "
                        + (line.getDescription() == null ? "" : line.getDescription())).find())
                .limit(MAX_STATION_MATCHES)
                .toList();
    }

    /** Số tuyến đã chuẩn hoá ("1", "3a"); dữ liệu chưa có cột line_number thì suy từ mã "BTS-03A". */
    static String lineNumberOf(MetroLine line) {
        String number = line.getLineNumber();
        if (number == null || number.isBlank()) {
            number = line.getCode() == null ? "" : line.getCode().replaceFirst("^[A-Za-z]+-0*", "");
        }
        return number.trim().toLowerCase(Locale.ROOT);
    }

    private static String stripLinePrefix(String key) {
        return key.replaceFirst("^(tuyen metro so|tuyen metro|tuyen so|metro so|tuyen|metro|line)\\s+", "").trim();
    }

    /** Trạng thái tuyến để mô hình nói đúng: đang khai thác, đang xây dựng hay mới quy hoạch, dự kiến năm nào. */
    private static Map<String, Object> lineState(MetroLine line) {
        Map<String, Object> state = new LinkedHashMap<>();
        MetroLineStatus status = line.getStatus() == null ? MetroLineStatus.PLANNED : line.getStatus();
        state.put("lineStatus", status.name());
        state.put("statusLabel", switch (status) {
            case ACTIVE -> "Đang khai thác";
            case UNDER_CONSTRUCTION -> "Đang xây dựng";
            case INACTIVE -> "Tạm ngừng khai thác";
            case PLANNED -> "Quy hoạch, chưa xây dựng";
        });
        if (line.getExpectedOpenYear() != null && status != MetroLineStatus.ACTIVE) {
            state.put("expectedOpenYear", line.getExpectedOpenYear());
            state.put("expectedOpenYearNote", "Năm dự kiến theo quy hoạch, có thể thay đổi.");
        }
        if (line.getOpenedAt() != null && status == MetroLineStatus.ACTIVE) {
            state.put("openedAt", line.getOpenedAt().toString());
        }
        return state;
    }

    private Map<String, Object> lineSummary(MetroLine line) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("code", line.getCode());
        summary.put("number", lineNumberOf(line).toUpperCase(Locale.ROOT));
        summary.put("name", line.getNameLine());
        summary.putAll(lineState(line));
        long stations = line.getId() == null ? 0 : lineStations.countByLineId(line.getId());
        summary.put("stationCount", stations > 0 ? stations : line.getPlannedStationCount());
        if (line.getPlannedLengthKm() != null) {
            summary.put("lengthKm", line.getPlannedLengthKm());
        }
        return summary;
    }

    private Map<String, Object> metroLinesOverview(String lineName) {
        if (lineName != null && !lineName.isBlank()) {
            List<MetroLine> matches = lineMatches(lineName);
            if (matches.isEmpty()) {
                return Map.of("status", "LINE_NOT_FOUND", "query", lineName);
            }
            if (matches.size() > 1) {
                return Map.of("status", "NEEDS_CLARIFICATION", "lines", matches.stream()
                        .map(line -> Map.of("name", line.getNameLine(), "code", line.getCode(),
                                "number", lineNumberOf(line).toUpperCase(Locale.ROOT)))
                        .toList());
            }
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("status", "AVAILABLE");
            one.put("line", lineSummary(matches.get(0)));
            return one;
        }
        List<MetroLine> all = metroLines.findAll(PageRequest.of(0, 100)).getContent().stream()
                .sorted(Comparator.comparing((MetroLine line) -> line.getDisplayOrder() == null ? Integer.MAX_VALUE
                        : line.getDisplayOrder()).thenComparing(ChatbotTools::lineNumberOf))
                .toList();
        long operating = all.stream().filter(line -> line.getStatus() == MetroLineStatus.ACTIVE).count();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "AVAILABLE");
        result.put("totalLines", all.size());
        result.put("operatingLines", operating);
        result.put("notOperatingLines", all.size() - operating);
        result.put("lines", all.stream().map(this::lineSummary).toList());
        return result;
    }

    /**
     * Ga thuộc quy hoạch nhưng chưa có tuyến nào khai thác: không tính giá/lộ trình/giờ tàu được, trả lý do rõ ràng
     * kèm tuyến và năm dự kiến. Ga chưa gắn tuyến nào thì để các hàm phía sau tự xử lý như trước.
     */
    private Optional<Map<String, Object>> notOperating(Station station, String argument) {
        List<LineStation> lines = lineStations.findByStationId(station.getId());
        boolean served = station.getStatus() == null || station.getStatus() == StationStatus.ACTIVE;
        if (served && (lines.isEmpty() || lines.stream()
                .map(lineStation -> lineStation.getLine().getStatus())
                .anyMatch(status -> status == null || status == MetroLineStatus.ACTIVE))) {
            return Optional.empty();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "STATION_NOT_OPERATING");
        result.put("argument", argument);
        result.put("station", station.getNameStation());
        result.put("message", "Ga này chưa được khai thác nên chưa có giá vé, lộ trình hay giờ tàu.");
        result.put("lines", lines.stream().map(LineStation::getLine).distinct().map(line -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", line.getNameLine());
            item.put("number", lineNumberOf(line).toUpperCase(Locale.ROOT));
            item.putAll(lineState(line));
            return item;
        }).toList());
        return Optional.of(result);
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
    /** Cách tra ga đang chạy thật khi thử nghiệm độ chính xác tắt: bỏ dấu, khớp mã, tên đúng, rồi tên chứa đủ từ. */
    private List<Station> legacyFindStations(String name) {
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
                .filter(station -> List.of(stripStationPrefix(normalize(station.getNameStation())).split(" "))
                        .containsAll(words))
                .sorted(Comparator.comparing(station -> normalize(station.getNameStation()).length()))
                .limit(MAX_STATION_MATCHES)
                .toList();
    }

    List<Station> findStations(String name) {
        if (!accuracyEnabled) {
            return legacyFindStations(name);
        }
        String codeQuery = stripStationPrefix(normalize(name));
        String query = stripStationPrefix(ChatText.placeKey(name));
        if (query.isBlank() || codeQuery.isBlank()) {
            return List.of();
        }
        List<Station> all = stations.findAll();
        List<Station> byCode = all.stream()
                .filter(station -> station.getCode() != null && normalize(station.getCode()).equals(codeQuery))
                .toList();
        if (!byCode.isEmpty()) {
            return byCode.subList(0, 1);
        }
        Map<Station, List<String>> keys = new LinkedHashMap<>();
        for (Station station : all) {
            keys.put(station, List.of(stripStationPrefix(ChatText.placeKey(station.getNameStation())).split(" ")));
        }
        List<Station> exact = all.stream()
                .filter(station -> String.join(" ", keys.get(station)).equals(query))
                .toList();
        if (!exact.isEmpty()) {
            return exact.subList(0, 1);
        }
        List<String> words = List.of(query.split(" "));
        Comparator<Station> shortestName = Comparator.comparing(station -> normalize(station.getNameStation()).length());
        List<Station> containing = all.stream()
                .filter(station -> keys.get(station).containsAll(words))
                .sorted(shortestName)
                .limit(MAX_STATION_MATCHES)
                .toList();
        if (!containing.isEmpty()) {
            return containing;
        }
        // Gõ sai một-hai ký tự ("ben thanhh", "suoi tieen"): so gần đúng từng từ.
        return all.stream()
                .filter(station -> ChatText.coversFuzzy(keys.get(station), words))
                .sorted(shortestName)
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

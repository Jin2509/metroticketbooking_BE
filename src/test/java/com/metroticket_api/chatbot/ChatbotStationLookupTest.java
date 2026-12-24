package com.metroticket_api.chatbot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.external.MapItem;
import com.metroticket_api.external.bus.BusService;
import com.metroticket_api.external.facility.FacilityCategory;
import com.metroticket_api.external.facility.FacilityDto;
import com.metroticket_api.external.facility.FacilityService;
import com.metroticket_api.external.facility.GeoapifyGeocodingClient;
import com.metroticket_api.external.facility.GeoapifyGeocodingClient.PlaceCandidate;
import com.metroticket_api.loyalty.LoyaltyService;
import com.metroticket_api.metro.announcement.AnnouncementService;
import com.metroticket_api.metro.common.StationStatus;
import com.metroticket_api.metro.line.MetroLine;
import com.metroticket_api.metro.line.MetroLineRepository;
import com.metroticket_api.metro.map.MapService;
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
import tools.jackson.databind.ObjectMapper;

/** Tra ga trong chatbot: không phân biệt dấu, hỏi lại khi trùng tên, đủ tuyến ở ga trung chuyển, điểm bản đồ. */
class ChatbotStationLookupTest {

    private final ObjectMapper json = new ObjectMapper();
    private StationRepository stations;
    private LineStationRepository lineStations;
    private TrainPositionService trainPositions;
    private FacilityService facilities;
    private BusService buses;
    private GeoapifyGeocodingClient geocoding;
    private ChatbotTools tools;

    private final Station benThanh = station(1L, "BT", "Bến Thành", 10.7725, 106.6980);
    private final Station thuDuc = station(2L, "TD", "Thủ Đức", 10.8460, 106.7720);
    private final Station thuThiem = station(3L, "TT", "Thủ Thiêm", 10.7870, 106.7240);

    @BeforeEach
    void setUp() {
        stations = mock(StationRepository.class);
        lineStations = mock(LineStationRepository.class);
        trainPositions = mock(TrainPositionService.class);
        facilities = mock(FacilityService.class);
        buses = mock(BusService.class);
        geocoding = mock(GeoapifyGeocodingClient.class);
        when(stations.findAll()).thenReturn(List.of(benThanh, thuDuc, thuThiem));
        when(stations.findByStatus(StationStatus.ACTIVE)).thenReturn(List.of(benThanh, thuDuc, thuThiem));
        when(stations.findServedStations()).thenReturn(List.of(benThanh, thuDuc, thuThiem));
        tools = new ChatbotTools(mock(TicketProductService.class), mock(TicketRepository.class),
                mock(LoyaltyService.class), stations, lineStations, mock(MapService.class), trainPositions,
                facilities, buses, mock(FareService.class), geocoding, mock(MetroLineRepository.class),
                mock(OperationConfigService.class), mock(AnnouncementService.class),
                mock(PlatformTransactionManager.class));
    }

    @Test
    void findsStationWithoutDiacriticsAndWithStationPrefix() {
        assertThat(tools.findStations("ga ben thanh")).containsExactly(benThanh);
        assertThat(tools.findStations("Trạm BẾN THÀNH")).containsExactly(benThanh);
        assertThat(tools.findStations("bt")).containsExactly(benThanh);
        assertThat(tools.findStations("ga")).isEmpty();
    }

    @Test
    void ambiguousStationNameAsksUserToChooseInsteadOfPickingTheFirst() throws Exception {
        Map<?, ?> result = result(tools.execute("get_next_trains", json.readTree("{\"station\":\"Thủ\"}"), null));

        assertThat(result.get("status")).isEqualTo("NEEDS_CLARIFICATION");
        assertThat((List<?>) result.get("stations")).hasSize(2);
    }

    @Test
    void interchangeStationReturnsArrivalsForEveryLine() throws Exception {
        LineStation line1 = lineStation("L1");
        LineStation line2 = lineStation("L2");
        when(lineStations.findByStationId(1L)).thenReturn(List.of(line1, line2));

        Map<String, Object> response = tools.execute("get_next_trains",
                json.readTree("{\"station\":\"Bến Thành\"}"), null);

        Map<?, ?> byLine = (Map<?, ?>) result(response).get("arrivalsByLine");
        List<Object> lineCodes = new java.util.ArrayList<>(byLine.keySet());
        assertThat(lineCodes).containsExactly("L1", "L2");
        org.mockito.Mockito.verify(trainPositions).getArrivals("L1", "BT", 3);
        org.mockito.Mockito.verify(trainPositions).getArrivals("L2", "BT", 3);
        assertThat(mapItems(response)).extracting(MapItem::key).containsExactly("STATION:BT");
    }

    @Test
    void nearbyPlacesKeepsFacilitiesWhenBusSourceFailsAndReturnsMapItems() throws Exception {
        when(facilities.getNearbyFacilities(eq(1L), any(), anyInt())).thenReturn(List.of(new FacilityDto(
                "place-1", "FACILITY:place-1", "Cafe A", FacilityCategory.FOOD, "catering.cafe",
                new BigDecimal("10.773"), new BigDecimal("106.698"), 60.0, "1 Lê Lợi", "GEOAPIFY")));
        when(buses.getNearbyStops(eq(1L), anyDouble(), anyInt()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "down"));

        Map<String, Object> response = tools.execute("get_nearby_places",
                json.readTree("{\"station\":\"Bến Thành\"}"), null);

        Map<?, ?> result = result(response);
        assertThat(result.get("busStops")).isEqualTo("UNAVAILABLE");
        assertThat((List<?>) result.get("facilities")).hasSize(1);
        assertThat(mapItems(response)).extracting(MapItem::key)
                .containsExactly("STATION:BT", "FACILITY:place-1");
    }

    @Test
    void nearDuplicateGeocodingResultsAreNotTreatedAsAmbiguous() throws Exception {
        when(geocoding.search("Chợ Bến Thành")).thenReturn(List.of(
                new PlaceCandidate("Chợ Bến Thành", "Chợ Bến Thành, Quận 1", new BigDecimal("10.7721"),
                        new BigDecimal("106.6983"), 0.7),
                new PlaceCandidate("Chợ Bến Thành", "Chợ Bến Thành, Lê Lợi", new BigDecimal("10.7726"),
                        new BigDecimal("106.6987"), 0.65)));

        Map<String, Object> response = tools.execute("find_place_and_nearest_stations",
                json.readTree("{\"place_name\":\"Chợ Bến Thành\"}"), null);

        assertThat(result(response).get("status")).isEqualTo("RESOLVED");
        assertThat(result(response).containsKey(ChatbotTools.MAP_ITEMS_KEY)).isFalse();
        assertThat(mapItems(response)).extracting(MapItem::type)
                .startsWith(MapItem.Type.PLACE, MapItem.Type.STATION);
    }

    private static Map<?, ?> result(Map<String, Object> response) {
        return (Map<?, ?>) response.get("result");
    }

    @SuppressWarnings("unchecked")
    private static List<MapItem> mapItems(Map<String, Object> response) {
        return (List<MapItem>) response.get(ChatbotTools.MAP_ITEMS_KEY);
    }

    private static LineStation lineStation(String code) {
        MetroLine line = mock(MetroLine.class);
        when(line.getCode()).thenReturn(code);
        LineStation lineStation = mock(LineStation.class);
        when(lineStation.getLine()).thenReturn(line);
        return lineStation;
    }

    private static Station station(Long id, String code, String name, double lat, double lon) {
        Station station = mock(Station.class);
        when(station.getId()).thenReturn(id);
        when(station.getCode()).thenReturn(code);
        when(station.getNameStation()).thenReturn(name);
        when(station.getLatitude()).thenReturn(BigDecimal.valueOf(lat));
        when(station.getLongitude()).thenReturn(BigDecimal.valueOf(lon));
        when(station.getStatus()).thenReturn(StationStatus.ACTIVE);
        return station;
    }
}

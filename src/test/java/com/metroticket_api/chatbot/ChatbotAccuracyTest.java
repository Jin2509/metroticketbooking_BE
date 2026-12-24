package com.metroticket_api.chatbot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import com.metroticket_api.external.bus.BusService;
import com.metroticket_api.external.facility.FacilityService;
import com.metroticket_api.external.facility.GeoapifyGeocodingClient;
import com.metroticket_api.loyalty.LoyaltyService;
import com.metroticket_api.metro.announcement.AnnouncementService;
import com.metroticket_api.metro.common.MetroLineStatus;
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

import tools.jackson.databind.ObjectMapper;

/**
 * Độ chính xác tra cứu của chatbot: viết tắt và gõ sai tên ga, phân biệt tuyến 3A/3B, và trả lời đúng khi ga/tuyến
 * mới chỉ nằm trong quy hoạch (không tính giá vé, lộ trình cho ga chưa khai thác).
 */
class ChatbotAccuracyTest {

    private final ObjectMapper json = new ObjectMapper();
    private final MetroLine line1 = line("BTS-01", "1", "Bến Thành - Suối Tiên", MetroLineStatus.ACTIVE, 1, 2024);
    private final MetroLine line3a = line("BTS-03A", "3A", "Bến Thành - Tân Kiên", MetroLineStatus.PLANNED, 3, 2035);
    private final MetroLine line3b = line("BTS-03B", "3B", "Ngã sáu Cộng Hòa - Hiệp Bình Phước",
            MetroLineStatus.UNDER_CONSTRUCTION, 4, 2032);

    private final Station benThanh = station(1L, "ST001", "Bến Thành");
    private final Station suoiTien = station(2L, "ST014", "Bến xe Suối Tiên");
    private final Station dhqg = station(3L, "ST013", "Đại học Quốc gia");
    private final Station tanKien = station(4L, "L3A-10", "Tân Kiên");

    private StationRepository stations;
    private LineStationRepository lineStations;
    private MetroLineRepository metroLines;
    private FareService fares;
    private ChatbotTools tools;

    @BeforeEach
    void setUp() {
        stations = mock(StationRepository.class);
        lineStations = mock(LineStationRepository.class);
        metroLines = mock(MetroLineRepository.class);
        fares = mock(FareService.class);
        when(stations.findAll()).thenReturn(List.of(benThanh, suoiTien, dhqg, tanKien));
        when(lineStations.findByStationId(1L)).thenReturn(List.of(on(line1, benThanh), on(line3a, benThanh)));
        when(lineStations.findByStationId(2L)).thenReturn(List.of(on(line1, suoiTien)));
        when(lineStations.findByStationId(3L)).thenReturn(List.of(on(line1, dhqg)));
        when(lineStations.findByStationId(4L)).thenReturn(List.of(on(line3a, tanKien)));
        when(metroLines.findByCode(any())).thenReturn(Optional.empty());
        when(metroLines.findAll(PageRequest.of(0, 100))).thenReturn(new PageImpl<>(List.of(line1, line3a, line3b)));
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenReturn(mock(TransactionStatus.class));
        tools = new ChatbotTools(mock(TicketProductService.class), mock(TicketRepository.class),
                mock(LoyaltyService.class), stations, lineStations, mock(MapService.class),
                mock(TrainPositionService.class), mock(FacilityService.class), mock(BusService.class), fares,
                mock(GeoapifyGeocodingClient.class), metroLines, mock(OperationConfigService.class),
                mock(AnnouncementService.class), transactions);
        tools.setAccuracyEnabled(true);
    }

    @Test
    void experimentIsOffByDefaultAndOperatingChecksStillApply() throws Exception {
        tools.setAccuracyEnabled(false);
        assertThat(tools.declarations()).extracting(declaration -> declaration.get("name"))
                .doesNotContain("get_metro_lines");
        assertThat(tools.findStations("ben thanhh")).isEmpty();
        assertThat(tools.findStations("ben thanh")).containsExactly(benThanh);
        assertThat(result(tools.execute("get_metro_lines", json.readTree("{}"), null)).get("status"))
                .isEqualTo("UNSUPPORTED_FUNCTION");
        Map<?, ?> fare = result(tools.execute("get_single_fare",
                json.readTree("{\"from_station\":\"Ben Thanh\",\"to_station\":\"Tan Kien\"}"), null));
        assertThat(fare.get("status")).isEqualTo("STATION_NOT_OPERATING");
    }

    @Test
    void understandsAbbreviationsAndSmallTyposInStationNames() {
        assertThat(tools.findStations("bx suoi tien")).containsExactly(suoiTien);
        assertThat(tools.findStations("ĐHQG")).containsExactly(dhqg);
        assertThat(tools.findStations("ga dh quoc gia")).containsExactly(dhqg);
        assertThat(tools.findStations("ben thanhh")).containsExactly(benThanh);
        assertThat(tools.findStations("suoi tieen")).containsExactly(suoiTien);
        assertThat(tools.findStations("ga thu thiem")).isEmpty();
    }

    @Test
    void fareToPlannedStationExplainsItIsNotOperatingInsteadOfQuotingAPrice() throws Exception {
        Map<?, ?> result = result(tools.execute("get_single_fare",
                json.readTree("{\"from_station\":\"Ben Thanh\",\"to_station\":\"Tan Kien\"}"), null));

        assertThat(result.get("status")).isEqualTo("STATION_NOT_OPERATING");
        assertThat(result.get("argument")).isEqualTo("to_station");
        assertThat(result.get("station")).isEqualTo("Tân Kiên");
        Map<?, ?> line = (Map<?, ?>) ((List<?>) result.get("lines")).get(0);
        assertThat(line.get("number")).isEqualTo("3A");
        assertThat(line.get("lineStatus")).isEqualTo("PLANNED");
        assertThat(line.get("expectedOpenYear")).isEqualTo(2035);
        verifyNoInteractions(fares);
    }

    @Test
    void interchangeWithAnOperatingLineStillCountsAsOperating() throws Exception {
        when(fares.quote(1L, 3L)).thenReturn(Optional.empty());
        Map<?, ?> result = result(tools.execute("get_single_fare",
                json.readTree("{\"from_station\":\"Ben Thanh\",\"to_station\":\"DHQG\"}"), null));

        assertThat(result.get("status")).isEqualTo("NO_ROUTE");
    }

    @Test
    void matchesLinesByNumberWithLetterSuffixAndAsksWhenOnlyTheNumberIsGiven() {
        assertThat(tools.lineMatches("tuyến 3A")).containsExactly(line3a);
        assertThat(tools.lineMatches("metro số 1")).containsExactly(line1);
        assertThat(tools.lineMatches("3b")).containsExactly(line3b);
        assertThat(tools.lineMatches("tuyen 3")).containsExactly(line3a, line3b);
        assertThat(tools.lineMatches("BTS-03A")).containsExactly(line3a);
        assertThat(tools.lineMatches("tuyến Bến Thành - Tân Kiên")).containsExactly(line3a);
        assertThat(tools.lineMatches("suoi tien")).containsExactly(line1);
    }

    @Test
    void scheduleOfPlannedLineReportsStatusAndExpectedYear() throws Exception {
        Map<?, ?> result = result(tools.execute("get_operation_schedule",
                json.readTree("{\"line_name\":\"tuyến 3B\"}"), null));

        assertThat(result.get("status")).isEqualTo("LINE_NOT_ACTIVE");
        assertThat(result.get("statusLabel")).isEqualTo("Đang xây dựng");
        assertThat(result.get("expectedOpenYear")).isEqualTo(2032);
    }

    @Test
    void masterPlanOverviewListsEveryLineWithItsStatus() throws Exception {
        Map<?, ?> result = result(tools.execute("get_metro_lines", json.readTree("{}"), null));

        assertThat(result.get("totalLines")).isEqualTo(3);
        assertThat(result.get("operatingLines")).isEqualTo(1L);
        List<?> lines = (List<?>) result.get("lines");
        assertThat(lines.stream().map(item -> (Object) ((Map<?, ?>) item).get("number")).toList())
                .containsExactly((Object) "1", "3A", "3B");
        assertThat(((Map<?, ?>) lines.get(0)).get("lineStatus")).isEqualTo("ACTIVE");
        assertThat(((Map<?, ?>) lines.get(0)).containsKey("expectedOpenYear")).isFalse();

        Map<?, ?> one = result(tools.execute("get_metro_lines", json.readTree("{\"line_name\":\"tuyen 3\"}"), null));
        assertThat(one.get("status")).isEqualTo("NEEDS_CLARIFICATION");
    }

    @Test
    void declaresTheMasterPlanTool() {
        assertThat(tools.declarations()).extracting(declaration -> declaration.get("name"))
                .contains("get_metro_lines");
    }

    private static Map<?, ?> result(Map<String, Object> response) {
        return (Map<?, ?>) response.get("result");
    }

    private static MetroLine line(String code, String number, String name, MetroLineStatus status, int order,
            int year) {
        MetroLine line = new MetroLine(code, name, null, null, status);
        line.setLineNumber(number);
        line.setDisplayOrder(order);
        line.setExpectedOpenYear(year);
        line.setPlannedStationCount(10);
        return line;
    }

    private static LineStation on(MetroLine line, Station station) {
        return new LineStation(line, station, 1, null, null, null);
    }

    private static Station station(Long id, String code, String name) {
        Station station = mock(Station.class);
        when(station.getId()).thenReturn(id);
        when(station.getCode()).thenReturn(code);
        when(station.getNameStation()).thenReturn(name);
        when(station.getLatitude()).thenReturn(BigDecimal.TEN);
        when(station.getLongitude()).thenReturn(BigDecimal.TEN);
        when(station.getStatus()).thenReturn(StationStatus.ACTIVE);
        return station;
    }
}

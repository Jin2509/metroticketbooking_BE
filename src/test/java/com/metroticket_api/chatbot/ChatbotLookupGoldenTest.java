package com.metroticket_api.chatbot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Bộ đánh giá tra ga/tuyến trên dữ liệu quy hoạch thật (ml_overcrowded_station/configs/stations.csv, lines.csv):
 * mỗi dòng trong {@code chatbot-ml/eval/golden/lookup_D3.jsonl} là một cách người dùng gõ (không dấu, viết tắt, sai
 * chính tả, số tuyến 3A/3B) và kết quả mong đợi. Thêm câu khó vào file đó khi chatbot tra sai trên thực tế.
 *
 * <p>Bộ này đánh giá thử nghiệm nâng độ chính xác (cờ {@code app.chatbot.accuracy.enabled}, mặc định tắt trên
 * backend thật). {@link #reportsBaselineAgainstExperiment()} in số ca đạt của cách đang chạy thật và của thử nghiệm,
 * làm căn cứ quyết định có bật cờ hay không.
 */
class ChatbotLookupGoldenTest {

    private static final Path ML = Path.of("chatbot-ml");
    private static final Path MASTER_PLAN = Path.of("ml_overcrowded_station/configs");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OPERATING_PROBE = "Thủ Đức";
    private static ChatbotTools tools;

    @BeforeAll
    static void loadMasterPlan() throws IOException {
        Map<String, MetroLine> lines = new LinkedHashMap<>();
        for (Map<String, String> row : csv(MASTER_PLAN.resolve("lines.csv"))) {
            MetroLine line = new MetroLine(row.get("code"), row.get("name"), null, null,
                    MetroLineStatus.valueOf(row.get("status")));
            line.setLineNumber(row.get("line_number"));
            if (!row.get("expected_open_year").isBlank()) {
                line.setExpectedOpenYear(Integer.valueOf(row.get("expected_open_year")));
            }
            lines.put(line.getCode(), line);
        }
        List<Station> stations = new ArrayList<>();
        Map<Long, List<LineStation>> byStation = new HashMap<>();
        long id = 1;
        for (Map<String, String> row : csv(MASTER_PLAN.resolve("stations.csv"))) {
            Station station = mock(Station.class);
            long stationId = id++;
            when(station.getId()).thenReturn(stationId);
            when(station.getCode()).thenReturn(row.get("code"));
            when(station.getNameStation()).thenReturn(row.get("name"));
            when(station.getLatitude()).thenReturn(new BigDecimal(row.get("lat")));
            when(station.getLongitude()).thenReturn(new BigDecimal(row.get("lon")));
            when(station.getStatus()).thenReturn(StationStatus.ACTIVE);
            stations.add(station);
            List<LineStation> served = new ArrayList<>();
            for (String code : row.get("lines").split(";")) {
                if (lines.containsKey(code)) {
                    served.add(new LineStation(lines.get(code), station, 1, null, null, null));
                }
            }
            byStation.put(stationId, served);
        }

        StationRepository stationRepository = mock(StationRepository.class);
        when(stationRepository.findAll()).thenReturn(stations);
        LineStationRepository lineStations = mock(LineStationRepository.class);
        byStation.forEach((stationId, served) -> when(lineStations.findByStationId(stationId)).thenReturn(served));
        MetroLineRepository metroLines = mock(MetroLineRepository.class);
        when(metroLines.findByCode(any())).thenAnswer(call -> Optional.ofNullable(lines.get(call.<String>getArgument(0))));
        when(metroLines.findAll(PageRequest.of(0, 100))).thenReturn(new PageImpl<>(List.copyOf(lines.values())));
        when(metroLines.findByNameLineContainingIgnoreCase(any(), any())).thenAnswer(call -> new PageImpl<>(
                lines.values().stream().filter(line -> line.getNameLine().toLowerCase(java.util.Locale.ROOT)
                        .contains(call.<String>getArgument(0).toLowerCase(java.util.Locale.ROOT))).limit(3).toList()));
        FareService fares = mock(FareService.class);
        when(fares.quote(any(Long.class), any(Long.class))).thenReturn(Optional.empty());
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenReturn(mock(TransactionStatus.class));
        tools = new ChatbotTools(mock(TicketProductService.class), mock(TicketRepository.class),
                mock(LoyaltyService.class), stationRepository, lineStations, mock(MapService.class),
                mock(TrainPositionService.class), mock(FacilityService.class), mock(BusService.class), fares,
                mock(GeoapifyGeocodingClient.class), metroLines, mock(OperationConfigService.class),
                mock(AnnouncementService.class), transactions);
        tools.setAccuracyEnabled(true);
    }

    static Stream<JsonNode> cases() throws IOException {
        return Files.readAllLines(ML.resolve("eval/golden/lookup_D3.jsonl"), StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isBlank())
                .map(JSON::readTree);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void resolvesAsExpected(JsonNode example) {
        assertThat(actual(example)).as("%s \"%s\"", example.path("id").asString(), example.path("query").asString())
                .isEqualTo(expected(example));
    }

    /** Cách đang chạy thật (cờ tắt) và thử nghiệm (cờ bật) trên cùng bộ ca; ga chưa khai thác phải đúng ở cả hai. */
    @Test
    void reportsBaselineAgainstExperiment() throws IOException {
        List<JsonNode> examples = cases().toList();
        try {
            tools.setAccuracyEnabled(false);
            long baseline = examples.stream().filter(example -> actual(example).equals(expected(example))).count();
            assertThat(examples.stream().filter(example -> example.path("kind").asString().equals("operating")))
                    .allMatch(example -> actual(example).equals(expected(example)));
            tools.setAccuracyEnabled(true);
            long experiment = examples.stream().filter(example -> actual(example).equals(expected(example))).count();
            System.out.printf("lookup_D3: đang chạy thật %d/%d, thử nghiệm %d/%d%n",
                    baseline, examples.size(), experiment, examples.size());
            assertThat(experiment).isGreaterThanOrEqualTo(baseline);
        } finally {
            tools.setAccuracyEnabled(true);
        }
    }

    private static List<String> expected(JsonNode example) {
        List<String> expected = new ArrayList<>();
        example.path("expect").forEach(node -> expected.add(node.asString()));
        return expected;
    }

    private static List<String> actual(JsonNode example) {
        String query = example.path("query").asString();
        return switch (example.path("kind").asString()) {
            case "station" -> tools.findStations(query).stream().map(Station::getCode).toList();
            case "line" -> tools.lineMatches(query).stream().map(MetroLine::getCode).toList();
            case "operating" -> List.of(operatingStatus(query));
            default -> throw new IllegalArgumentException("Unknown kind in golden file: " + example);
        };
    }

    private static String operatingStatus(String station) {
        Map<String, Object> response = tools.execute("get_single_fare",
                JSON.valueToTree(Map.of("from_station", station, "to_station", OPERATING_PROBE)), null);
        Object status = ((Map<?, ?>) response.get("result")).get("status");
        return "STATION_NOT_OPERATING".equals(status) ? "STATION_NOT_OPERATING" : "OPERATING";
    }

    private static List<Map<String, String>> csv(Path file) throws IOException {
        List<String> rows = Files.readAllLines(file, StandardCharsets.UTF_8);
        String[] header = rows.get(0).split(",", -1);
        List<Map<String, String>> result = new ArrayList<>();
        for (String row : rows.subList(1, rows.size())) {
            if (row.isBlank()) {
                continue;
            }
            String[] cells = row.split(",", -1);
            Map<String, String> record = new HashMap<>();
            for (int i = 0; i < header.length; i++) {
                record.put(header[i], i < cells.length ? cells[i] : "");
            }
            result.add(record);
        }
        return result;
    }
}

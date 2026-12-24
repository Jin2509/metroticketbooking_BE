package com.metroticket_api.metro.line;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.metro.announcement.AnnouncementRepository;
import com.metroticket_api.metro.common.MetroLineStatus;
import com.metroticket_api.metro.common.StationStatus;
import com.metroticket_api.metro.line.MetroLineDtos.CreateLineRequest;
import com.metroticket_api.metro.line.MetroLineDtos.UpdateLineStatusRequest;
import com.metroticket_api.metro.map.MapDtos;
import com.metroticket_api.metro.map.MapDtos.MasterPlanLine;
import com.metroticket_api.metro.map.MapDtos.MasterPlanResponse;
import com.metroticket_api.metro.map.MapDtos.MasterPlanStation;
import com.metroticket_api.metro.map.MapService;
import com.metroticket_api.metro.operation.OperationConfigRepository;
import com.metroticket_api.metro.station.LineStation;
import com.metroticket_api.metro.station.LineStationRepository;
import com.metroticket_api.metro.station.LineTransferRepository;
import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.train.TrainRepository;

/** Tuyến quy hoạch: tạo mặc định PLANNED, admin đưa vào khai thác, sơ đồ tổng quát tô xanh/đỏ. */
class MetroLineMasterPlanTest {

    private final MetroLineRepository lines = mock(MetroLineRepository.class);
    private final LineStationRepository lineStations = mock(LineStationRepository.class);
    private final LineTransferRepository transfers = mock(LineTransferRepository.class);
    private final OperationConfigRepository configs = mock(OperationConfigRepository.class);
    private final TrainRepository trains = mock(TrainRepository.class);
    // 2026-12-20 18:00 UTC = 2026-12-21 giờ Việt Nam
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-20T18:00:00Z"), ZoneOffset.UTC);
    private final MetroLineService service = new MetroLineService(lines, lineStations, transfers, configs, trains,
            mock(AnnouncementRepository.class), mock(AuditLogService.class), clock);

    private MetroLine line1;
    private MetroLine line3a;

    @BeforeEach
    void setUp() {
        when(lines.save(any(MetroLine.class))).thenAnswer(inv -> inv.getArgument(0));
        line1 = line(1L, "BTS-01", MetroLineStatus.ACTIVE, 1);
        line3a = line(3L, "BTS-03A", MetroLineStatus.PLANNED, 3);
        line3a.setPlannedLengthKm(new BigDecimal("19.80"));
        when(lines.findById(3L)).thenReturn(Optional.of(line3a));
    }

    @Test
    void newLineDefaultsToPlannedAndCannotStartActive() {
        when(lines.findByCode(any())).thenReturn(Optional.empty());
        var created = service.create(new CreateLineRequest("BTS-07", "Tuyến mới", null, null, null,
                "7", 9, null, null, 2040, null));
        assertThat(created.status()).isEqualTo(MetroLineStatus.PLANNED);
        assertThat(created.operating()).isFalse();
        assertThat(created.lineNumber()).isEqualTo("7");

        assertThatThrownBy(() -> service.create(new CreateLineRequest("BTS-08", "Tuyến 8", null, null,
                MetroLineStatus.ACTIVE, null, null, null, null, null, null)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void activatingPlannedLineNeedsStationsAndRecordsOpeningDate() {
        when(lineStations.countByLineId(3L)).thenReturn(1L);
        assertThatThrownBy(() -> service.updateStatus(3L, new UpdateLineStatusRequest(MetroLineStatus.ACTIVE)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("ít nhất 2 ga");

        when(lineStations.countByLineId(3L)).thenReturn(10L);
        var opened = service.updateStatus(3L, new UpdateLineStatusRequest(MetroLineStatus.ACTIVE));
        assertThat(opened.operating()).isTrue();
        assertThat(opened.openedAt()).isEqualTo(LocalDate.of(2026, 12, 21));
    }

    @Test
    void masterPlanListsEveryLineGreenWhenOperatingRedOtherwise() {
        Station benThanh = station(1L, "ST001", 10.7709, 106.6977);
        Station nhaHat = station(2L, "ST002", 10.7752, 106.7018);
        Station phamNguLao = station(3L, "L3A-02", 10.7680, 106.6935);
        when(lines.findAll()).thenReturn(List.of(line3a, line1));
        when(lineStations.findAllWithLineAndStation()).thenReturn(List.of(
                new LineStation(line1, benThanh, 1, BigDecimal.ZERO, 0, 30),
                new LineStation(line1, nhaHat, 2, new BigDecimal("0.700"), 42, 30),
                new LineStation(line3a, benThanh, 1, BigDecimal.ZERO, 0, 30),
                new LineStation(line3a, phamNguLao, 2, new BigDecimal("0.500"), 30, 30)));
        when(transfers.findAllWithRefs()).thenReturn(List.of());

        MasterPlanResponse plan = new MapService(lines, lineStations, transfers).masterPlan();

        assertThat(plan.lines()).extracting(MasterPlanLine::code).containsExactly("BTS-01", "BTS-03A");
        assertThat(plan.lines()).extracting(MasterPlanLine::statusColorHex)
                .containsExactly(MapDtos.OPERATING_COLOR, MapDtos.NOT_OPERATING_COLOR);
        assertThat(plan.summary().operatingLines()).isEqualTo(1);
        assertThat(plan.summary().notOperatingLines()).isEqualTo(1);
        assertThat(plan.summary().notOperatingLengthKm()).isEqualByComparingTo("19.80");
        assertThat(plan.stations()).filteredOn(MasterPlanStation::operating)
                .extracting(MasterPlanStation::code).containsExactly("ST001", "ST002");
    }

    private static MetroLine line(Long id, String code, MetroLineStatus status, int order) {
        MetroLine line = new MetroLine(code, code, "#000000", null, status);
        ReflectionTestUtils.setField(line, "id", id);
        line.setDisplayOrder(order);
        return line;
    }

    private static Station station(Long id, String code, double lat, double lng) {
        Station s = new Station(code, code, BigDecimal.valueOf(lat), BigDecimal.valueOf(lng), null, null, null,
                false, StationStatus.ACTIVE);
        ReflectionTestUtils.setField(s, "id", id);
        return s;
    }
}

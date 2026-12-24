package com.metroticket_api.metro.map;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import com.metroticket_api.metro.common.MetroLineStatus;
import com.metroticket_api.metro.common.StationStatus;
import com.metroticket_api.metro.common.TransferStatus;

public class MapDtos {

    /** Một ga trên một tuyến, kèm luỹ kế khoảng cách/thời gian từ ga đầu tuyến. */
    public record MapLineStop(Long stationId, String stationCode, String stationName, int order,
            double latitude, double longitude, StationStatus status, BigDecimal distanceFromPrevKm,
            int travelTimeFromPrevSeconds, int dwellTimeSeconds, BigDecimal cumulativeDistanceKm,
            long cumulativeTimeSeconds) {
    }

    public record MapLine(Long id, String code, String name, String colorHex, MetroLineStatus status,
            int stationCount, BigDecimal totalDistanceKm, long endToEndTimeSeconds, List<MapLineStop> stops) {
    }

    public record MapStation(Long id, String code, String name, double latitude, double longitude,
            StationStatus status, boolean interchange, String district, List<String> lineCodes) {
    }

    public record MapTransfer(Long stationId, String stationCode, Long fromLineId, String fromLineCode,
            Long toLineId, String toLineCode, int transferTimeMinutes, TransferStatus status) {
    }

    public record NetworkResponse(List<MapLine> lines, List<MapStation> stations, List<MapTransfer> transfers) {
    }

    // ---------- Sơ đồ tổng quát quy hoạch ----------

    /** Màu tuyến trên sơ đồ tổng quát: xanh = đang khai thác, đỏ = chưa khai thác (quy hoạch/xây dựng/ngừng). */
    public static final String OPERATING_COLOR = "#22C55E";
    public static final String NOT_OPERATING_COLOR = "#EF4444";

    public record MasterPlanLine(Long id, String code, String lineNumber, String name, String colorHex,
            MetroLineStatus status, boolean operating, String statusColorHex, Integer displayOrder,
            BigDecimal plannedLengthKm, Integer plannedStationCount, Integer expectedOpenYear, LocalDate openedAt,
            int stationCount, BigDecimal totalDistanceKm, List<MapLineStop> stops) {
    }

    /** {@code operating}: ga nằm trên ít nhất một tuyến đang khai thác (khách đi được). */
    public record MasterPlanStation(Long id, String code, String name, double latitude, double longitude,
            StationStatus status, boolean interchange, boolean operating, String district, List<String> lineCodes,
            List<String> operatingLineCodes) {
    }

    public record MasterPlanSummary(int totalLines, int operatingLines, int notOperatingLines,
            BigDecimal operatingLengthKm, BigDecimal notOperatingLengthKm, int totalStations, int operatingStations) {
    }

    public record MasterPlanResponse(List<MasterPlanLine> lines, List<MasterPlanStation> stations,
            List<MapTransfer> transfers, MasterPlanSummary summary, String operatingColorHex,
            String notOperatingColorHex) {
    }
}

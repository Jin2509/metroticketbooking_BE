package com.metroticket_api.metro.train;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.metro.common.MetroLineStatus;
import com.metroticket_api.metro.common.OperationConfigStatus;
import com.metroticket_api.metro.line.MetroLine;
import com.metroticket_api.metro.line.MetroLineRepository;
import com.metroticket_api.metro.operation.OperationConfig;
import com.metroticket_api.metro.operation.OperationConfigRepository;
import com.metroticket_api.metro.station.LineStation;
import com.metroticket_api.metro.station.LineStationRepository;

/**
 * Mô phỏng vị trí tàu theo cấu hình vận hành ACTIVE của tuyến (không lưu trạng thái, tính từ đồng hồ).
 *
 * <p>Một vòng (cycle) = chiều đi + quay đầu ở ga cuối + chiều về + quay đầu ở ga đầu.</p>
 *
 * <ul>
 *   <li>Xuất bến lần lượt: tàu ở slot i rời ga đầu lần đầu lúc start_time + i × headway, trước đó còn ở depot
 *       (không hiện trên bản đồ).</li>
 *   <li>Nếu số slot × headway dài hơn một vòng, tàu chờ thêm ở ga đầu để giữ đúng giãn cách.</li>
 *   <li>Đóng ca: sau end_time không xuất bến chuyến mới, chuyến đang chạy vẫn đi hết tới ga cuối rồi mới
 *       về depot.</li>
 *   <li>Slot là N tàu đầu tiên theo mã. Tàu trong slot bị hỏng/bảo trì thì tàu dự bị thế chỗ; hết dự bị thì
 *       slot để trống, các tàu khác giữ nguyên giờ.</li>
 *   <li>Giữa hai ga tàu tăng tốc rồi hãm dần (smoothstep), thời gian đoạn co giãn theo tỉ lệ travel_time để
 *       tổng chiều đi đúng bằng running_time_minutes.</li>
 *   <li>Tuyến không ACTIVE → không có tàu.</li>
 * </ul>
 */
@Service
public class TrainPositionService {

    static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final long DAY_SECONDS = 24L * 60 * 60;

    private final OperationConfigRepository configs;
    private final MetroLineRepository lines;
    private final TrainRepository trains;
    private final LineStationRepository lineStations;
    private final Clock clock;

    public TrainPositionService(OperationConfigRepository configs, MetroLineRepository lines, TrainRepository trains,
            LineStationRepository lineStations, Clock clock) {
        this.configs = configs;
        this.lines = lines;
        this.trains = trains;
        this.lineStations = lineStations;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<TrainPositionResponse> getPositions(Long lineId) {
        MetroLine line = lines.findById(lineId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến"));
        Optional<Simulation> simulation = prepare(line, clock.instant());
        if (simulation.isEmpty()) {
            return List.of();
        }
        Simulation sim = simulation.get();
        List<TrainPositionResponse> positions = new ArrayList<>(sim.slots().size());
        for (int i = 0; i < sim.slots().size(); i++) {
            Train train = sim.slots().get(i);
            if (train == null) {
                continue;
            }
            long sinceFirstDeparture = sim.elapsedSeconds() - i * sim.headwaySeconds();
            if (sinceFirstDeparture < 0) {
                continue; // chưa xuất bến
            }
            long offset = sinceFirstDeparture % sim.cycleSeconds();
            long legStart = sim.elapsedSeconds() - offset + (offset < sim.inboundOffset() ? 0 : sim.inboundOffset());
            if (legStart >= sim.serviceSeconds()) {
                continue; // đã xong chuyến cuối, về depot
            }
            positions.add(simulatePosition(train, line, sim.route(), sim.cycle(), offset));
        }
        return positions;
    }

    /**
     * Các chuyến sắp rời ga theo từng hướng, tính từ cùng mô hình với {@link #getPositions(Long)} nên khớp với
     * vị trí tàu hiển thị trên bản đồ.
     */
    @Transactional(readOnly = true)
    public StationArrivalsResponse getArrivals(String lineCode, String stationCode, int limitPerDirection) {
        MetroLine line = lines.findByCode(lineCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến"));
        int limit = Math.clamp(limitPerDirection, 1, 20);
        Instant now = clock.instant();
        List<LineStation> route = lineStations.findByLineIdOrderByStationOrderAsc(line.getId());
        LineStation target = route.stream()
                .filter(ls -> ls.getStation().getCode().equalsIgnoreCase(stationCode))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Ga không thuộc tuyến " + line.getCode()));

        Optional<Simulation> simulation = prepare(line, now);
        if (simulation.isEmpty()) {
            return new StationArrivalsResponse(line.getCode(), target.getStation().getCode(),
                    target.getStation().getNameStation(), now.toString(), false, List.of());
        }
        Simulation sim = simulation.get();

        // Các thời điểm (offset trong vòng) tàu rời ga target, kèm thời điểm tàu đã vào ga trước đó
        List<Departure> events = new ArrayList<>();
        long offset = 0;
        List<MotionStep> cycle = sim.cycle();
        for (int s = 0; s < cycle.size(); s++) {
            MotionStep step = cycle.get(s);
            if (step.movement() && sameStation(step.from(), target)) {
                MotionStep previous = cycle.get(Math.floorMod(s - 1, cycle.size()));
                long dwell = !previous.movement() && sameStation(previous.from(), target)
                        ? previous.durationSeconds()
                        : 0;
                events.add(new Departure(offset, dwell, step.outbound()));
            }
            offset += step.durationSeconds();
        }

        List<StationArrival> outbound = new ArrayList<>();
        List<StationArrival> inbound = new ArrayList<>();
        LineStation first = sim.route().get(0);
        LineStation last = sim.route().get(sim.route().size() - 1);
        for (int i = 0; i < sim.slots().size(); i++) {
            Train train = sim.slots().get(i);
            if (train == null) {
                continue;
            }
            for (Departure event : events) {
                long legOffset = event.outbound() ? 0 : sim.inboundOffset();
                List<StationArrival> bucket = event.outbound() ? outbound : inbound;
                LineStation headsign = event.outbound() ? last : first;
                int found = 0;
                // Duyệt từng vòng cho tới khi chuyến đó xuất bến sau giờ đóng ca
                for (long loop = i * sim.headwaySeconds(); loop + legOffset < sim.serviceSeconds() && found < limit;
                        loop += sim.cycleSeconds()) {
                    long departureIn = loop + event.offset() - sim.elapsedSeconds();
                    if (departureIn < 0) {
                        continue;
                    }
                    found++;
                    bucket.add(new StationArrival(
                            train.getCode(),
                            event.outbound() ? "OUTBOUND" : "INBOUND",
                            headsign.getStation().getCode(),
                            headsign.getStation().getNameStation(),
                            Math.max(0, departureIn - event.dwell()),
                            departureIn,
                            now.plusSeconds(departureIn).toString()));
                }
            }
        }
        Comparator<StationArrival> byDeparture = Comparator.comparingLong(StationArrival::departureInSec);
        List<StationArrival> result = new ArrayList<>();
        outbound.stream().sorted(byDeparture).limit(limit).forEach(result::add);
        inbound.stream().sorted(byDeparture).limit(limit).forEach(result::add);
        boolean inService = sim.elapsedSeconds() < sim.serviceSeconds() || !result.isEmpty();
        return new StationArrivalsResponse(line.getCode(), target.getStation().getCode(),
                target.getStation().getNameStation(), now.toString(), inService, result);
    }

    /** Rỗng khi tuyến không chạy (không ACTIVE, không còn tàu sẵn sàng). Ngoài giờ được lọc theo từng chuyến. */
    private Optional<Simulation> prepare(MetroLine line, Instant now) {
        if (line.getStatus() != MetroLineStatus.ACTIVE) {
            return Optional.empty();
        }
        Long lineId = line.getId();
        OperationConfig config = configs.findByLineIdAndStatus(lineId, OperationConfigStatus.ACTIVE).stream()
                .filter(candidate -> !candidate.getEffectiveFrom().isAfter(now))
                .filter(candidate -> candidate.getEffectiveTo() == null || candidate.getEffectiveTo().isAfter(now))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "Tuyến chưa có cấu hình vận hành ACTIVE đang hiệu lực"));

        if (config.getNumberOfTrains() == null || config.getNumberOfTrains() <= 0
                || config.getHeadwayMinutes() == null || config.getHeadwayMinutes() <= 0
                || config.getRunningTimeMinutes() == null || config.getRunningTimeMinutes() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cấu hình vận hành không hợp lệ để mô phỏng");
        }
        LocalTime start = config.getStartTime();
        LocalTime end = config.getEndTime();
        if (start.equals(end)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "start_time và end_time của cấu hình không tạo thành khung giờ vận hành hợp lệ");
        }

        List<LineStation> route = lineStations.findByLineIdOrderByStationOrderAsc(lineId);
        List<MotionStep> cycle = buildCycle(route, config);
        long cycleSeconds = cycle.stream().mapToLong(MotionStep::durationSeconds).sum();
        if (cycleSeconds <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Không thể mô phỏng lịch chạy của tuyến");
        }

        List<Train> slots = rosterSlots(trains.findByLineId(lineId), config.getNumberOfTrains());
        if (slots.stream().allMatch(Objects::isNull)) {
            return Optional.empty();
        }

        long headwaySeconds = config.getHeadwayMinutes() * 60L;
        long layover = slots.size() * headwaySeconds - cycleSeconds;
        if (layover > 0) {
            cycle.add(new MotionStep(route.get(0), route.get(0), false, true, layover));
            cycleSeconds += layover;
        }

        long inboundOffset = 0;
        for (MotionStep step : cycle) {
            if (step.movement() && !step.outbound()) {
                break;
            }
            inboundOffset += step.durationSeconds();
        }

        // Ngày vận hành bắt đầu từ lần start_time gần nhất đã qua (đúng cả khi ca chạy qua nửa đêm)
        long elapsed = Math.floorMod(
                (long) LocalTime.ofInstant(now, VIETNAM).toSecondOfDay() - start.toSecondOfDay(), DAY_SECONDS);
        long serviceSeconds = Math.floorMod((long) end.toSecondOfDay() - start.toSecondOfDay(), DAY_SECONDS);
        return Optional.of(new Simulation(route, cycle, cycleSeconds, inboundOffset, slots, elapsed,
                headwaySeconds, serviceSeconds));
    }

    /** Phần tử null = slot không có tàu nào chạy. */
    private static List<Train> rosterSlots(List<Train> fleet, int size) {
        List<Train> sorted = fleet.stream().sorted(Comparator.comparing(Train::getCode)).toList();
        int rostered = Math.min(size, sorted.size());
        Iterator<Train> spares = sorted.subList(rostered, sorted.size()).stream()
                .filter(TrainPositionService::isAvailable)
                .iterator();
        List<Train> slots = new ArrayList<>(rostered);
        for (Train train : sorted.subList(0, rostered)) {
            slots.add(isAvailable(train) ? train : spares.hasNext() ? spares.next() : null);
        }
        return slots;
    }

    private static boolean isAvailable(Train train) {
        return train.getStatus() != null && train.getStatus().isAvailableForService();
    }

    private List<MotionStep> buildCycle(List<LineStation> route, OperationConfig config) {
        if (route == null || route.size() < 2) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tuyến cần có ít nhất hai ga để mô phỏng");
        }

        int stationCount = route.size();
        long[] travelTimes = new long[stationCount];
        long[] dwellTimes = new long[stationCount];
        long totalTravelSeconds = 0;
        long intermediateDwellSeconds = 0;

        for (int i = 1; i < stationCount; i++) {
            Integer travelTime = route.get(i).getTravelTimeFromPrevSeconds();
            if (travelTime == null || travelTime <= 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Thiếu travel_time_from_prev_seconds hợp lệ trên tuyến");
            }
            travelTimes[i] = travelTime;
            totalTravelSeconds += travelTime;
        }
        for (int i = 1; i < stationCount - 1; i++) {
            Integer dwellTime = route.get(i).getDwellTimeSeconds();
            dwellTimes[i] = dwellTime == null ? 0 : dwellTime;
            if (dwellTimes[i] < 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "dwell_time_seconds không được âm");
            }
            intermediateDwellSeconds += dwellTimes[i];
        }

        long runningSeconds = config.getRunningTimeMinutes() * 60L;
        long movementBudget = runningSeconds - intermediateDwellSeconds;
        if (movementBudget < totalTravelSeconds || totalTravelSeconds <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "running_time_minutes không đủ cho thời gian chạy và dừng giữa các ga");
        }

        List<MotionStep> outbound = buildDirection(route, travelTimes, dwellTimes, movementBudget, totalTravelSeconds, true);
        List<MotionStep> inbound = buildDirection(route, travelTimes, dwellTimes, movementBudget, totalTravelSeconds, false);
        List<MotionStep> cycle = new ArrayList<>(outbound.size() + inbound.size() + 2);
        cycle.addAll(outbound);
        addTurnaround(cycle, route.get(stationCount - 1), config.getTurnaroundTimeMinutes(), false);
        cycle.addAll(inbound);
        addTurnaround(cycle, route.get(0), config.getTurnaroundTimeMinutes(), true);
        return cycle;
    }

    private List<MotionStep> buildDirection(List<LineStation> route, long[] travelTimes, long[] dwellTimes,
            long movementBudget, long totalTravelSeconds, boolean outbound) {
        List<MotionStep> steps = new ArrayList<>();
        int stationCount = route.size();
        long cumulativeTravel = 0;
        int edges = stationCount - 1;
        for (int edge = 0; edge < edges; edge++) {
            int fromIndex = outbound ? edge : stationCount - 1 - edge;
            int toIndex = outbound ? edge + 1 : stationCount - 2 - edge;
            int travelIndex = Math.max(fromIndex, toIndex);
            cumulativeTravel += travelTimes[travelIndex];
            long movementDuration = cumulativeTravel * movementBudget / totalTravelSeconds
                    - (cumulativeTravel - travelTimes[travelIndex]) * movementBudget / totalTravelSeconds;
            steps.add(new MotionStep(route.get(fromIndex), route.get(toIndex), true, outbound, movementDuration));
            if (edge < edges - 1 && dwellTimes[toIndex] > 0) {
                steps.add(new MotionStep(route.get(toIndex), route.get(toIndex), false, outbound, dwellTimes[toIndex]));
            }
        }
        return steps;
    }

    private void addTurnaround(List<MotionStep> cycle, LineStation station, Integer turnaroundMinutes,
            boolean outbound) {
        long seconds = turnaroundMinutes == null ? 0 : turnaroundMinutes * 60L;
        if (seconds > 0) {
            cycle.add(new MotionStep(station, station, false, outbound, seconds));
        }
    }

    private TrainPositionResponse simulatePosition(Train train, MetroLine line, List<LineStation> route,
            List<MotionStep> cycle, long phaseSeconds) {
        long remaining = phaseSeconds;
        int stepIndex = 0;
        while (stepIndex < cycle.size() - 1 && remaining >= cycle.get(stepIndex).durationSeconds()) {
            remaining -= cycle.get(stepIndex).durationSeconds();
            stepIndex++;
        }

        MotionStep step = cycle.get(stepIndex);
        MotionStep nextMove = step.movement() ? step : nextMovement(cycle, stepIndex);
        LineStation headsign = nextMove.outbound()
                ? route.get(route.size() - 1)
                : route.get(0);

        String status = step.movement()
                ? "RUNNING"
                : sameStation(step.from(), route.get(0)) || sameStation(step.from(), route.get(route.size() - 1))
                        ? "TURNAROUND"
                        : "DWELLING";
        double latitude;
        double longitude;
        long etaSeconds;
        if (step.movement()) {
            double progress = (double) remaining / step.durationSeconds();
            double fraction = progress * progress * (3 - 2 * progress);
            latitude = interpolate(step.from().getStation().getLatitude().doubleValue(),
                    step.to().getStation().getLatitude().doubleValue(), fraction);
            longitude = interpolate(step.from().getStation().getLongitude().doubleValue(),
                    step.to().getStation().getLongitude().doubleValue(), fraction);
            etaSeconds = step.durationSeconds() - remaining;
        } else {
            latitude = step.from().getStation().getLatitude().doubleValue();
            longitude = step.from().getStation().getLongitude().doubleValue();
            etaSeconds = step.durationSeconds() - remaining + nextMove.durationSeconds();
        }

        return new TrainPositionResponse(
                train.getCode(),
                line.getCode(),
                latitude,
                longitude,
                nextMove.to().getStation().getCode(),
                etaSeconds,
                status,
                headsign.getStation().getCode());
    }

    private MotionStep nextMovement(List<MotionStep> cycle, int stepIndex) {
        for (int offset = 1; offset <= cycle.size(); offset++) {
            MotionStep candidate = cycle.get((stepIndex + offset) % cycle.size());
            if (candidate.movement()) {
                return candidate;
            }
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Không tìm thấy ga kế tiếp trong lịch mô phỏng");
    }

    private static boolean sameStation(LineStation a, LineStation b) {
        return a.getStation().getCode().equalsIgnoreCase(b.getStation().getCode());
    }

    private double interpolate(double from, double to, double fraction) {
        return from + ((to - from) * fraction);
    }

    private record MotionStep(LineStation from, LineStation to, boolean movement, boolean outbound,
            long durationSeconds) {
    }

    private record Departure(long offset, long dwell, boolean outbound) {
    }

    private record Simulation(List<LineStation> route, List<MotionStep> cycle, long cycleSeconds, long inboundOffset,
            List<Train> slots, long elapsedSeconds, long headwaySeconds, long serviceSeconds) {
    }

    public record TrainPositionResponse(
            String trainId,
            String lineId,
            double lat,
            double lng,
            String nextStationId,
            long etaSec,
            String status,
            String headsignStationId) {
    }

    public record StationArrival(
            String trainId,
            String direction,
            String headsignStationId,
            String headsignStationName,
            long arrivalInSec,
            long departureInSec,
            String expectedDepartureAt) {
    }

    public record StationArrivalsResponse(
            String lineId,
            String stationId,
            String stationName,
            String generatedAt,
            boolean inService,
            List<StationArrival> arrivals) {
    }
}

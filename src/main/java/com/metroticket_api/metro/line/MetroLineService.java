package com.metroticket_api.metro.line;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.metro.announcement.AnnouncementRepository;
import com.metroticket_api.metro.common.MetroLineStatus;
import com.metroticket_api.metro.common.OperationConfigStatus;
import com.metroticket_api.metro.common.TrainStatus;
import com.metroticket_api.metro.operation.OperationConfigRepository;
import com.metroticket_api.metro.train.TrainRepository;
import com.metroticket_api.metro.common.SortGuard;
import com.metroticket_api.metro.line.MetroLineDtos.CreateLineRequest;
import com.metroticket_api.metro.line.MetroLineDtos.LineResponse;
import com.metroticket_api.metro.line.MetroLineDtos.UpdateLineRequest;
import com.metroticket_api.metro.line.MetroLineDtos.UpdateLineStatusRequest;
import com.metroticket_api.metro.station.LineStation;
import com.metroticket_api.metro.station.LineStationRepository;
import com.metroticket_api.metro.station.LineTransfer;
import com.metroticket_api.metro.station.LineTransferRepository;
import com.metroticket_api.metro.station.LineTransferDtos.LineTransferResponse;
import com.metroticket_api.metro.station.StationDtos.LineStationResponse;

/**
 * Service chứa toàn bộ logic nghiệp vụ cho việc quản lý tuyến Metro.
 *
 * <p>Các phương thức ở đây kiểm tra dữ liệu đầu vào, lấy dữ liệu từ repository, và chuẩn hóa response
 * để controller chỉ tập trung vào HTTP layer.</p>
 */
@Service
public class MetroLineService {

    private final MetroLineRepository lines;
    private final LineStationRepository lineStationRepository;
    private final LineTransferRepository lineTransferRepository;
    private final OperationConfigRepository operationConfigs;
    private final TrainRepository trains;
    private final AnnouncementRepository announcements;
    private final AuditLogService audit;
    private final Clock clock;

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Tuyến cần ít nhất 2 ga mới có thể đưa vào khai thác. */
    static final int MIN_STATIONS_TO_OPERATE = 2;

    /** Thứ tự trên sơ đồ tổng quát: display_order, tuyến chưa có thứ tự xếp cuối, rồi theo id. */
    public static final Comparator<MetroLine> DISPLAY_ORDER = Comparator
            .comparing(MetroLine::getDisplayOrder, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(MetroLine::getId, Comparator.nullsLast(Comparator.naturalOrder()));

    /** Các field client được phép truyền vào tham số sort của GET /lines. */
    public static final Set<String> SORTABLE_FIELDS = Set.of("id", "code", "nameLine", "status", "displayOrder", "createdAt", "updatedAt");

    public MetroLineService(MetroLineRepository lines,
            LineStationRepository lineStationRepository,
            LineTransferRepository lineTransferRepository,
            OperationConfigRepository operationConfigs,
            TrainRepository trains,
            AnnouncementRepository announcements,
            AuditLogService audit,
            Clock clock) {
        this.lines = lines;
        this.lineStationRepository = lineStationRepository;
        this.lineTransferRepository = lineTransferRepository;
        this.operationConfigs = operationConfigs;
        this.trains = trains;
        this.announcements = announcements;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * Lấy danh sách tuyến cho màn hình quản lý hoặc danh mục tuyến trên ứng dụng.
     * Các bộ lọc code (khớp chính xác, không phân biệt hoa thường), name (chứa chuỗi) và status được kết hợp với nhau (AND).
     */
    @Transactional(readOnly = true)
    public Page<LineResponse> list(String code, String name, MetroLineStatus status, Pageable pageable) {
        SortGuard.requireAllowed(pageable, SORTABLE_FIELDS);
        Specification<MetroLine> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (code != null && !code.isBlank()) {
                predicates.add(cb.equal(cb.lower(root.get("code")), code.trim().toLowerCase()));
            }
            if (name != null && !name.isBlank()) {
                predicates.add(cb.like(cb.lower(root.get("nameLine")), "%" + name.trim().toLowerCase() + "%"));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        return lines.findAll(spec, pageable).map(LineResponse::of);
    }

    /**
     * Lấy toàn bộ tuyến mà không phân trang để frontend dễ bind dropdown/select.
     */
    @Transactional(readOnly = true)
    public List<LineResponse> listAll() {
        return lines.findAll().stream().sorted(DISPLAY_ORDER).map(LineResponse::of).toList();
    }

    /**
     * Tìm tuyến theo ID; nếu không tồn tại thì raise 404 để controller trả về lỗi chuẩn cho client.
     */
    @Transactional(readOnly = true)
    public MetroLine getById(Long id) {
        return lines.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến"));
    }

    /**
     * Tạo tuyến mới với validation bắt buộc: mã tuyến không được trống, tên tuyến không được trống, mã không trùng.
     */
    @Transactional
    public LineResponse create(CreateLineRequest request) {
        if (request.code() == null || request.code().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mã tuyến không được để trống");
        }
        if (request.nameLine() == null || request.nameLine().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tên tuyến không được để trống");
        }
        String code = request.code().trim();
        if (lines.findByCode(code).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã tuyến đã tồn tại");
        }
        String colorHex = request.colorHex() == null || request.colorHex().isBlank() ? null : request.colorHex().trim();
        String description = request.description() == null || request.description().isBlank() ? null : request.description();
        // Tuyến mới mặc định nằm ở quy hoạch; muốn khai thác ngay thì tuyến phải có ga trước.
        MetroLineStatus status = request.status() == null ? MetroLineStatus.PLANNED : request.status();
        if (status.operating()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Tuyến mới chưa có ga nên không thể ở trạng thái ACTIVE. Hãy tạo ở quy hoạch, thêm ga rồi đưa vào khai thác");
        }
        MetroLine line = new MetroLine(code, request.nameLine().trim(), colorHex, description, status);
        line.setLineNumber(blankToNull(request.lineNumber()));
        line.setDisplayOrder(request.displayOrder());
        line.setPlannedLengthKm(request.plannedLengthKm());
        line.setPlannedStationCount(request.plannedStationCount());
        line.setExpectedOpenYear(request.expectedOpenYear());
        line.setPlanSource(blankToNull(request.planSource()));
        return LineResponse.of(lines.save(line));
    }

    /**
     * Cập nhật tuyến hiện có, giữ nguyên dữ liệu nếu client không gửi trường nào.
     * Dùng để sửa tên, màu, mô tả hoặc trạng thái hoạt động mà không phá vỡ bản ghi cũ.
     */
    @Transactional
    public LineResponse update(Long lineId, UpdateLineRequest request) {
        MetroLine line = getById(lineId);
        if (request.code() != null && !request.code().isBlank()) {
            String newCode = request.code().trim();
            lines.findByCode(newCode).ifPresent(existing -> {
                if (!existing.getId().equals(lineId)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã tuyến đã tồn tại");
                }
            });
            line.setCode(newCode);
        }
        if (request.nameLine() != null && !request.nameLine().isBlank()) {
            line.setNameLine(request.nameLine().trim());
        }
        // null = giữ nguyên; chuỗi rỗng = xóa giá trị.
        if (request.colorHex() != null) {
            line.setColorHex(request.colorHex().isBlank() ? null : request.colorHex().trim());
        }
        if (request.description() != null) {
            line.setDescription(request.description().isBlank() ? null : request.description());
        }
        if (request.lineNumber() != null) {
            line.setLineNumber(blankToNull(request.lineNumber()));
        }
        if (request.displayOrder() != null) {
            line.setDisplayOrder(request.displayOrder());
        }
        if (request.plannedLengthKm() != null) {
            line.setPlannedLengthKm(request.plannedLengthKm());
        }
        if (request.plannedStationCount() != null) {
            line.setPlannedStationCount(request.plannedStationCount());
        }
        if (request.expectedOpenYear() != null) {
            line.setExpectedOpenYear(request.expectedOpenYear());
        }
        if (request.planSource() != null) {
            line.setPlanSource(blankToNull(request.planSource()));
        }
        if (request.status() != null) {
            changeStatus(line, request.status());
        }
        return LineResponse.of(lines.save(line));
    }

    /**
     * Đổi trạng thái tuyến (website admin). Đưa tuyến vào khai thác (ACTIVE) thì tuyến hiện lên bản đồ,
     * tìm đường và bán vé trên mobile; các trạng thái khác chỉ còn trên sơ đồ tổng quát quy hoạch.
     */
    @Transactional
    public LineResponse updateStatus(Long lineId, UpdateLineStatusRequest request) {
        MetroLine line = getById(lineId);
        changeStatus(line, request.status());
        return LineResponse.of(lines.save(line));
    }

    private void changeStatus(MetroLine line, MetroLineStatus status) {
        MetroLineStatus old = line.getStatus();
        if (status == old) {
            return;
        }
        if (status.operating()) {
            long stationCount = lineStationRepository.countByLineId(line.getId());
            if (stationCount < MIN_STATIONS_TO_OPERATE) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Tuyến cần ít nhất " + MIN_STATIONS_TO_OPERATE + " ga trước khi đưa vào khai thác");
            }
            if (line.getOpenedAt() == null) {
                line.setOpenedAt(LocalDate.now(clock.withZone(VN)));
            }
        } else {
            ensureNotOperating(line.getId(), "chuyển tuyến sang " + status);
        }
        line.setStatus(status);
        audit.log("LINE_STATUS_CHANGED", "metro_line", line.getId(),
                "Tuyến " + line.getCode() + ": " + old + " → " + status, String.valueOf(old), String.valueOf(status));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * Xoá cứng chỉ dành cho tuyến tạo nhầm, chưa có dữ liệu gắn kèm.
     *
     * <p>Ở DB, ga của tuyến, điểm chuyển tuyến và cấu hình vận hành xoá dây chuyền (CASCADE); tàu và thông báo
     * bị gỡ tuyến (SET NULL). Nếu cho xoá, lịch sử cấu hình đã duyệt mất hẳn, tàu mất tuyến và thông báo
     * phạm vi tuyến bị đổi nghĩa. Tuyến đã dùng thì chuyển trạng thái INACTIVE thay vì xoá.</p>
     */
    @Transactional
    public void delete(Long id) {
        if (!lines.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến");
        }
        ensureNotOperating(id, "xoá tuyến");
        List<String> usages = new ArrayList<>();
        addUsage(usages, lineStationRepository.countByLineId(id), "ga");
        addUsage(usages, trains.countByLineId(id), "tàu");
        addUsage(usages, operationConfigs.countByLineId(id), "cấu hình vận hành");
        addUsage(usages, announcements.countByLineId(id), "thông báo");
        if (!usages.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tuyến đang có " + String.join(", ", usages)
                    + " nên không thể xoá. Hãy chuyển tuyến sang INACTIVE để ngừng khai thác mà vẫn giữ lịch sử");
        }
        lines.deleteById(id);
    }

    private static void addUsage(List<String> usages, long count, String label) {
        if (count > 0) {
            usages.add(count + " " + label);
        }
    }

    /** Không cho ngừng/xoá tuyến khi đang có lịch chạy ACTIVE hoặc tàu IN_OPERATION trên tuyến. */
    private void ensureNotOperating(Long lineId, String action) {
        if (!operationConfigs.findByLineIdAndStatus(lineId, OperationConfigStatus.ACTIVE).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Tuyến đang có cấu hình vận hành ACTIVE, hãy huỷ kích hoạt trước khi " + action);
        }
        boolean trainsRunning = trains.findByLineId(lineId).stream()
                .anyMatch(train -> train.getStatus() == TrainStatus.IN_OPERATION);
        if (trainsRunning) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Tuyến còn tàu đang vận hành (IN_OPERATION), không thể " + action);
        }
    }

    /**
     * Trả về toàn bộ ga của tuyến theo thứ tự station_order để frontend hiển thị tuyến theo trật tự đi từ đầu đến cuối.
     */
    @Transactional(readOnly = true)
    public List<LineStationResponse> stations(Long lineId) {
        getById(lineId);
        return lineStationRepository.findByLineIdOrderByStationOrderAsc(lineId).stream()
                .map(LineStationResponse::of)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<LineStationResponse> stationsByCode(String lineCode) {
        MetroLine line = lines.findByCode(lineCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến"));
        return lineStationRepository.findByLineIdOrderByStationOrderAsc(line.getId()).stream()
                .map(LineStationResponse::of)
                .toList();
    }

    /**
     * Trả về các điểm chuyển tuyến của tuyến để tính đường đi giữa các tuyến khác nhau của Metro.
     */
    @Transactional(readOnly = true)
    public List<LineTransferResponse> transfers(Long lineId) {
        getById(lineId);
        return lineTransferRepository.findByFromLineIdOrToLineId(lineId, lineId).stream()
                .map(LineTransferResponse::of)
                .toList();
    }
}

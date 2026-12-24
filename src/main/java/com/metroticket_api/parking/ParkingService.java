package com.metroticket_api.parking;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.metro.staff.StaffStationService;
import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationRepository;
import com.metroticket_api.parking.ParkingDtos.BuyMonthlyPassRequest;
import com.metroticket_api.parking.ParkingDtos.CheckInRequest;
import com.metroticket_api.parking.ParkingDtos.CheckOutRequest;
import com.metroticket_api.parking.ParkingDtos.CreateLotRequest;
import com.metroticket_api.parking.ParkingDtos.LotResponse;
import com.metroticket_api.parking.ParkingDtos.MonthlyPassResponse;
import com.metroticket_api.parking.ParkingDtos.RateAvailability;
import com.metroticket_api.parking.ParkingDtos.SessionResponse;
import com.metroticket_api.parking.ParkingDtos.UpdateLotRequest;
import com.metroticket_api.parking.ParkingDtos.UpsertRateRequest;
import com.metroticket_api.payment.PaymentMethod;
import com.metroticket_api.payment.PaymentOrder;
import com.metroticket_api.payment.PaymentOrderService;
import com.metroticket_api.payment.PaymentProps;
import com.metroticket_api.payment.PaymentPurpose;
import com.metroticket_api.payment.PaymentService;
import com.metroticket_api.rbac.PermissionCodes;
import com.metroticket_api.security.CurrentUser;
import com.metroticket_api.ticket.QrCodeRenderer;
import com.metroticket_api.ticket.Ticket;
import com.metroticket_api.ticket.TicketRepository;
import com.metroticket_api.ticket.TicketValidationRepository;

/**
 * Gửi xe tại ga (Park &amp; Ride).
 *
 * <ul>
 *   <li><b>Xe vào</b>: bãi ACTIVE và đang mở cửa; loại xe được bãi nhận; còn chỗ (khoá dòng sức chứa để không
 *       vượt khi nhiều cổng cùng nhận xe); một biển số không thể đang gửi ở 2 nơi; xe máy/ô tô bắt buộc biển số.
 *       Có vé tháng thì vé phải đúng bãi, đúng loại xe, đúng biển số và còn hạn.</li>
 *   <li><b>Xe ra</b>: đối chiếu biển số; phí = lượt ngày + số đêm × giá qua đêm. Vé tháng miễn phí trong thời hạn
 *       vé (quá hạn khi đang gửi thì tính phần vượt). Ưu đãi Park &amp; Ride: xuất trình vé Metro đã được soát
 *       thành công tại chính ga của bãi trong thời gian gửi xe → giảm theo % cấu hình.</li>
 *   <li><b>Vé tháng</b>: 30 ngày từ lúc tiền về; không trùng thời gian với vé khác cùng biển số tại bãi; số vé tháng
 *       còn hạn hoặc đang chờ thanh toán không vượt sức chứa của loại xe. Vé 0 đ kích hoạt ngay. Nhân viên quét QR
 *       vé tháng để cho xe vào / ra như đặt chỗ gửi xe.</li>
 * </ul>
 */
@Service
public class ParkingService {

    static final Duration MONTHLY_PASS_DURATION = Duration.ofDays(30);
    /** Khách có thể quẹt vé vào ga ngay trước khi gửi xe (ví dụ gửi xe sau khi mua vé ở cổng). */
    static final Duration PARK_AND_RIDE_LOOKBACK = Duration.ofHours(2);
    /** Sau khi xe vào, trong khoảng này quét lại QR sẽ bị từ chối thay vì cho xe ra. */
    static final Duration RESCAN_GUARD = Duration.ofSeconds(60);
    private static final java.time.format.DateTimeFormatter SCAN_TIME = java.time.format.DateTimeFormatter
            .ofPattern("HH:mm:ss").withZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));

    private final ParkingLotRepository lots;
    private final ParkingRateRepository rates;
    private final ParkingSessionRepository sessions;
    private final ParkingMonthlyPassRepository passes;
    private final StationRepository stations;
    private final TicketRepository tickets;
    private final TicketValidationRepository validations;
    private final StaffStationService staffStations;
    private final PaymentService payments;
    private final PaymentOrderService paymentOrders;
    private final PaymentProps paymentProps;
    private final ParkingBookingRepository bookings;
    private final AuditLogService audit;
    private final Clock clock;

    public ParkingService(ParkingLotRepository lots, ParkingRateRepository rates, ParkingSessionRepository sessions,
            ParkingMonthlyPassRepository passes, StationRepository stations, TicketRepository tickets,
            TicketValidationRepository validations, StaffStationService staffStations, PaymentService payments,
            PaymentOrderService paymentOrders, PaymentProps paymentProps, ParkingBookingRepository bookings,
            AuditLogService audit, Clock clock) {
        this.bookings = bookings;
        this.audit = audit;
        this.paymentOrders = paymentOrders;
        this.paymentProps = paymentProps;
        this.lots = lots;
        this.rates = rates;
        this.sessions = sessions;
        this.passes = passes;
        this.stations = stations;
        this.tickets = tickets;
        this.validations = validations;
        this.staffStations = staffStations;
        this.payments = payments;
        this.clock = clock;
    }

    // ===================== Bãi xe & bảng giá =====================

    @Transactional(readOnly = true)
    public List<LotResponse> listLots(Long stationId) {
        List<ParkingLot> found = stationId == null ? lots.findAllWithStation() : lots.findByStationWithStation(stationId);
        if (found.isEmpty()) {
            return List.of();
        }
        List<Long> ids = found.stream().map(ParkingLot::getId).toList();
        Map<Long, List<ParkingRate>> ratesByLot = new HashMap<>();
        for (ParkingRate rate : rates.findByLotIdIn(ids)) {
            ratesByLot.computeIfAbsent(rate.getLot().getId(), k -> new java.util.ArrayList<>()).add(rate);
        }
        Map<String, Long> occupied = new HashMap<>();
        for (Object[] row : sessions.countParkedByLot(ids)) {
            occupied.put(row[0] + ":" + row[1], (Long) row[2]);
        }
        Instant now = clock.instant();
        // Lượt đặt chỗ cũng chiếm chỗ, giống cách tính khi nhận xe
        for (Object[] row : bookings.countHoldingByLot(ids, now)) {
            occupied.merge(row[0] + ":" + row[1], (Long) row[2], Long::sum);
        }
        return found.stream().map(lot -> toLotResponse(lot, ratesByLot.getOrDefault(lot.getId(), List.of()), occupied, now))
                .toList();
    }

    @Transactional(readOnly = true)
    public LotResponse getLot(Long lotId) {
        ParkingLot lot = requireLot(lotId);
        return listLots(lot.getStation().getId()).stream().filter(l -> l.id().equals(lotId)).findFirst().orElseThrow();
    }

    @Transactional
    public LotResponse createLot(CreateLotRequest request) {
        Station station = stations.findById(request.stationId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Không tìm thấy nhà ga"));
        String code = request.code().trim().toUpperCase();
        if (lots.existsByCode(code)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã bãi xe đã tồn tại");
        }
        validateHours(request.openTime(), request.closeTime());
        ParkingLot lot = lots.save(new ParkingLot(station, code, request.name().trim(), blankToNull(request.address()),
                request.openTime(), request.closeTime(), request.status()));
        return toLotResponse(lot, List.of(), Map.of(), clock.instant());
    }

    @Transactional
    public LotResponse updateLot(Long lotId, UpdateLotRequest request) {
        ParkingLot lot = requireLot(lotId);
        if (request.name() != null && !request.name().isBlank()) lot.setName(request.name().trim());
        if (request.address() != null) lot.setAddress(blankToNull(request.address()));
        if (request.openTime() != null) lot.setOpenTime(request.openTime());
        if (request.closeTime() != null) lot.setCloseTime(request.closeTime());
        if (request.status() != null) lot.setStatus(request.status());
        validateHours(lot.getOpenTime(), lot.getCloseTime());
        return getLot(lotId);
    }

    /** Thêm/sửa sức chứa và giá của 1 loại xe. Không cho giảm sức chứa xuống dưới số xe đang gửi và đã đặt chỗ. */
    @Transactional
    public LotResponse upsertRate(Long lotId, VehicleType vehicleType, UpsertRateRequest request) {
        ParkingLot lot = requireLot(lotId);
        ParkingRate rate = rates.findForUpdate(lotId, vehicleType).orElseGet(() -> new ParkingRate(lot, vehicleType));
        long parked = sessions.countByLotIdAndVehicleTypeAndStatus(lotId, vehicleType, ParkingSessionStatus.PARKED);
        long needed = parked + peakBookings(lotId, vehicleType, clock.instant());
        if (request.capacity() < needed) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Sức chứa mới (" + request.capacity()
                    + ") nhỏ hơn số xe đang gửi và đã đặt (" + needed + ")");
        }
        rate.update(request.capacity(), request.dayPriceVnd(), request.overnightPriceVnd(), request.monthlyPriceVnd(),
                request.parkAndRideDiscountPercent() == null ? 0 : request.parkAndRideDiscountPercent());
        rates.save(rate);
        return getLot(lotId);
    }

    /** Số chỗ bị lượt đặt giữ nhiều nhất cùng lúc, từ bây giờ: đỉnh luôn rơi vào lúc một lượt bắt đầu. */
    private long peakBookings(Long lotId, VehicleType type, Instant now) {
        long peak = bookings.countHolding(lotId, type, now, now);
        for (Instant start : bookings.findUpcomingStarts(lotId, type, now)) {
            peak = Math.max(peak, bookings.countHolding(lotId, type, start, start));
        }
        return peak;
    }

    // ===================== Xe vào / xe ra =====================

    @Transactional
    public SessionResponse checkIn(CheckInRequest request) {
        ParkingLot lot = requireLot(request.lotId());
        staffStations.requireOnDutyAt(lot.getStation().getId(), PermissionCodes.PARKING_MANAGE);
        return checkInAt(lot, request);
    }

    /** Nhận xe vào bãi; người gọi đã kiểm tra nhân viên đang trực tại ga của bãi. */
    private SessionResponse checkInAt(ParkingLot lot, CheckInRequest request) {
        Instant now = clock.instant();
        if (lot.getStatus() != ParkingLotStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bãi xe đang " + lot.getStatus() + ", không nhận xe");
        }
        if (!ParkingFeeCalculator.isOpen(lot.getOpenTime(), lot.getCloseTime(), now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Ngoài giờ nhận xe (" + lot.getOpenTime() + " – " + lot.getCloseTime() + ")");
        }
        String plate = PlateNumbers.require(request.plateNumber(), request.vehicleType());

        ParkingMonthlyPass pass = null;
        if (request.monthlyPassCode() != null && !request.monthlyPassCode().isBlank()) {
            pass = passes.findByPassCode(request.monthlyPassCode().trim().toUpperCase())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy vé tháng"));
            if (!pass.getLot().getId().equals(lot.getId()) || pass.getVehicleType() != request.vehicleType()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Vé tháng không áp dụng cho bãi/loại xe này");
            }
            if (!pass.getPlateNumber().equals(plate)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Biển số không khớp với vé tháng");
            }
            if (!pass.isValidAt(now)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Vé tháng đã hết hạn hoặc bị huỷ");
            }
        }

        ParkingRate rate = rates.findForUpdate(lot.getId(), request.vehicleType())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "Bãi không nhận loại xe " + request.vehicleType()));
        long parked = sessions.countByLotIdAndVehicleTypeAndStatus(lot.getId(), request.vehicleType(),
                ParkingSessionStatus.PARKED);
        if (parked + bookings.countHolding(lot.getId(), request.vehicleType(), now, now) >= rate.getCapacity()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bãi đã hết chỗ cho " + request.vehicleType());
        }
        if (plate != null && sessions.existsByPlateNumberAndStatus(plate, ParkingSessionStatus.PARKED)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Xe biển số " + plate + " đang được gửi, chưa lấy ra");
        }

        ParkingSession session = sessions.save(new ParkingSession(lot, request.vehicleType(), plate, pass,
                CurrentUser.optionalId().orElse(null), now));
        return toSessionResponse(session, estimate(session, rate, now));
    }

    /** Xem lượt gửi và phí tạm tính trước khi cho xe ra. */
    @Transactional(readOnly = true)
    public SessionResponse getSession(String sessionCode) {
        ParkingSession session = sessions.findBySessionCode(sessionCode.trim().toUpperCase())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lượt gửi xe"));
        staffStations.requireOnDutyAt(session.getLot().getStation().getId(), PermissionCodes.PARKING_MANAGE);
        Integer estimated = null;
        if (session.getStatus() == ParkingSessionStatus.PARKED) {
            estimated = rates.findByLotIdAndVehicleType(session.getLot().getId(), session.getVehicleType())
                    .map(rate -> estimate(session, rate, clock.instant()))
                    .orElse(null);
        }
        return toSessionResponse(session, estimated);
    }

    @Transactional
    public SessionResponse checkOut(CheckOutRequest request) {
        ParkingSession session = sessions.findByCodeForUpdate(request.sessionCode().trim().toUpperCase())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lượt gửi xe"));
        ParkingLot lot = session.getLot();
        staffStations.requireOnDutyAt(lot.getStation().getId(), PermissionCodes.PARKING_MANAGE);
        if (session.getStatus() != ParkingSessionStatus.PARKED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Xe đã được lấy ra lúc " + session.getCheckOutAt());
        }
        if (session.getPlateNumber() != null) {
            String plate = PlateNumbers.normalize(request.plateNumber());
            if (!session.getPlateNumber().equals(plate)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Biển số không khớp với lượt gửi xe");
            }
        }
        Instant now = clock.instant();
        ParkingRate rate = rates.findByLotIdAndVehicleType(lot.getId(), session.getVehicleType())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Bãi chưa có bảng giá cho loại xe này"));
        int fee = estimate(session, rate, now);

        Ticket metroTicket = null;
        int discount = 0;
        if (fee > 0 && request.metroTicketQrToken() != null && !request.metroTicketQrToken().isBlank()) {
            metroTicket = requireParkAndRideTicket(request.metroTicketQrToken().trim(), session, now);
            discount = ParkingFeeCalculator.discount(fee, rate.getParkAndRideDiscountPercent());
        }
        int payable = fee - discount;
        PaymentMethod method = null;
        if (payable > 0) {
            method = request.paymentMethod();
            if (method == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phí gửi xe " + payable + " đ: chọn phương thức thanh toán");
            }
            UUID payer = session.getMonthlyPass() != null ? session.getMonthlyPass().getUserId()
                    : metroTicket != null ? metroTicket.getUserId() : null;
            payments.charge(payer, PaymentPurpose.PARKING_SESSION, session.getId().toString(), payable, method);
        }
        session.complete(now, fee, discount, method, metroTicket, CurrentUser.optionalId().orElse(null));
        return toSessionResponse(session, null);
    }

    @Transactional(readOnly = true)
    public Page<SessionResponse> lotSessions(Long lotId, ParkingSessionStatus status, Pageable pageable) {
        ParkingLot lot = requireLot(lotId);
        staffStations.requireOnDutyAt(lot.getStation().getId(), PermissionCodes.PARKING_MANAGE);
        Page<ParkingSession> page = status == null
                ? sessions.findByLotIdOrderByCheckInAtDesc(lotId, pageable)
                : sessions.findByLotIdAndStatusOrderByCheckInAtDesc(lotId, status, pageable);
        return page.map(s -> toSessionResponse(s, null));
    }

    // ===================== Vé tháng =====================

    @Transactional
    public MonthlyPassResponse buyMonthlyPass(BuyMonthlyPassRequest request) {
        UUID userId = CurrentUser.id();
        PaymentMethod method = request.paymentMethod();
        boolean qr = method != null && method.isGateway();
        if (!qr && !(method.isMockOnline() && paymentProps.mockEnabled())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mua vé tháng online chỉ hỗ trợ thanh toán VNPAY hoặc SEPAY_QR");
        }
        ParkingLot lot = requireLot(request.lotId());
        if (lot.getStatus() != ParkingLotStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bãi xe đang " + lot.getStatus() + ", không bán vé tháng");
        }
        String plate = PlateNumbers.require(request.plateNumber(), request.vehicleType());
        if (plate == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vé tháng phải gắn với biển số / mã xe");
        }
        ParkingRate rate = rates.findForUpdate(lot.getId(), request.vehicleType())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "Bãi không nhận loại xe " + request.vehicleType()));
        Instant now = clock.instant();
        Instant until = now.plus(MONTHLY_PASS_DURATION);
        // Vé đang chờ thanh toán cũng giữ suất và giữ biển số, giống đặt chỗ gửi xe và mua vé
        if (passes.countHoldingForPlate(lot.getId(), plate, now, until) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Xe này đã có vé tháng còn hạn hoặc đang chờ thanh toán tại bãi");
        }
        if (passes.countHolding(lot.getId(), request.vehicleType(), now) >= rate.getCapacity()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bãi đã hết suất vé tháng cho " + request.vehicleType());
        }
        ParkingMonthlyPass pass = new ParkingMonthlyPass(userId, lot, request.vehicleType(), plate,
                rate.getMonthlyPriceVnd(), now, until);
        if (pass.getPriceVnd() == 0) {
            // Bãi miễn phí vé tháng: không có gì để thanh toán, kích hoạt luôn
            passes.save(pass);
            return toPassResponse(pass, now);
        }
        if (qr) {
            pass.awaitPayment();
            passes.save(pass);
            PaymentOrder order = paymentOrders.createOrder(userId, PaymentPurpose.PARKING_MONTHLY_PASS,
                    pass.getId().toString(), pass.getPriceVnd(), method);
            return toPassResponse(pass, now, paymentOrders.instructionOf(order));
        }
        passes.save(pass);
        payments.charge(userId, PaymentPurpose.PARKING_MONTHLY_PASS, pass.getId().toString(), pass.getPriceVnd(), method);
        return toPassResponse(pass, now);
    }

    /**
     * Nhân viên quét QR vé tháng (nội dung là qrToken của vé): xe chưa gửi thì cho vào, đang gửi thì cho ra. Cùng thao
     * tác quét như đặt chỗ gửi xe. Vé hết hạn khi đang gửi thì thu phần vượt tại bãi.
     *
     * @return rỗng nếu token không phải QR vé tháng
     */
    @Transactional
    public Optional<ParkingBookingController.ScanResponse> scanMonthlyPass(String qrToken, String plateNumber,
            PaymentMethod paymentMethod) {
        Optional<ParkingMonthlyPass> found = passes.findByQrTokenForUpdate(qrToken.trim());
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ParkingMonthlyPass pass = found.get();
        ParkingLot lot = pass.getLot();
        staffStations.requireOnDutyAt(lot.getStation().getId(), PermissionCodes.PARKING_MANAGE);
        Optional<ParkingSession> parked = sessions.findParkedByMonthlyPassForUpdate(pass.getId());
        ParkingBookingController.ScanResponse result;
        if (parked.isEmpty()) {
            checkInAt(lot, new CheckInRequest(lot.getId(), pass.getVehicleType(), pass.getPlateNumber(), pass.getPassCode()));
            result = new ParkingBookingController.ScanResponse(pass.getPassCode(), lot.getName(), pass.getVehicleType(),
                    pass.getPlateNumber(), ParkingBookingStatus.CHECKED_IN, pass.getValidFrom(), pass.getValidUntil(), 0,
                    ParkingBookingController.ScanKind.MONTHLY_PASS);
        } else {
            ParkingSession session = parked.get();
            Instant now = clock.instant();
            requireNotJustScanned(session.getCheckInAt(), now);
            requirePlateMatches(session.getPlateNumber(), plateNumber);
            ParkingRate rate = rates.findByLotIdAndVehicleType(lot.getId(), session.getVehicleType())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Bãi chưa có bảng giá cho loại xe này"));
            int fee = estimate(session, rate, now);
            PaymentMethod method = null;
            if (fee > 0) {
                method = paymentMethod == null ? PaymentMethod.CASH : paymentMethod;
                payments.charge(pass.getUserId(), PaymentPurpose.PARKING_SESSION, session.getId().toString(), fee, method);
            }
            session.complete(now, fee, 0, method, null, CurrentUser.optionalId().orElse(null));
            result = new ParkingBookingController.ScanResponse(pass.getPassCode(), lot.getName(), pass.getVehicleType(),
                    pass.getPlateNumber(), ParkingBookingStatus.COMPLETED, pass.getValidFrom(), pass.getValidUntil(), fee,
                    ParkingBookingController.ScanKind.MONTHLY_PASS);
        }
        audit.log("PARKING_PASS_SCAN", "parking_monthly_pass", pass.getId(), "Trạng thái mới: " + result.status());
        return Optional.of(result);
    }

    /** Ảnh PNG QR vé tháng: chỉ chủ vé, khi vé ACTIVE và còn hạn. */
    @Transactional(readOnly = true)
    public byte[] passQrImage(UUID passId, int size) {
        ParkingMonthlyPass pass = passes.findById(passId)
                .filter(p -> p.getUserId().equals(CurrentUser.id()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy vé tháng"));
        Instant now = clock.instant();
        if (pass.getStatus() != MonthlyPassStatus.ACTIVE || !now.isBefore(pass.getValidUntil())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, pass.getStatus() == MonthlyPassStatus.PENDING_PAYMENT
                    ? "Vé tháng chưa được thanh toán, chưa có mã QR"
                    : "Vé tháng không còn sử dụng được (" + pass.getStatus() + ")");
        }
        return QrCodeRenderer.png(pass.getQrToken(), size);
    }

    /**
     * Chống quét trùng: quét 2 lần liên tiếp (camera bắt lại QR, bấm nhầm) không được biến thành "vào rồi ra ngay".
     */
    static void requireNotJustScanned(Instant checkedInAt, Instant now) {
        if (checkedInAt != null && now.isBefore(checkedInAt.plus(RESCAN_GUARD))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Xe vừa vào bãi lúc "
                    + SCAN_TIME.format(checkedInAt) + ". Nếu khách lấy xe, vui lòng quét lại sau "
                    + RESCAN_GUARD.toSeconds() + " giây");
        }
    }

    /** Nhân viên nhập biển số khi cho xe ra thì phải khớp biển số đã đăng ký. */
    static void requirePlateMatches(String registered, String scanned) {
        if (scanned == null || scanned.isBlank() || registered == null) {
            return;
        }
        if (!registered.equals(PlateNumbers.normalize(scanned))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Biển số không khớp với biển số đã đăng ký (" + registered + ")");
        }
    }

    @Transactional(readOnly = true)
    public List<MonthlyPassResponse> myPasses() {
        Instant now = clock.instant();
        return passes.findByUserIdOrderByValidUntilDesc(CurrentUser.id()).stream()
                .map(p -> toPassResponse(p, now, p.getStatus() == MonthlyPassStatus.PENDING_PAYMENT
                        ? paymentOrders.instructionFor(PaymentPurpose.PARKING_MONTHLY_PASS, p.getId().toString()).orElse(null)
                        : null))
                .toList();
    }

    @Transactional(readOnly = true)
    public Page<SessionResponse> mySessions(Pageable pageable) {
        return sessions.findByMonthlyPassUserIdOrderByCheckInAtDesc(CurrentUser.id(), pageable)
                .map(s -> toSessionResponse(s, null));
    }

    // ===================== Helpers =====================

    /** Phí tại thời điểm {@code at}; vé tháng còn hạn lúc gửi chỉ tính phần vượt quá hạn vé. */
    static int estimate(ParkingSession session, ParkingRate rate, Instant at) {
        Instant chargeFrom = session.getCheckInAt();
        ParkingMonthlyPass pass = session.getMonthlyPass();
        if (pass != null && pass.isValidAt(session.getCheckInAt())) {
            if (!at.isAfter(pass.getValidUntil())) {
                return 0;
            }
            chargeFrom = pass.getValidUntil();
        }
        return ParkingFeeCalculator.fee(rate.getDayPriceVnd(), rate.getOvernightPriceVnd(), chargeFrom, at);
    }

    private Ticket requireParkAndRideTicket(String qrToken, ParkingSession session, Instant now) {
        Ticket ticket = tickets.findByQrToken(qrToken)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Vé Metro không hợp lệ"));
        Long stationId = session.getLot().getStation().getId();
        boolean used = validations.countAcceptedAtStationBetween(ticket.getId(), stationId,
                session.getCheckInAt().minus(PARK_AND_RIDE_LOOKBACK), now) > 0;
        if (!used) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Vé Metro chưa được soát tại ga " + session.getLot().getStation().getNameStation()
                            + " trong thời gian gửi xe nên không được ưu đãi Park & Ride");
        }
        // Một vé ngày/tuần/tháng gửi được nhiều xe nếu không giới hạn → mỗi vé chỉ được ưu đãi 1 lượt gửi xe mỗi ngày
        java.time.LocalDate today = java.time.LocalDate.ofInstant(now, ParkingFeeCalculator.VIETNAM);
        Instant dayStart = today.atStartOfDay(ParkingFeeCalculator.VIETNAM).toInstant();
        Instant dayEnd = today.plusDays(1).atStartOfDay(ParkingFeeCalculator.VIETNAM).toInstant();
        if (sessions.countByMetroTicketIdAndCheckOutAtGreaterThanEqualAndCheckOutAtLessThan(ticket.getId(), dayStart,
                dayEnd) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vé Metro này đã được ưu đãi gửi xe trong hôm nay");
        }
        return ticket;
    }

    private ParkingLot requireLot(Long lotId) {
        return lots.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy bãi xe"));
    }

    private static void validateHours(java.time.LocalTime open, java.time.LocalTime close) {
        if (open.equals(close)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Giờ mở và giờ đóng cửa không được trùng nhau");
        }
    }

    private static LotResponse toLotResponse(ParkingLot lot, List<ParkingRate> lotRates, Map<String, Long> occupied,
            Instant now) {
        List<RateAvailability> vehicles = lotRates.stream()
                .sorted(java.util.Comparator.comparing(ParkingRate::getVehicleType))
                .map(rate -> {
                    long used = occupied.getOrDefault(lot.getId() + ":" + rate.getVehicleType(), 0L);
                    return new RateAvailability(rate.getVehicleType(), rate.getCapacity(), used,
                            Math.max(0, rate.getCapacity() - used), rate.getDayPriceVnd(), rate.getOvernightPriceVnd(),
                            rate.getMonthlyPriceVnd(), rate.getParkAndRideDiscountPercent());
                })
                .toList();
        Station station = lot.getStation();
        boolean open = lot.getStatus() == ParkingLotStatus.ACTIVE
                && ParkingFeeCalculator.isOpen(lot.getOpenTime(), lot.getCloseTime(), now);
        return new LotResponse(lot.getId(), lot.getCode(), lot.getName(), lot.getAddress(), station.getId(),
                station.getCode(), station.getNameStation(), lot.getOpenTime(), lot.getCloseTime(), lot.getStatus(),
                open, vehicles);
    }

    private static SessionResponse toSessionResponse(ParkingSession s, Integer estimated) {
        Integer payable = s.getFeeVnd() == null ? null : s.getFeeVnd() - Optional.ofNullable(s.getDiscountVnd()).orElse(0);
        return new SessionResponse(s.getId(), s.getSessionCode(), s.getLot().getId(), s.getLot().getCode(),
                s.getLot().getName(), s.getVehicleType(), s.getPlateNumber(), s.getStatus(), s.getCheckInAt(),
                s.getCheckOutAt(), s.getMonthlyPass() == null ? null : s.getMonthlyPass().getPassCode(), s.getFeeVnd(),
                s.getDiscountVnd(), payable, s.getPaymentMethod(), estimated);
    }

    private static MonthlyPassResponse toPassResponse(ParkingMonthlyPass p, Instant now) {
        return toPassResponse(p, now, null);
    }

    private static MonthlyPassResponse toPassResponse(ParkingMonthlyPass p, Instant now,
            PaymentOrderService.PaymentInstruction payment) {
        boolean usable = p.getStatus() == MonthlyPassStatus.ACTIVE && now.isBefore(p.getValidUntil());
        return new MonthlyPassResponse(p.getId(), p.getPassCode(), usable ? p.getQrToken() : null, p.getLot().getId(), p.getLot().getCode(),
                p.getLot().getName(), p.getVehicleType(), p.getPlateNumber(), p.getPriceVnd(), p.getValidFrom(),
                p.getValidUntil(), p.getStatus(), p.isValidAt(now), payment);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** Dùng cho controller khi parse path variable. */
    static VehicleType parseVehicleType(String raw) {
        return Arrays.stream(VehicleType.values()).filter(v -> v.name().equalsIgnoreCase(raw)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Loại xe không hợp lệ: " + raw));
    }
}

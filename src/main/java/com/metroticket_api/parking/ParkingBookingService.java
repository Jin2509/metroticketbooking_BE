package com.metroticket_api.parking;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.metro.staff.StaffStationService;
import com.metroticket_api.parking.ParkingBookingController.BookingResponse;
import com.metroticket_api.parking.ParkingBookingController.CreateBookingRequest;
import com.metroticket_api.parking.ParkingBookingController.ScanKind;
import com.metroticket_api.parking.ParkingBookingController.ScanRequest;
import com.metroticket_api.parking.ParkingBookingController.ScanResponse;
import com.metroticket_api.payment.PaymentMethod;
import com.metroticket_api.payment.PaymentOrder;
import com.metroticket_api.payment.PaymentOrderService;
import com.metroticket_api.payment.PaymentProps;
import com.metroticket_api.payment.PaymentPurpose;
import com.metroticket_api.payment.PaymentService;
import com.metroticket_api.rbac.PermissionCodes;
import com.metroticket_api.security.CurrentUser;
import com.metroticket_api.system.SystemParamKey;
import com.metroticket_api.system.SystemParamService;
import com.metroticket_api.ticket.QrCodeRenderer;

/**
 * Đặt chỗ gửi xe trả trước (UC14) và xác nhận gửi, lấy xe bằng QR (UC17). Phí tính theo lượt ngày và số đêm giống gửi xe
 * tại chỗ; lấy xe sau giờ đã đăng ký thì thu thêm phí quá giờ theo tham số hệ thống, làm tròn lên theo giờ.
 */
@Service
public class ParkingBookingService {

    static final Duration MAX_DURATION = Duration.ofDays(30);
    private static final java.time.format.DateTimeFormatter ENTRY_TIME = java.time.format.DateTimeFormatter
            .ofPattern("HH:mm dd/MM/yyyy").withZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));

    private final ParkingBookingRepository bookings;
    private final ParkingLotRepository lots;
    private final ParkingRateRepository rates;
    private final ParkingSessionRepository sessions;
    private final StaffStationService staffStations;
    private final PaymentOrderService paymentOrders;
    private final PaymentService payments;
    private final PaymentProps paymentProps;
    private final SystemParamService params;
    private final AuditLogService audit;
    private final ParkingService parking;
    private final Clock clock;
    /** Xe được vào sớm hơn giờ đặt tối đa chừng này; phí chỉ tính theo khung giờ đã đặt. */
    private final Duration earlyCheckIn;

    public ParkingBookingService(ParkingBookingRepository bookings, ParkingLotRepository lots, ParkingRateRepository rates,
            ParkingSessionRepository sessions, StaffStationService staffStations, PaymentOrderService paymentOrders,
            PaymentService payments, PaymentProps paymentProps, SystemParamService params, AuditLogService audit,
            ParkingService parking, Clock clock,
            @Value("${app.parking.booking-early-check-in:30m}") Duration earlyCheckIn) {
        this.bookings = bookings;
        this.lots = lots;
        this.rates = rates;
        this.sessions = sessions;
        this.staffStations = staffStations;
        this.paymentOrders = paymentOrders;
        this.payments = payments;
        this.paymentProps = paymentProps;
        this.params = params;
        this.audit = audit;
        this.parking = parking;
        this.clock = clock;
        this.earlyCheckIn = earlyCheckIn;
    }

    @Transactional
    public BookingResponse create(CreateBookingRequest request) {
        UUID userId = CurrentUser.id();
        PaymentMethod method = request.paymentMethod();
        boolean qr = method != null && method.isGateway();
        if (!qr && !(method.isMockOnline() && paymentProps.mockEnabled())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Đặt chỗ gửi xe chỉ hỗ trợ thanh toán VNPAY hoặc SEPAY_QR");
        }
        Instant now = clock.instant();
        Instant start = request.startAt();
        Instant end = request.endAt();
        if (!end.isAfter(start) || end.isBefore(now) || Duration.between(start, end).compareTo(MAX_DURATION) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Thời gian gửi xe không hợp lệ (tối đa 30 ngày)");
        }
        ParkingLot lot = lots.findById(request.lotId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy bãi xe"));
        if (lot.getStatus() != ParkingLotStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bãi xe đang " + lot.getStatus() + ", không nhận đặt chỗ");
        }
        String plate;
        try {
            plate = PlateNumbers.require(request.plateNumber(), request.vehicleType());
        } catch (ResponseStatusException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Biển số xe đã nhập không hợp lệ");
        }
        // Khoá dòng sức chứa để hai người không cùng lấy chỗ cuối
        ParkingRate rate = rates.findForUpdate(lot.getId(), request.vehicleType())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Bãi không nhận loại xe " + request.vehicleType()));
        if (plate != null && bookings.existsOpenForPlate(plate, now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Lượt đặt chỗ giữ xe trước đó vẫn còn hiệu lực");
        }
        long parked = sessions.countByLotIdAndVehicleTypeAndStatus(lot.getId(), request.vehicleType(), ParkingSessionStatus.PARKED);
        if (parked + bookings.countHolding(lot.getId(), request.vehicleType(), start, end) >= rate.getCapacity()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bãi đã hết chỗ cho " + request.vehicleType());
        }
        int price = ParkingFeeCalculator.fee(rate.getDayPriceVnd(), rate.getOvernightPriceVnd(), start, end);
        ParkingBooking booking = new ParkingBooking(userId, lot, request.vehicleType(), plate, price, start, end);
        if (price == 0) {
            booking.markPaid();
            bookings.save(booking);
            return BookingResponse.of(booking, true, null);
        }
        bookings.save(booking);
        if (qr) {
            PaymentOrder order = paymentOrders.createOrder(userId, PaymentPurpose.PARKING_BOOKING, booking.getId().toString(), price, method);
            return BookingResponse.of(booking, true, paymentOrders.instructionOf(order));
        }
        booking.markPaid();
        payments.charge(userId, PaymentPurpose.PARKING_BOOKING, booking.getId().toString(), price, method);
        return BookingResponse.of(booking, true, null);
    }

    @Transactional(readOnly = true)
    public Page<BookingResponse> mine(Pageable pageable) {
        return bookings.findMine(CurrentUser.id(), pageable).map(b -> BookingResponse.of(b, true,
                b.getStatus() == ParkingBookingStatus.PENDING_PAYMENT
                        ? paymentOrders.instructionFor(PaymentPurpose.PARKING_BOOKING, b.getId().toString()).orElse(null)
                        : null));
    }

    /** Giữ cho code/test cũ: quét không kèm biển số, phí quá giờ thu tiền mặt. */
    @Transactional
    public ScanResponse scan(String qrToken) {
        return scan(new ScanRequest(qrToken));
    }

    /**
     * Quét lần đầu là xe vào, quét lần sau là xe ra. QR vé tháng cũng quét ở đây, cùng một thao tác. Quét lại ngay sau
     * khi xe vào bị từ chối (chống quét trùng); khi cho xe ra, biển số nhân viên nhập (nếu có) phải khớp.
     */
    @Transactional
    public ScanResponse scan(ScanRequest request) {
        String token = request.qrToken().trim();
        Optional<ParkingBooking> found = bookings.findByQrTokenForUpdate(token);
        if (found.isEmpty()) {
            return parking.scanMonthlyPass(token, request.plateNumber(), request.paymentMethod())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                            "Mã QR không phải lượt đặt chỗ hay vé tháng gửi xe"));
        }
        ParkingBooking booking = found.get();
        ParkingLot lot = booking.getLot();
        staffStations.requireOnDutyAt(lot.getStation().getId(), PermissionCodes.PARKING_MANAGE);
        Instant now = clock.instant();
        UUID operator = CurrentUser.id();
        int overtime = 0;
        switch (booking.getStatus()) {
            case PAID -> {
                if (now.isAfter(booking.getEndAt())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Đăng ký gửi xe đã quá hạn");
                }
                if (lot.getStatus() != ParkingLotStatus.ACTIVE) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Bãi xe đang " + lot.getStatus() + ", không nhận xe");
                }
                if (!ParkingFeeCalculator.isOpen(lot.getOpenTime(), lot.getCloseTime(), now)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Ngoài giờ nhận xe (" + lot.getOpenTime() + " – " + lot.getCloseTime() + ")");
                }
                requireAllowedEarly(booking, now);
                booking.checkIn(now, operator);
            }
            case CHECKED_IN -> {
                ParkingService.requireNotJustScanned(booking.getCheckinAt(), now);
                ParkingService.requirePlateMatches(booking.getPlateNumber(), request.plateNumber());
                overtime = overtimeFee(booking.getEndAt(), now, params.intValue(SystemParamKey.PARKING_OVERTIME_FEE_PER_HOUR));
                booking.complete(now, operator, overtime);
                if (overtime > 0) {
                    // Nhân viên thu tại bãi nên ghi nhận luôn để báo cáo doanh thu khớp
                    PaymentMethod method = request.paymentMethod() == null ? PaymentMethod.CASH : request.paymentMethod();
                    payments.charge(booking.getUserId(), PaymentPurpose.PARKING_BOOKING, booking.getId().toString(), overtime,
                            method);
                }
            }
            default -> throw new ResponseStatusException(HttpStatus.CONFLICT, "Lượt giữ xe đang ở trạng thái " + booking.getStatus());
        }
        audit.log("PARKING_BOOKING_SCAN", "parking_booking", booking.getId(), "Trạng thái mới: " + booking.getStatus());
        return new ScanResponse(booking.getBookingCode(), lot.getName(), booking.getVehicleType(),
                booking.getPlateNumber(), booking.getStatus(), booking.getStartAt(), booking.getEndAt(), overtime,
                ScanKind.BOOKING);
    }

    /** Ảnh PNG QR của lượt đặt chỗ: chỉ chủ lượt, khi đã thanh toán và chưa lấy xe. */
    @Transactional(readOnly = true)
    public byte[] qrImage(UUID bookingId, int size) {
        ParkingBooking booking = bookings.findById(bookingId)
                .filter(b -> b.getUserId().equals(CurrentUser.id()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lượt gửi xe"));
        if (booking.getStatus() != ParkingBookingStatus.PAID && booking.getStatus() != ParkingBookingStatus.CHECKED_IN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, booking.getStatus() == ParkingBookingStatus.PENDING_PAYMENT
                    ? "Lượt gửi xe chưa được thanh toán, chưa có mã QR"
                    : "Lượt gửi xe không còn sử dụng được (" + booking.getStatus() + ")");
        }
        return QrCodeRenderer.png(booking.getQrToken(), size);
    }

    /**
     * Vào trước giờ đặt: chỉ trong khoảng cho phép và khi bãi còn chỗ (chỗ của lượt này chỉ được giữ từ startAt). Đến
     * đúng giờ thì luôn được vào vì chỗ đã được giữ khi đặt.
     */
    private void requireAllowedEarly(ParkingBooking booking, Instant now) {
        if (!now.isBefore(booking.getStartAt())) {
            return;
        }
        Instant earliest = booking.getStartAt().minus(earlyCheckIn);
        if (now.isBefore(earliest)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chưa tới giờ gửi xe đã đặt, nhận xe từ "
                    + ENTRY_TIME.format(earliest));
        }
        Long lotId = booking.getLot().getId();
        VehicleType type = booking.getVehicleType();
        ParkingRate rate = rates.findForUpdate(lotId, type)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Bãi không nhận loại xe " + type));
        long used = sessions.countByLotIdAndVehicleTypeAndStatus(lotId, type, ParkingSessionStatus.PARKED)
                + bookings.countHolding(lotId, type, now, now);
        if (used >= rate.getCapacity()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bãi đang hết chỗ, vui lòng quay lại đúng giờ đã đặt");
        }
    }

    static int overtimeFee(Instant endAt, Instant now, int feePerHour) {
        if (!now.isAfter(endAt)) {
            return 0;
        }
        long seconds = Duration.between(endAt, now).toSeconds();
        long hours = (seconds + 3599) / 3600;
        return Math.toIntExact(hours * feePerHour);
    }
}

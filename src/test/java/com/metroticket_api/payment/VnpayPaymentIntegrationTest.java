package com.metroticket_api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.metroticket_api.TestPostgresContainer;
import com.metroticket_api.metro.map.MapService;
import com.metroticket_api.metro.staff.StaffStationService;
import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationRepository;
import com.metroticket_api.parking.MonthlyPassStatus;
import com.metroticket_api.parking.ParkingDtos.BuyMonthlyPassRequest;
import com.metroticket_api.parking.ParkingDtos.MonthlyPassResponse;
import com.metroticket_api.parking.ParkingLotRepository;
import com.metroticket_api.parking.ParkingMonthlyPassRepository;
import com.metroticket_api.parking.ParkingPassPaymentFulfiller;
import com.metroticket_api.parking.ParkingService;
import com.metroticket_api.parking.VehicleType;
import com.metroticket_api.rbac.RolePermissionCache;
import com.metroticket_api.ticket.GateDirection;
import com.metroticket_api.ticket.GateResult;
import com.metroticket_api.ticket.GateService;
import com.metroticket_api.ticket.Ticket;
import com.metroticket_api.ticket.TicketDtos.GateValidationRequest;
import com.metroticket_api.ticket.TicketDtos.PurchaseTicketRequest;
import com.metroticket_api.ticket.TicketDtos.TicketResponse;
import com.metroticket_api.ticket.TicketPaymentFulfiller;
import com.metroticket_api.ticket.TicketRepository;
import com.metroticket_api.ticket.TicketService;
import com.metroticket_api.ticket.TicketStatus;
import com.metroticket_api.user.User;
import com.metroticket_api.user.UserRepository;
import com.metroticket_api.user.UserStatus;

/** Luồng mua vé qua VNPay end-to-end trên Postgres thật (IPN/return gọi thẳng service, chữ ký thật). */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "app.payment.vnpay.enabled=true",
        "app.payment.vnpay.tmn-code=TESTTMN1",
        "app.payment.vnpay.hash-secret=" + VnpayPaymentIntegrationTest.SECRET })
@Import({ VnpayPaymentIntegrationTest.Config.class,
        com.metroticket_api.notification.NotificationDispatcher.class,
        com.metroticket_api.student.StudentVerificationService.class,
        com.metroticket_api.green.GreenJourneyService.class, MapService.class, TicketService.class,
        GateService.class, PaymentService.class, PaymentOrderService.class, com.metroticket_api.payment.VnpayClient.class, TicketPaymentFulfiller.class,
        ParkingPassPaymentFulfiller.class, StaffStationService.class, RolePermissionCache.class, ParkingService.class,
        com.metroticket_api.system.SystemParamService.class, com.metroticket_api.audit.AuditLogService.class,
        com.metroticket_api.loyalty.LoyaltyService.class, com.metroticket_api.ticket.FareService.class })
class VnpayPaymentIntegrationTest {

    static final String SECRET = "TESTSECRETKEY0123456789";
    static final Instant START = SepayPaymentIntegrationTest.START;

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties({ PaymentProps.class, VnpayProps.class, com.metroticket_api.ai.GeminiProps.class })
    static class Config {
        @Bean
        com.metroticket_api.notification.push.PushSender pushSender() {
            return org.mockito.Mockito.mock(com.metroticket_api.notification.push.PushSender.class);
        }

        @Bean
        com.metroticket_api.ai.StudentCardExtractor studentCardExtractor() {
            return org.mockito.Mockito.mock(com.metroticket_api.ai.StudentCardExtractor.class);
        }

        @Bean
        com.metroticket_api.notification.NotificationService notificationService() {
            return org.mockito.Mockito.mock(com.metroticket_api.notification.NotificationService.class);
        }

        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return TestPostgresContainer.create();
        }

        @Bean
        SepayPaymentIntegrationTest.MutableClock clock() {
            return new SepayPaymentIntegrationTest.MutableClock();
        }
    }

    private static final AtomicLong TXN_NO = new AtomicLong(14_000_000L + System.nanoTime() % 1_000_000L);

    @Autowired SepayPaymentIntegrationTest.MutableClock clock;
    @Autowired TicketService tickets;
    @Autowired PaymentOrderService orders;
    @Autowired VnpayClient vnpay;
    @Autowired UserRepository users;
    @Autowired TicketRepository ticketRepository;
    @Autowired PaymentTransactionRepository payments;
    @Autowired VnpayTransactionRepository vnpayTransactions;
    @Autowired PaymentService paymentService;

    UUID passenger;

    @BeforeEach
    void setUp() {
        clock.now.set(START);
        passenger = users.save(new User("u" + UUID.randomUUID() + "@test.vn", "{noop}x", "Khách", UserStatus.ACTIVE,
                clock.instant())).getId();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                passenger.toString(), null, java.util.List.of(new SimpleGrantedAuthority("TICKET_BUY"))));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private TicketResponse buyDayPass() {
        return tickets.purchase(new PurchaseTicketRequest("DAY_1", 1, PaymentMethod.VNPAY));
    }

    /** Tham số VNPay gửi về (IPN/return), ký bằng cùng hash secret như VNPay thật. */
    private Map<String, String> callback(String orderCode, long amountVnd, String responseCode, long txnNo) {
        Map<String, String> p = new TreeMap<>();
        p.put("vnp_TmnCode", "TESTTMN1");
        p.put("vnp_TxnRef", orderCode);
        p.put("vnp_Amount", String.valueOf(amountVnd * 100));
        p.put("vnp_OrderInfo", "Thanh toan don " + orderCode);
        p.put("vnp_ResponseCode", responseCode);
        p.put("vnp_TransactionStatus", responseCode.equals("00") ? "00" : "02");
        p.put("vnp_TransactionNo", String.valueOf(txnNo));
        p.put("vnp_BankCode", "NCB");
        p.put("vnp_BankTranNo", "VNP" + txnNo);
        p.put("vnp_CardType", "ATM");
        p.put("vnp_PayDate", "20261107100500");
        p.put("vnp_SecureHash", vnpay.sign(VnpayClient.canonical(p, false)));
        return p;
    }

    private PaymentOrderService.VnpayOutcome ipn(Map<String, String> p) {
        return orders.handleVnpay(p, VnpayTransaction.Source.IPN);
    }

    private TicketStatus statusOf(TicketResponse t) {
        return ticketRepository.findById(t.id()).orElseThrow().getStatus();
    }

    @Test
    void vnpayPurchaseReturnsSignedLinkAndIpnActivatesTicketOnce() {
        TicketResponse bought = buyDayPass();
        assertThat(bought.status()).isEqualTo(TicketStatus.PENDING_PAYMENT);
        assertThat(bought.payment().method()).isEqualTo(PaymentMethod.VNPAY);
        assertThat(bought.payment().qrContent()).isNull();
        assertThat(bought.payment().paymentUrl()).startsWith("https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?")
                .contains("vnp_TxnRef=" + bought.payment().orderCode(), "vnp_Amount=4000000", "vnp_SecureHash=");
        assertThat(vnpay.verify(VnpayClientTest.queryOf(bought.payment().paymentUrl()))).isTrue();

        long txnNo = TXN_NO.incrementAndGet();
        Map<String, String> paid = callback(bought.payment().orderCode(), 40000, "00", txnNo);
        assertThat(ipn(paid).rspCode()).isEqualTo("00");
        assertThat(statusOf(bought)).isEqualTo(TicketStatus.ACTIVE);

        // VNPay gửi lại IPN, rồi trình duyệt khách về trang return: không giao vé hay ghi tiền lần 2
        assertThat(ipn(paid).rspCode()).isEqualTo("02");
        PaymentOrderService.VnpayOutcome back = orders.handleVnpay(paid, VnpayTransaction.Source.RETURN);
        assertThat(back.status()).isEqualTo(PaymentOrderStatus.PAID);
        assertThat(VnpayController.resultOf(back)).isEqualTo("SUCCESS");
        var recorded = payments.findByPurposeAndReferenceIdAndStatus(PaymentPurpose.TICKET, bought.id().toString(),
                PaymentStatus.SUCCEEDED);
        assertThat(recorded).hasSize(1);
        assertThat(recorded.get(0).getMethod()).isEqualTo(PaymentMethod.VNPAY);
        assertThat(recorded.get(0).getProviderRef()).isEqualTo("VNPAY-" + txnNo + "/VNP" + txnNo);

        PaymentOrderService.PaymentInstruction mine = orders.getMine(bought.payment().orderCode());
        assertThat(mine.status()).isEqualTo(PaymentOrderStatus.PAID);
        assertThat(mine.paymentUrl()).as("đơn đã trả thì không trả link nữa").isNull();
    }

    @Test
    void forgedOrMismatchedCallbacksChangeNothing() {
        TicketResponse bought = buyDayPass();
        String code = bought.payment().orderCode();

        Map<String, String> forged = new TreeMap<>(callback(code, 40000, "00", TXN_NO.incrementAndGet()));
        forged.put("vnp_SecureHash", "00".repeat(64));
        assertThat(ipn(forged).rspCode()).isEqualTo("97");

        assertThat(ipn(callback(code, 4000, "00", TXN_NO.incrementAndGet())).rspCode()).isEqualTo("04");
        assertThat(ipn(callback("MTQZZZZZZZZ", 40000, "00", TXN_NO.incrementAndGet())).rspCode()).isEqualTo("01");
        assertThat(statusOf(bought)).isEqualTo(TicketStatus.PENDING_PAYMENT);
        assertThat(vnpayTransactions.findAll()).extracting(VnpayTransaction::getResult)
                .contains(VnpayResult.AMOUNT_MISMATCH, VnpayResult.UNMATCHED);
    }

    @Test
    void customerCancellingOnVnpayReleasesTheTicket() {
        TicketResponse bought = buyDayPass();
        PaymentOrderService.VnpayOutcome out = ipn(callback(bought.payment().orderCode(), 40000, "24", TXN_NO.incrementAndGet()));
        assertThat(out.rspCode()).isEqualTo("00");
        assertThat(out.status()).isEqualTo(PaymentOrderStatus.CANCELLED);
        assertThat(VnpayController.resultOf(out)).isEqualTo("FAILED");
        assertThat(statusOf(bought)).isEqualTo(TicketStatus.CANCELLED);
        assertThat(payments.findByPurposeAndReferenceIdAndStatus(PaymentPurpose.TICKET, bought.id().toString(),
                PaymentStatus.SUCCEEDED)).isEmpty();
    }

    @Test
    void paymentCompletedAfterExpiryIsFlaggedForRefund() {
        TicketResponse bought = buyDayPass();
        clock.advance(Duration.ofMinutes(11));
        orders.expireOrders();
        assertThat(statusOf(bought)).isEqualTo(TicketStatus.CANCELLED);

        assertThat(ipn(callback(bought.payment().orderCode(), 40000, "00", TXN_NO.incrementAndGet())).rspCode())
                .isEqualTo("02");
        assertThat(statusOf(bought)).isEqualTo(TicketStatus.CANCELLED);
        assertThat(vnpayTransactions.findAll()).extracting(VnpayTransaction::getResult).contains(VnpayResult.NEEDS_REFUND);
    }

    @Test
    void latePaymentIsQueuedForRefundExactlyOnce() {
        TicketResponse bought = buyDayPass();
        clock.advance(Duration.ofMinutes(11));
        orders.expireOrders();
        long txnNo = TXN_NO.incrementAndGet();
        Map<String, String> late = callback(bought.payment().orderCode(), 40000, "00", txnNo);
        ipn(late);
        ipn(late);
        for (int i = 0; i < 3; i++) { // khách tải lại trang kết quả
            orders.handleVnpay(late, VnpayTransaction.Source.RETURN);
        }

        assertThat(vnpayTransactions.findAll()).filteredOn(t -> String.valueOf(txnNo).equals(t.getTransactionNo())).hasSize(1);
        PaymentTransaction refund = payments.findByPurposeAndReferenceIdAndStatus(PaymentPurpose.TICKET,
                bought.id().toString(), PaymentStatus.REFUND_PENDING).stream().reduce((a, b) -> {
                    throw new AssertionError("Ghi hoàn tiền hai lần");
                }).orElseThrow();
        assertThat(refund.getAmountVnd()).isEqualTo(40000);
        assertThat(paymentService.confirmRefunded(refund.getId()).getStatus()).isEqualTo(PaymentStatus.REFUNDED);
    }

    @Test
    void reconciliationCoversVnpay() {
        TicketResponse ok = buyDayPass();
        ipn(callback(ok.payment().orderCode(), 40000, "00", TXN_NO.incrementAndGet()));
        TicketResponse late = buyDayPass();
        ipn(callback(late.payment().orderCode(), 40000, "24", TXN_NO.incrementAndGet()));
        ipn(callback(late.payment().orderCode(), 40000, "00", TXN_NO.incrementAndGet()));

        Instant to = clock.instant().plusSeconds(60);
        var result = ReconciliationService.compareVnpay(START, to, vnpayTransactions.findPaidInPeriod(START, to),
                payments.findByMethodAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(PaymentMethod.VNPAY, START, to));
        assertThat(result.gatewayCount()).as("giao dịch khách huỷ không tính").isEqualTo(2);
        assertThat(result.matchedCount()).isEqualTo(1);
        assertThat(result.gatewayTotalVnd()).isEqualTo(80000).isEqualTo(result.systemTotalVnd());
        assertThat(result.mismatches()).singleElement().satisfies(m -> {
            assertThat(m.result()).isEqualTo(SepayResult.NEEDS_REFUND);
            assertThat(m.paymentId()).isNotNull();
            assertThat(m.reason()).startsWith("VNPay ");
        });
    }

    @Test
    void onlyConfiguredGatewaysAcceptOnlinePurchases() {
        // Phương thức thu tại chỗ không được dùng cổng
        assertThatThrownBy(() -> tickets.purchase(new PurchaseTicketRequest("DAY_1", 1, PaymentMethod.CASH)))
                .isInstanceOf(ResponseStatusException.class);
        // SePay chưa cấu hình trong test này
        assertThatThrownBy(() -> tickets.purchase(new PurchaseTicketRequest("DAY_1", 1, PaymentMethod.SEPAY_QR)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }
}

package com.metroticket_api.student;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import com.metroticket_api.ai.GeminiProps;
import com.metroticket_api.ai.StudentCardExtractor;
import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.notification.NotificationDispatcher;
import com.metroticket_api.student.StudentVerification.DecisionSource;
import com.metroticket_api.ticket.TicketProductRepository;
import com.metroticket_api.user.UserRepository;

/** Nhật ký duyệt hồ sơ phải ghi trạng thái TRƯỚC khi duyệt, không phải trạng thái sau khi đã đổi. */
class StudentApproveAuditTest {

    private static final Instant NOW = Instant.parse("2026-12-15T03:00:00Z");
    private static final LocalDate UNTIL = LocalDate.of(2027, 3, 1);

    private final StudentVerificationRepository verifications = mock(StudentVerificationRepository.class);
    private final StudentPolicyRepository policies = mock(StudentPolicyRepository.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private StudentVerificationService service;

    @BeforeEach
    void setUp() {
        StudentPolicy policy = mock(StudentPolicy.class, RETURNS_DEEP_STUBS);
        when(policy.getMaxValidityMonths()).thenReturn(12);
        when(policies.current()).thenReturn(policy);
        service = new StudentVerificationService(verifications, mock(StudentVerificationImageRepository.class), policies,
                mock(UserRepository.class), mock(TicketProductRepository.class), mock(StudentCardExtractor.class),
                mock(GeminiProps.class), mock(NotificationDispatcher.class), audit, Clock.fixed(NOW, ZoneOffset.UTC), 24);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(UUID.randomUUID().toString(), null, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private StudentVerification submitted(boolean queueForAi) {
        StudentVerification v = new StudentVerification(UUID.randomUUID(), "A", "SV1", "BK", "image/jpeg", NOW, queueForAi);
        when(verifications.findById(v.getId())).thenReturn(Optional.of(v));
        return v;
    }

    private void verifyLoggedFrom(StudentVerification v, String before) {
        verify(audit).log(eq("STUDENT_APPROVE"), anyString(), eq(v.getId()), any(), eq(before), eq("APPROVED"));
    }

    @Test
    void logsNeedsReviewAsPreviousStatus() {
        StudentVerification v = submitted(false);
        service.approve(v.getId(), UNTIL, null);
        verifyLoggedFrom(v, "NEEDS_REVIEW");
    }

    @Test
    void logsRejectedAsPreviousStatusWhenOverturningAi() {
        StudentVerification v = submitted(true);
        v.reject(DecisionSource.AI, "Thẻ hết hạn", null, null, NOW);
        service.approve(v.getId(), UNTIL, "Đã gia hạn");
        verifyLoggedFrom(v, "REJECTED");
    }
}

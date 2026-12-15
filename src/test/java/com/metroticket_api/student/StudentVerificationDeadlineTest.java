package com.metroticket_api.student;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.metroticket_api.ai.GeminiProps;
import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.user.UserRepository;

/** Thời gian chờ tự động có giới hạn: quá hạn hoặc hết lượt thử thì chuyển cho Manager, không kẹt vô hạn. */
class StudentVerificationDeadlineTest {

    private static final Instant SUBMITTED = Instant.parse("2026-12-15T03:00:00Z");

    private final StudentVerificationRepository verifications = mock(StudentVerificationRepository.class);
    private final StudentVerificationService service = mock(StudentVerificationService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final GeminiProps gemini = new GeminiProps(true, "k", "http://x", "m", "r", Duration.ofSeconds(10),
            Duration.ofSeconds(45), 3, Duration.ofSeconds(1), Duration.ofSeconds(10), 1024);
    private Instant now = SUBMITTED;
    private StudentVerificationProcessor processor;

    @BeforeEach
    void setUp() {
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        processor = new StudentVerificationProcessor(verifications, mock(StudentVerificationImageRepository.class),
                mock(StudentPolicyRepository.class), mock(UserRepository.class), service, gemini, audit, clock,
                Duration.ofMinutes(3));
    }

    private StudentVerification processing(int attempts) {
        StudentVerification v = new StudentVerification(UUID.randomUUID(), "A", "SV1", "BK", "image/jpeg", SUBMITTED, true);
        org.springframework.test.util.ReflectionTestUtils.setField(v, "status", StudentVerificationStatus.PROCESSING);
        org.springframework.test.util.ReflectionTestUtils.setField(v, "aiAttempts", attempts);
        when(verifications.findById(v.getId())).thenReturn(Optional.of(v));
        return v;
    }

    @Test
    void transientErrorWithinDeadlineIsRetried() {
        StudentVerification v = processing(1);
        now = SUBMITTED.plusSeconds(50);
        processor.fail(v.getId(), "timeout", true);
        assertThat(v.getStatus()).isEqualTo(StudentVerificationStatus.PENDING);
        assertThat(v.getAiNextAttemptAt()).isAfter(now);
    }

    @Test
    void errorAfterDeadlineGoesToManagerInsteadOfRetry() {
        StudentVerification v = processing(2);
        now = SUBMITTED.plusSeconds(179);
        processor.fail(v.getId(), "timeout", true);
        assertThat(v.getStatus()).isEqualTo(StudentVerificationStatus.NEEDS_REVIEW);
        verify(service).notifyReview(v);
    }

    @Test
    void lastAttemptOrPermanentErrorGoesToManager() {
        StudentVerification last = processing(3);
        processor.fail(last.getId(), "timeout", true);
        assertThat(last.getStatus()).isEqualTo(StudentVerificationStatus.NEEDS_REVIEW);

        StudentVerification permanent = processing(1);
        processor.fail(permanent.getId(), "bị chặn", false);
        assertThat(permanent.getStatus()).isEqualTo(StudentVerificationStatus.NEEDS_REVIEW);
    }

    @Test
    void queuedRecordPastDeadlineIsEscalatedEvenWhenAiIsOff() {
        StudentVerification stuck = new StudentVerification(UUID.randomUUID(), "A", "SV1", "BK", "image/jpeg", SUBMITTED, true);
        when(verifications.lockOverdueQueued(any())).thenReturn(List.of(stuck.getId()));
        when(verifications.findAllById(List.of(stuck.getId()))).thenReturn(List.of(stuck));
        now = SUBMITTED.plus(Duration.ofMinutes(4));

        assertThat(processor.escalateOverdue()).isEqualTo(1);

        assertThat(stuck.getStatus()).isEqualTo(StudentVerificationStatus.NEEDS_REVIEW);
        assertThat(stuck.getDecisionReasons()).contains("3 phút");
        verify(service).notifyReview(stuck);
        verify(audit).log(anyString(), anyString(), any(), anyString());
    }
}

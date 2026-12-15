package com.metroticket_api.student;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.metroticket_api.ai.GeminiProps;
import com.metroticket_api.ai.StudentCardExtraction;
import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.student.StudentPolicyEvaluator.Decision;
import com.metroticket_api.student.StudentPolicyEvaluator.Declared;
import com.metroticket_api.student.StudentVerification.DecisionSource;
import com.metroticket_api.user.UserRepository;

/**
 * Các bước có transaction của worker (tách bean để @Transactional chạy qua proxy). Lời gọi AI nằm NGOÀI transaction
 * để không giữ kết nối DB hàng chục giây.
 */
@Component
public class StudentVerificationProcessor {

    private static final Logger log = LoggerFactory.getLogger(StudentVerificationProcessor.class);
    /** PROCESSING quá mốc này (worker chết, restart) thì trả về hàng đợi. */
    static final Duration STALE_AFTER = Duration.ofMinutes(5);

    public record Job(UUID id, byte[] image, String mimeType, int attempts) {
    }

    private final StudentVerificationRepository verifications;
    private final StudentVerificationImageRepository images;
    private final StudentPolicyRepository policies;
    private final UserRepository users;
    private final StudentVerificationService service;
    private final GeminiProps gemini;
    private final AuditLogService audit;
    private final Clock clock;
    private final Duration aiDeadline;

    public StudentVerificationProcessor(StudentVerificationRepository verifications,
            StudentVerificationImageRepository images, StudentPolicyRepository policies, UserRepository users,
            StudentVerificationService service, GeminiProps gemini, AuditLogService audit, Clock clock,
            @Value("${app.student.ai-deadline:3m}") Duration aiDeadline) {
        this.verifications = verifications;
        this.images = images;
        this.policies = policies;
        this.users = users;
        this.service = service;
        this.gemini = gemini;
        this.audit = audit;
        this.clock = clock;
        this.aiDeadline = aiDeadline;
    }

    @Transactional
    public List<UUID> claim(int limit) {
        Instant now = clock.instant();
        int released = verifications.releaseStale(now.minus(STALE_AFTER), now);
        if (released > 0) {
            log.warn("Trả {} hồ sơ sinh viên PROCESSING quá hạn về hàng đợi", released);
        }
        List<UUID> ids = verifications.lockDue(now, limit);
        if (!ids.isEmpty()) {
            verifications.markProcessing(ids, now);
        }
        return ids;
    }

    @Transactional(readOnly = true)
    public Job load(UUID id) {
        StudentVerification v = verifications.findById(id).orElse(null);
        if (v == null || v.getStatus() != StudentVerificationStatus.PROCESSING) {
            return null;
        }
        byte[] image = images.findById(id).map(StudentVerificationImage::getContent).orElse(null);
        return new Job(id, image, v.getImageMimeType(), v.getAiAttempts());
    }

    /** Executor đầy: trả hồ sơ về hàng đợi ngay, không tính là một lần thử. */
    @Transactional
    public void requeue(UUID id) {
        verifications.findById(id).filter(v -> v.getStatus() == StudentVerificationStatus.PROCESSING)
                .ifPresent(v -> v.retryLater(v.getAiError(), clock.instant().plusSeconds(10)));
    }

    @Transactional
    public void complete(UUID id, StudentCardExtraction ai) {
        StudentVerification v = verifications.findById(id).orElse(null);
        if (v == null || v.getStatus() != StudentVerificationStatus.PROCESSING) {
            return;
        }
        Instant now = clock.instant();
        v.recordAi(ai, now);
        StudentPolicy policy = policies.current();
        String accountName = users.findById(v.getUserId()).map(u -> u.getFullName()).orElse(null);
        LocalDate today = LocalDate.ofInstant(now, StudentVerificationService.VIETNAM);
        Decision decision = StudentPolicyEvaluator.evaluate(policy,
                new Declared(v.getDeclaredFullName(), v.getDeclaredStudentCode(), v.getDeclaredSchool(), accountName),
                ai, today);
        // Một thẻ không được tự duyệt cho nhiều tài khoản: trùng mã với tài khoản khác thì chuyển người xem
        if (decision.outcome() == StudentPolicyEvaluator.Outcome.APPROVE
                && (service.codeUsedByOther(v.getUserId(), v.getDeclaredStudentCode(), v.getDeclaredSchool(), today, false)
                        || service.codeUsedByOther(v.getUserId(), ai.studentCode(), v.getDeclaredSchool(), today, false))) {
            decision = new Decision(StudentPolicyEvaluator.Outcome.REVIEW,
                    List.of("Mã sinh viên đã được xác thực cho tài khoản khác"), null);
        }
        String reasons = String.join("; ", decision.reasons());
        switch (decision.outcome()) {
            case APPROVE -> {
                v.approve(DecisionSource.AI, decision.approvedUntil(), reasons, null, null, now);
                service.notifyApproved(v, policy);
            }
            case REJECT -> {
                v.reject(DecisionSource.AI, reasons, null, null, now);
                service.notifyRejected(v, reasons);
            }
            case REVIEW -> {
                v.needsReview(reasons, null);
                service.notifyReview(v);
            }
        }
        audit.log("STUDENT_AI_" + decision.outcome(), "student_verification", id,
                "AI xử lý hồ sơ của tài khoản " + v.getUserId() + " → " + v.getStatus() + " | " + reasons);
        log.info("Hồ sơ sinh viên {} → {} ({})", id, v.getStatus(), reasons);
    }

    /**
     * Lỗi tạm thời còn lượt thử và còn trong hạn xử lý tự động → thử lại sau (backoff tăng dần); hết lượt, quá hạn
     * hoặc lỗi cố định → chuyển người duyệt, không để sinh viên chờ vô hạn.
     */
    @Transactional
    public void fail(UUID id, String error, boolean retryable) {
        StudentVerification v = verifications.findById(id).orElse(null);
        if (v == null || v.getStatus() != StudentVerificationStatus.PROCESSING) {
            return;
        }
        Instant now = clock.instant();
        Instant retryAt = now.plus(gemini.retryBackoff().multipliedBy(v.getAiAttempts()));
        boolean inTime = retryAt.isBefore(v.getSubmittedAt().plus(aiDeadline));
        if (retryable && v.getAiAttempts() < gemini.maxAttempts() && inTime) {
            v.retryLater(error, retryAt);
            return;
        }
        v.needsReview("AI không xử lý được hồ sơ, chuyển duyệt tay", error);
        audit.log("STUDENT_AI_ESCALATE", "student_verification", id,
                "AI lỗi sau " + v.getAiAttempts() + " lần thử, chuyển duyệt tay | " + error);
        service.notifyReview(v);
    }

    /**
     * Hồ sơ vẫn nằm trong hàng đợi quá {@code app.student.ai-deadline} kể từ lần xếp hàng gần nhất (lúc nộp, lúc hẹn
     * thử lại, hoặc lúc người duyệt cho AI đọc lại) vì AI tắt hay hàng đợi dồn ứ thì chuyển cho người duyệt. Giữ thời
     * gian chờ tự động có giới hạn rõ ràng.
     */
    @Transactional
    public int escalateOverdue() {
        Instant now = clock.instant();
        List<UUID> ids = verifications.lockOverdueQueued(now.minus(aiDeadline));
        for (StudentVerification v : verifications.findAllById(ids)) {
            v.needsReview("AI chưa có kết quả sau " + aiDeadline.toMinutes() + " phút, chuyển duyệt tay", null);
            audit.log("STUDENT_AI_TIMEOUT", "student_verification", v.getId(),
                    "Quá " + aiDeadline.toMinutes() + " phút chưa có kết quả AI, chuyển duyệt tay");
            service.notifyReview(v);
        }
        if (!ids.isEmpty()) {
            log.warn("Chuyển {} hồ sơ sinh viên quá hạn xử lý tự động sang duyệt tay", ids.size());
        }
        return ids.size();
    }
}

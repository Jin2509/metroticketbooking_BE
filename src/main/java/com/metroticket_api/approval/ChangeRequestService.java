package com.metroticket_api.approval;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import com.metroticket_api.approval.ChangeRequest.Status;
import com.metroticket_api.approval.ChangeRequest.Type;
import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.rbac.PermissionCodes;
import com.metroticket_api.security.CurrentUser;
import com.metroticket_api.student.StudentDtos.PolicyResponse;
import com.metroticket_api.student.StudentDtos.UpdatePolicyRequest;
import com.metroticket_api.student.StudentPolicyService;
import com.metroticket_api.system.SystemParamService;

/**
 * Duyệt hai lớp (maker-checker) cho cấu hình ảnh hưởng tới tiền và quyền lợi: quy tắc xác thực sinh viên và tham số
 * hệ thống. Người có quyền sửa (Admin) chỉ tạo đề xuất; thay đổi chỉ có hiệu lực khi một người KHÁC có quyền duyệt
 * (Manager) đồng ý. Mọi bước đều ghi nhật ký.
 */
@Service
public class ChangeRequestService {

    static final String POLICY_TARGET = "POLICY";

    public record ParamChange(String key, int value, Instant effectiveFrom) {
    }

    public record View(UUID id, Type type, String targetKey, String summary, Status status, UUID proposedBy,
            Instant proposedAt, UUID reviewedBy, Instant reviewedAt, String reviewNote) {
        static View of(ChangeRequest c) {
            return new View(c.getId(), c.getType(), c.getTargetKey(), c.getSummary(), c.getStatus(), c.getProposedBy(),
                    c.getProposedAt(), c.getReviewedBy(), c.getReviewedAt(), c.getReviewNote());
        }
    }

    private final ChangeRequestRepository requests;
    private final StudentPolicyService policies;
    private final SystemParamService params;
    private final AuditLogService audit;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ChangeRequestService(ChangeRequestRepository requests, StudentPolicyService policies,
            SystemParamService params, AuditLogService audit, ObjectMapper mapper, Clock clock) {
        this.requests = requests;
        this.policies = policies;
        this.params = params;
        this.audit = audit;
        this.mapper = mapper;
        this.clock = clock;
    }

    // ===================== Đề xuất =====================

    @Transactional
    public View proposeStudentPolicy(UpdatePolicyRequest request) {
        policies.validate(request);
        PolicyResponse current = policies.get();
        String summary = diffSummary(current, request);
        ChangeRequest saved = save(Type.STUDENT_POLICY, POLICY_TARGET, summary, json(request), request.version());
        audit.log("STUDENT_POLICY_PROPOSE", "change_request", saved.getId(), summary, json(current), json(request));
        return View.of(saved);
    }

    @Transactional
    public View proposeSystemParam(String rawKey, int value, Instant effectiveFrom) {
        String key = params.validate(rawKey, value, effectiveFrom);
        String summary = key + " → " + value + (effectiveFrom == null ? " (áp dụng ngay khi được duyệt)" : " từ " + effectiveFrom);
        ChangeRequest saved = save(Type.SYSTEM_PARAM, key, summary, json(new ParamChange(key, value, effectiveFrom)), null);
        audit.log("SYSTEM_PARAM_PROPOSE", "change_request", saved.getId(), summary);
        return View.of(saved);
    }

    private ChangeRequest save(Type type, String target, String summary, String payload, Long baseVersion) {
        if (requests.existsByTypeAndTargetKeyAndStatus(type, target, Status.PENDING)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Đã có một đề xuất cho " + target + " đang chờ duyệt, hãy huỷ hoặc đợi kết quả");
        }
        return requests.saveAndFlush(new ChangeRequest(type, target, truncate(summary, 1000), payload, baseVersion,
                CurrentUser.id(), clock.instant()));
    }

    // ===================== Duyệt =====================

    @Transactional
    public View approve(UUID id, String note) {
        ChangeRequest c = pending(id);
        requireApprover(c);
        switch (c.getType()) {
            case STUDENT_POLICY -> {
                UpdatePolicyRequest request = read(c.getPayload(), UpdatePolicyRequest.class);
                if (!Objects.equals(c.getBaseVersion(), policies.get().version())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Quy tắc đã thay đổi từ lúc đề xuất, hãy từ chối đề xuất này để Admin gửi lại");
                }
                policies.update(request);
            }
            case SYSTEM_PARAM -> {
                ParamChange change = read(c.getPayload(), ParamChange.class);
                Instant now = clock.instant();
                // Mốc áp dụng đã trôi qua trong lúc chờ duyệt thì áp dụng từ lúc duyệt
                Instant from = change.effectiveFrom() == null || change.effectiveFrom().isBefore(now) ? null
                        : change.effectiveFrom();
                params.update(change.key(), change.value(), from);
            }
        }
        c.decide(Status.APPROVED, CurrentUser.id(), blankToNull(note), clock.instant());
        audit.log("CHANGE_REQUEST_APPROVE", "change_request", c.getId(), c.getType() + ": " + c.getSummary());
        return View.of(c);
    }

    @Transactional
    public View reject(UUID id, String reason) {
        ChangeRequest c = pending(id);
        requireApprover(c);
        c.decide(Status.REJECTED, CurrentUser.id(), reason.trim(), clock.instant());
        audit.log("CHANGE_REQUEST_REJECT", "change_request", c.getId(), c.getType() + ": " + c.getSummary()
                + " | Lý do: " + reason.trim());
        return View.of(c);
    }

    /** Người đề xuất tự rút lại đề xuất đang chờ. */
    @Transactional
    public View cancel(UUID id) {
        ChangeRequest c = pending(id);
        if (!Objects.equals(c.getProposedBy(), CurrentUser.id())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ người đề xuất mới huỷ được đề xuất này");
        }
        c.decide(Status.CANCELLED, CurrentUser.id(), null, clock.instant());
        audit.log("CHANGE_REQUEST_CANCEL", "change_request", c.getId(), c.getType() + ": " + c.getSummary());
        return View.of(c);
    }

    @Transactional(readOnly = true)
    public Page<View> list(Type type, Status status, Pageable pageable) {
        EnumSet<Type> visible = EnumSet.noneOf(Type.class);
        if (CurrentUser.hasAuthority(PermissionCodes.STUDENT_POLICY_MANAGE)
                || CurrentUser.hasAuthority(PermissionCodes.STUDENT_POLICY_APPROVE)) {
            visible.add(Type.STUDENT_POLICY);
        }
        if (CurrentUser.hasAuthority(PermissionCodes.SYSTEM_PARAM_MANAGE)
                || CurrentUser.hasAuthority(PermissionCodes.SYSTEM_PARAM_APPROVE)) {
            visible.add(Type.SYSTEM_PARAM);
        }
        if (type != null) {
            visible.retainAll(EnumSet.of(type));
        }
        if (visible.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Không có quyền xem loại đề xuất này");
        }
        return requests.search(visible, status, pageable).map(View::of);
    }

    // ===================== Helpers =====================

    private ChangeRequest pending(UUID id) {
        ChangeRequest c = requests.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy đề xuất"));
        if (c.getStatus() != Status.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Đề xuất đã ở trạng thái " + c.getStatus());
        }
        return c;
    }

    /** Có quyền duyệt đúng loại và không phải người đề xuất. */
    private static void requireApprover(ChangeRequest c) {
        String needed = c.getType() == Type.STUDENT_POLICY ? PermissionCodes.STUDENT_POLICY_APPROVE
                : PermissionCodes.SYSTEM_PARAM_APPROVE;
        if (!CurrentUser.hasAuthority(needed)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Không đủ quyền duyệt loại đề xuất này");
        }
        if (Objects.equals(CurrentUser.id(), c.getProposedBy())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Không được tự duyệt đề xuất của chính mình");
        }
    }

    /** "trường: giá trị cũ → giá trị mới" cho các trường thật sự đổi. */
    private String diffSummary(PolicyResponse current, UpdatePolicyRequest request) {
        Map<String, Object> before = mapper.convertValue(current, new TypeReference<>() { });
        Map<String, Object> asked = mapper.convertValue(request, new TypeReference<>() { });
        List<String> changes = new ArrayList<>();
        asked.forEach((field, value) -> {
            if (value != null && !"version".equals(field) && !Objects.equals(normalize(before.get(field)), normalize(value))) {
                changes.add(field + ": " + before.get(field) + " → " + value);
            }
        });
        if (changes.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Không có thay đổi nào so với quy tắc hiện tại");
        }
        return String.join("; ", changes);
    }

    /** So sánh số theo giá trị (0.85 và 0.850 là một). */
    private static Object normalize(Object v) {
        return v instanceof Number n ? new java.math.BigDecimal(n.toString()).stripTrailingZeros() : v;
    }

    private String json(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (JacksonException e) {
            throw new IllegalStateException("Không ghi được JSON", e);
        }
    }

    private <T> T read(String payload, Class<T> type) {
        try {
            return mapper.readValue(payload, type);
        } catch (JacksonException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Nội dung đề xuất bị hỏng", e);
        }
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}

package com.metroticket_api.approval;

import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.metroticket_api.approval.ChangeRequest.Status;
import com.metroticket_api.approval.ChangeRequest.Type;
import com.metroticket_api.approval.ChangeRequestService.View;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/admin/change-requests")
@org.springframework.validation.annotation.Validated
@Tag(name = "Change requests", description = "Đề xuất thay đổi quy tắc sinh viên và tham số hệ thống, cần người khác duyệt")
public class ChangeRequestController {

    public record DecisionRequest(@Size(max = 1000) String note) {
    }

    public record RejectRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    private static final String ANY = "hasAnyAuthority('STUDENT_POLICY_MANAGE', 'STUDENT_POLICY_APPROVE', "
            + "'SYSTEM_PARAM_MANAGE', 'SYSTEM_PARAM_APPROVE')";
    private static final String APPROVER = "hasAnyAuthority('STUDENT_POLICY_APPROVE', 'SYSTEM_PARAM_APPROVE')";

    private final ChangeRequestService service;

    public ChangeRequestController(ChangeRequestService service) {
        this.service = service;
    }

    @Operation(summary = "Danh sách đề xuất", description = "Chỉ thấy loại mà mình có quyền sửa hoặc duyệt.")
    @PreAuthorize(ANY)
    @GetMapping
    public Page<View> list(@RequestParam(required = false) Type type, @RequestParam(required = false) Status status,
            @PageableDefault(size = 20) Pageable pageable) {
        return service.list(type, status, pageable);
    }

    @PreAuthorize(APPROVER)
    @PostMapping("/{id}/approve")
    public View approve(@PathVariable UUID id, @Valid @RequestBody(required = false) DecisionRequest request) {
        return service.approve(id, request == null ? null : request.note());
    }

    @PreAuthorize(APPROVER)
    @PostMapping("/{id}/reject")
    public View reject(@PathVariable UUID id, @Valid @RequestBody RejectRequest request) {
        return service.reject(id, request.reason());
    }

    @PreAuthorize("hasAnyAuthority('STUDENT_POLICY_MANAGE', 'SYSTEM_PARAM_MANAGE')")
    @PostMapping("/{id}/cancel")
    public View cancel(@PathVariable UUID id) {
        return service.cancel(id);
    }
}

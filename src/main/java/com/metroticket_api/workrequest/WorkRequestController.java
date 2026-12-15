package com.metroticket_api.workrequest;

import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/admin/work-requests")
@Validated
@Tag(name = "Work requests", description = "Yêu cầu công việc Manager gửi cho Admin")
public class WorkRequestController {

    public record CreateBody(@NotNull WorkRequest.Category category, @NotBlank @Size(max = 120) String title,
            @NotBlank @Size(max = 5000) String description, @NotNull WorkRequest.Priority priority,
            java.time.LocalDate dueDate) {
    }

    public record TextBody(@NotBlank @Size(max = 3000) String text) {
    }

    private final WorkRequestService service;

    public WorkRequestController(WorkRequestService service) {
        this.service = service;
    }

    @PreAuthorize("hasAuthority('WORK_REQUEST_VIEW')")
    @GetMapping
    public Page<WorkRequestService.View> list(@RequestParam(required = false) WorkRequest.Status status,
            @PageableDefault(size = 50, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return service.list(status, pageable);
    }

    @PreAuthorize("hasAuthority('WORK_REQUEST_CREATE')")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WorkRequestService.View create(@Valid @RequestBody CreateBody body) {
        return service.create(new WorkRequestService.CreateRequest(body.category(), body.title(), body.description(),
                body.priority(), body.dueDate()));
    }

    @PreAuthorize("hasAuthority('WORK_REQUEST_HANDLE')")
    @PostMapping("/{id}/start")
    public WorkRequestService.View start(@PathVariable UUID id) {
        return service.start(id);
    }

    @PreAuthorize("hasAuthority('WORK_REQUEST_HANDLE')")
    @PostMapping("/{id}/request-info")
    public WorkRequestService.View askForInfo(@PathVariable UUID id, @Valid @RequestBody TextBody body) {
        return service.askForInfo(id, body.text());
    }

    @PreAuthorize("hasAuthority('WORK_REQUEST_RESPOND')")
    @PostMapping("/{id}/respond")
    public WorkRequestService.View respond(@PathVariable UUID id, @Valid @RequestBody TextBody body) {
        return service.respond(id, body.text());
    }

    @PreAuthorize("hasAuthority('WORK_REQUEST_HANDLE')")
    @PostMapping("/{id}/resolve")
    public WorkRequestService.View resolve(@PathVariable UUID id, @Valid @RequestBody TextBody body) {
        return service.resolve(id, body.text());
    }

    @PreAuthorize("hasAuthority('WORK_REQUEST_HANDLE')")
    @PostMapping("/{id}/decline")
    public WorkRequestService.View decline(@PathVariable UUID id, @Valid @RequestBody TextBody body) {
        return service.decline(id, body.text());
    }

    @PreAuthorize("hasAuthority('WORK_REQUEST_RESPOND')")
    @PostMapping("/{id}/confirm")
    public WorkRequestService.View confirm(@PathVariable UUID id) {
        return service.confirm(id);
    }

    @PreAuthorize("hasAuthority('WORK_REQUEST_RESPOND')")
    @PostMapping("/{id}/reopen")
    public WorkRequestService.View reopen(@PathVariable UUID id, @Valid @RequestBody TextBody body) {
        return service.reopen(id, body.text());
    }
}

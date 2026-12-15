package com.metroticket_api.workrequest;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.rbac.PermissionCodes;
import com.metroticket_api.security.CurrentUser;

@Service
public class WorkRequestService {

    public record CreateRequest(WorkRequest.Category category, String title, String description,
            WorkRequest.Priority priority, LocalDate dueDate) {
    }

    public record View(UUID id, WorkRequest.Category category, String title, String description,
            WorkRequest.Priority priority, LocalDate dueDate, WorkRequest.Status status,
            UUID createdBy, Instant createdAt, UUID handledBy, String infoRequest, String managerResponse,
            String resolution, String reopenReason, Instant updatedAt) {
        static View of(WorkRequest request) {
            return new View(request.getId(), request.getCategory(), request.getTitle(), request.getDescription(),
                    request.getPriority(), request.getDueDate(), request.getStatus(), request.getCreatedBy(),
                    request.getCreatedAt(), request.getHandledBy(), request.getInfoRequest(),
                    request.getManagerResponse(), request.getResolution(), request.getReopenReason(),
                    request.getUpdatedAt());
        }
    }

    private final WorkRequestRepository requests;
    private final AuditLogService audit;
    private final Clock clock;

    public WorkRequestService(WorkRequestRepository requests, AuditLogService audit, Clock clock) {
        this.requests = requests;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public View create(CreateRequest input) {
        Instant now = clock.instant();
        WorkRequest request = new WorkRequest(UUID.randomUUID(), input.category(), input.title().trim(),
                input.description().trim(), input.priority(), input.dueDate(), CurrentUser.id(), now);
        request = requests.save(request);
        audit.log("WORK_REQUEST_CREATE", "work_request", request.getId(), request.getTitle());
        return View.of(request);
    }

    @Transactional(readOnly = true)
    public Page<View> list(WorkRequest.Status status, Pageable pageable) {
        Page<WorkRequest> page = CurrentUser.hasAuthority(PermissionCodes.WORK_REQUEST_HANDLE)
                ? requests.searchAll(status, pageable)
                : requests.searchMine(CurrentUser.id(), status, pageable);
        return page.map(View::of);
    }

    @Transactional
    public View start(UUID id) {
        WorkRequest request = require(id);
        requireStatus(request, WorkRequest.Status.OPEN);
        Instant now = clock.instant();
        request.start(CurrentUser.id(), now);
        audit.log("WORK_REQUEST_START", "work_request", id, request.getTitle());
        return View.of(request);
    }

    @Transactional
    public View askForInfo(UUID id, String question) {
        WorkRequest request = require(id);
        requireStatus(request, WorkRequest.Status.IN_PROGRESS);
        request.askForInfo(question.trim(), clock.instant());
        audit.log("WORK_REQUEST_NEEDS_INFO", "work_request", id, question.trim());
        return View.of(request);
    }

    @Transactional
    public View respond(UUID id, String response) {
        WorkRequest request = requireOwned(id);
        requireStatus(request, WorkRequest.Status.NEEDS_INFO);
        request.respond(response.trim(), clock.instant());
        audit.log("WORK_REQUEST_RESPOND", "work_request", id, response.trim());
        return View.of(request);
    }

    @Transactional
    public View resolve(UUID id, String result) {
        WorkRequest request = require(id);
        requireStatus(request, WorkRequest.Status.IN_PROGRESS);
        request.resolve(result.trim(), clock.instant());
        audit.log("WORK_REQUEST_RESOLVE", "work_request", id, result.trim());
        return View.of(request);
    }

    @Transactional
    public View decline(UUID id, String reason) {
        WorkRequest request = require(id);
        if (!java.util.Set.of(WorkRequest.Status.OPEN, WorkRequest.Status.IN_PROGRESS,
                WorkRequest.Status.NEEDS_INFO).contains(request.getStatus())) {
            conflict(request);
        }
        request.decline(reason.trim(), clock.instant());
        audit.log("WORK_REQUEST_DECLINE", "work_request", id, reason.trim());
        return View.of(request);
    }

    @Transactional
    public View confirm(UUID id) {
        WorkRequest request = requireOwned(id);
        requireStatus(request, WorkRequest.Status.RESOLVED);
        request.confirm(clock.instant());
        audit.log("WORK_REQUEST_CONFIRM", "work_request", id, request.getTitle());
        return View.of(request);
    }

    @Transactional
    public View reopen(UUID id, String reason) {
        WorkRequest request = requireOwned(id);
        if (!java.util.Set.of(WorkRequest.Status.RESOLVED, WorkRequest.Status.DECLINED)
                .contains(request.getStatus())) {
            conflict(request);
        }
        request.reopen(reason.trim(), clock.instant());
        audit.log("WORK_REQUEST_REOPEN", "work_request", id, reason.trim());
        return View.of(request);
    }

    private WorkRequest require(UUID id) {
        return requests.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy yêu cầu"));
    }

    private WorkRequest requireOwned(UUID id) {
        WorkRequest request = require(id);
        if (!Objects.equals(request.getCreatedBy(), CurrentUser.id())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy yêu cầu");
        }
        return request;
    }

    private static void requireStatus(WorkRequest request, WorkRequest.Status expected) {
        if (request.getStatus() != expected) conflict(request);
    }

    private static void conflict(WorkRequest request) {
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Yêu cầu đã đổi trạng thái thành " + request.getStatus());
    }
}

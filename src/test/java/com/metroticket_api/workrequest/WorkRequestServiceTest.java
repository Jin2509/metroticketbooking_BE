package com.metroticket_api.workrequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.audit.AuditLogService;

class WorkRequestServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-15T03:00:00Z");
    private final WorkRequestRepository repo = mock(WorkRequestRepository.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final UUID manager = UUID.randomUUID();
    private final UUID admin = UUID.randomUUID();
    private WorkRequestService service;

    @BeforeEach
    void setUp() {
        service = new WorkRequestService(repo, audit, Clock.fixed(NOW, ZoneOffset.UTC));
        when(repo.save(any(WorkRequest.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static void loginAs(UUID id, String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(id.toString(),
                null, java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }

    private WorkRequest create() {
        loginAs(manager, "WORK_REQUEST_CREATE");
        var view = service.create(new WorkRequestService.CreateRequest(WorkRequest.Category.OPERATION,
                "Cập nhật lịch chạy", "Điều chỉnh giờ chạy tuyến.", WorkRequest.Priority.HIGH,
                LocalDate.of(2026, 12, 31)));
        var request = new WorkRequest(view.id(), view.category(), view.title(), view.description(), view.priority(),
                view.dueDate(), manager, NOW);
        when(repo.findByIdForUpdate(view.id())).thenReturn(Optional.of(request));
        return request;
    }

    @Test
    void persistsStructuredRequestAndWorkflowFieldsWithoutThreadMessages() {
        WorkRequest request = create();

        loginAs(admin, "WORK_REQUEST_HANDLE");
        var started = service.start(request.getId());
        var waiting = service.askForInfo(request.getId(), "Cần xác nhận ngày áp dụng.");

        loginAs(manager, "WORK_REQUEST_RESPOND");
        var resumed = service.respond(request.getId(), "Áp dụng từ đầu tháng sau.");

        loginAs(admin, "WORK_REQUEST_HANDLE");
        var resolved = service.resolve(request.getId(), "Đã cập nhật cấu hình.");

        loginAs(manager, "WORK_REQUEST_RESPOND");
        var done = service.confirm(request.getId());

        assertThat(started.status()).isEqualTo(WorkRequest.Status.IN_PROGRESS);
        assertThat(waiting).satisfies(view -> {
            assertThat(view.status()).isEqualTo(WorkRequest.Status.NEEDS_INFO);
            assertThat(view.infoRequest()).isEqualTo("Cần xác nhận ngày áp dụng.");
        });
        assertThat(resumed).satisfies(view -> {
            assertThat(view.status()).isEqualTo(WorkRequest.Status.IN_PROGRESS);
            assertThat(view.managerResponse()).isEqualTo("Áp dụng từ đầu tháng sau.");
        });
        assertThat(resolved.resolution()).isEqualTo("Đã cập nhật cấu hình.");
        assertThat(done.status()).isEqualTo(WorkRequest.Status.DONE);
    }

    @Test
    void onlyRequestCreatorCanRespondOrReopen() {
        WorkRequest request = create();
        loginAs(admin, "WORK_REQUEST_HANDLE");
        service.start(request.getId());
        service.askForInfo(request.getId(), "Bổ sung thông tin.");

        loginAs(UUID.randomUUID(), "WORK_REQUEST_RESPOND");
        assertThatThrownBy(() -> service.respond(request.getId(), "Nội dung"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Không tìm thấy yêu cầu");
    }

    @Test
    void rejectsTransitionsThatDoNotMatchCurrentStatus() {
        WorkRequest request = create();
        loginAs(admin, "WORK_REQUEST_HANDLE");

        assertThatThrownBy(() -> service.resolve(request.getId(), "Đã xong"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("OPEN");
    }
}

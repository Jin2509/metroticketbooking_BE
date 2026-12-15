package com.metroticket_api.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

import com.metroticket_api.approval.ChangeRequest.Status;
import com.metroticket_api.approval.ChangeRequest.Type;
import com.metroticket_api.audit.AuditLogService;
import com.metroticket_api.student.StudentDtos.PolicyResponse;
import com.metroticket_api.student.StudentDtos.UpdatePolicyRequest;
import com.metroticket_api.student.StudentPolicyService;
import com.metroticket_api.system.SystemParamService;

/** Quy trình duyệt hai lớp: người đề xuất không tự duyệt được, chưa duyệt thì chưa có hiệu lực. */
class ChangeRequestServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-15T03:00:00Z");

    private final ChangeRequestRepository repo = mock(ChangeRequestRepository.class);
    private final StudentPolicyService policies = mock(StudentPolicyService.class);
    private final SystemParamService params = mock(SystemParamService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private ChangeRequestService service;
    private final UUID admin = UUID.randomUUID();
    private final UUID manager = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new ChangeRequestService(repo, policies, params, audit, JsonMapper.builder().build(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(repo.saveAndFlush(any(ChangeRequest.class))).thenAnswer(i -> i.getArgument(0));
        when(policies.get()).thenReturn(policy(3L, 50));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static PolicyResponse policy(long version, int discount) {
        return new PolicyResponse(true, true, new BigDecimal("0.85"), List.of(), true, true, true, true, false, 12, 12,
                discount, List.of("MONTH_1"), 3, 30, false, null, null, null, version);
    }

    private static UpdatePolicyRequest discountTo(long version, int percent) {
        return new UpdatePolicyRequest(version, null, null, null, null, null, null, null, null, null, null, null, percent,
                null, null, null);
    }

    private void loginAs(UUID id, String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(id.toString(), null,
                java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }

    private ChangeRequest pendingPolicy() {
        loginAs(admin, "STUDENT_POLICY_MANAGE");
        var view = service.proposeStudentPolicy(discountTo(3, 100));
        var saved = new ChangeRequest(Type.STUDENT_POLICY, "POLICY", view.summary(),
                "{\"version\":3,\"discountPercent\":100}", 3L, admin, NOW);
        when(repo.findById(saved.getId())).thenReturn(Optional.of(saved));
        return saved;
    }

    @Test
    void proposingPolicyChangeDoesNotApplyIt() {
        loginAs(admin, "STUDENT_POLICY_MANAGE");
        var view = service.proposeStudentPolicy(discountTo(3, 100));

        assertThat(view.status()).isEqualTo(Status.PENDING);
        assertThat(view.summary()).contains("discountPercent").contains("50").contains("100");
        verify(policies, never()).update(any());
    }

    @Test
    void proposingNoRealChangeIsRejected() {
        loginAs(admin, "STUDENT_POLICY_MANAGE");
        assertThatThrownBy(() -> service.proposeStudentPolicy(discountTo(3, 50)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Không có thay đổi");
    }

    @Test
    void secondPendingProposalForSameTargetIsRejected() {
        when(repo.existsByTypeAndTargetKeyAndStatus(Type.STUDENT_POLICY, "POLICY", Status.PENDING)).thenReturn(true);
        loginAs(admin, "STUDENT_POLICY_MANAGE");
        assertThatThrownBy(() -> service.proposeStudentPolicy(discountTo(3, 100)))
                .hasMessageContaining("đang chờ duyệt");
    }

    @Test
    void proposerCannotApproveOwnRequestEvenWithApprovePermission() {
        ChangeRequest c = pendingPolicy();
        loginAs(admin, "STUDENT_POLICY_MANAGE", "STUDENT_POLICY_APPROVE");
        assertThatThrownBy(() -> service.approve(c.getId(), null)).hasMessageContaining("tự duyệt");
        verify(policies, never()).update(any());
    }

    @Test
    void userWithoutApprovePermissionCannotApprove() {
        ChangeRequest c = pendingPolicy();
        loginAs(manager, "STUDENT_VERIFY");
        assertThatThrownBy(() -> service.approve(c.getId(), null)).hasMessageContaining("Không đủ quyền");
        verify(policies, never()).update(any());
    }

    @Test
    void managerApprovalAppliesThePolicy() {
        ChangeRequest c = pendingPolicy();
        loginAs(manager, "STUDENT_POLICY_APPROVE");

        var view = service.approve(c.getId(), "OK");

        assertThat(view.status()).isEqualTo(Status.APPROVED);
        assertThat(view.reviewedBy()).isEqualTo(manager);
        verify(policies).update(any(UpdatePolicyRequest.class));
    }

    @Test
    void staleProposalCannotBeApproved() {
        ChangeRequest c = pendingPolicy();
        when(policies.get()).thenReturn(policy(4L, 50)); // có người đổi quy tắc trong lúc chờ duyệt
        loginAs(manager, "STUDENT_POLICY_APPROVE");
        assertThatThrownBy(() -> service.approve(c.getId(), null)).hasMessageContaining("đã thay đổi");
        verify(policies, never()).update(any());
    }

    @Test
    void rejectedRequestIsNeverApplied() {
        ChangeRequest c = pendingPolicy();
        loginAs(manager, "STUDENT_POLICY_APPROVE");
        var view = service.reject(c.getId(), "Giảm 100% là quá cao");
        assertThat(view.status()).isEqualTo(Status.REJECTED);
        verify(policies, never()).update(any());
        assertThatThrownBy(() -> service.approve(c.getId(), null)).hasMessageContaining("REJECTED");
    }

    @Test
    void systemParamIsOnlyChangedAfterApprovalAndPastDeadlineAppliesNow() {
        when(params.validate("CPOINT_PER_CHECKIN", 70, null)).thenReturn("CPOINT_PER_CHECKIN");
        loginAs(admin, "SYSTEM_PARAM_MANAGE");
        var view = service.proposeSystemParam("CPOINT_PER_CHECKIN", 70, null);
        verify(params, never()).update(any(), anyInt(), any());

        var saved = new ChangeRequest(Type.SYSTEM_PARAM, "CPOINT_PER_CHECKIN", view.summary(),
                "{\"key\":\"CPOINT_PER_CHECKIN\",\"value\":70,\"effectiveFrom\":\"2026-12-10T00:00:00Z\"}", null, admin, NOW);
        when(repo.findById(saved.getId())).thenReturn(Optional.of(saved));
        loginAs(manager, "SYSTEM_PARAM_APPROVE");

        service.approve(saved.getId(), null);

        // mốc 10/12 đã qua lúc duyệt (15/12) nên áp dụng ngay (null)
        verify(params).update(eq("CPOINT_PER_CHECKIN"), eq(70), eq(null));
    }
}

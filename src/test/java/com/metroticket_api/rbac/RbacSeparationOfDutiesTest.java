package com.metroticket_api.rbac;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** Admin không được tạo vai trò gộp quyền sửa và quyền duyệt để lách việc tách quyền. */
class RbacSeparationOfDutiesTest {

    private final RoleRepository roles = mock(RoleRepository.class);
    private final PermissionRepository permissions = mock(PermissionRepository.class);
    private final RbacService service = new RbacService(roles, permissions, mock(RolePermissionCache.class));

    @Test
    void roleCannotCombineStudentPolicyEditAndStudentVerify() {
        assertThatThrownBy(() -> service.createRole("SHADOW", "Vai trò lách", Set.of("STUDENT_POLICY_MANAGE", "STUDENT_VERIFY")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("sửa và quyền duyệt");
    }

    @Test
    void roleCannotCombineSystemParamEditAndApprove() {
        assertThatThrownBy(() -> service.createRole("SHADOW", "Vai trò lách", Set.of("SYSTEM_PARAM_MANAGE", "SYSTEM_PARAM_APPROVE")))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void checkerOnlyRoleIsAllowedPastTheDutyCheck() {
        // chỉ có quyền duyệt (như MANAGER) thì qua bước kiểm tra tách quyền; lỗi sau đó (mock) không liên quan
        assertThatCode(() -> {
            try {
                service.createRole("REVIEWER", "Người duyệt", Set.of("STUDENT_VERIFY", "STUDENT_POLICY_APPROVE"));
            } catch (ResponseStatusException e) {
                if (e.getReason() != null && e.getReason().contains("sửa và quyền duyệt")) {
                    throw e;
                }
            } catch (RuntimeException ignored) {
                // mock repository trả null ở bước lưu
            }
        }).doesNotThrowAnyException();
    }
}

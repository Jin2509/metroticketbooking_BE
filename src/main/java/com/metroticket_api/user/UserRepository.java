package com.metroticket_api.user;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface UserRepository extends JpaRepository<User, UUID>, JpaSpecificationExecutor<User> {

    Optional<User> findByEmail(String email);

    /** Nạp user kèm roles trong một câu JOIN (dùng khi đăng nhập để ghi roles vào JWT). */
    @EntityGraph(attributePaths = "roles")
    Optional<User> findWithRolesByEmail(String email);

    @EntityGraph(attributePaths = "roles")
    Optional<User> findWithRolesById(UUID id);

    boolean existsByEmail(String email);

    boolean existsByRoles_Code(String roleCode);

    /** Tài khoản đang hoạt động có quyền này (qua vai trò), dùng để báo cho người duyệt. */
    @Query("select distinct u.id from User u join u.roles r join r.permissions p "
            + "where p.code = :code and u.status = com.metroticket_api.user.UserStatus.ACTIVE")
    List<UUID> findActiveIdsByPermission(@Param("code") String code);
}

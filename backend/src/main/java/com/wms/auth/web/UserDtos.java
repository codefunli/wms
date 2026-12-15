package com.wms.auth.web;

import com.wms.auth.web.AuthDtos.WarehouseRef;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/** Request and response bodies of /api/v1/users, /roles and /permissions (SYS-01, SYS-02). */
public final class UserDtos {

    private UserDtos() {
    }

    public record RoleRef(Long id, String code, String name) {
    }

    public record UserView(Long id, String username, String fullName, String email, String phone, String status,
                           String locale, Instant lastLoginAt, int failedLoginCount, boolean mustChangePassword,
                           Instant passwordChangedAt, List<RoleRef> roles, boolean allWarehouses,
                           List<WarehouseRef> warehouses, Instant createdAt, long version, Long ownerId) {
    }

    /** Create and edit form; username is only read on create. */
    public record UserForm(
            @NotBlank @Size(max = 50) @Pattern(regexp = "[A-Za-z0-9._-]+") String username,
            @NotBlank @Size(max = 150) String fullName,
            @Email @Size(max = 150) String email,
            @Size(max = 20) String phone,
            @NotBlank @Pattern(regexp = "vi|en") String locale,
            @NotNull List<Long> roleIds,
            @NotNull List<Long> warehouseIds,
            Long version,
            /* Owner of a client user (client portal); null for warehouse staff. */
            Long ownerId) {
    }

    /** Answer of create and reset-password: the one-time password is shown once and never stored in plain text. */
    public record TemporaryPassword(UserView user, String temporaryPassword) {
    }

    public record RoleView(Long id, String code, String name, String description, boolean system, long userCount,
                           List<String> permissions, long version) {
    }

    public record RoleForm(
            @NotBlank @Size(max = 50) @Pattern(regexp = "[A-Z0-9_]+") String code,
            @NotBlank @Size(max = 100) String name,
            @Size(max = 255) String description,
            @NotNull List<String> permissions,
            Long version) {
    }

    public record PermissionView(String code, String module, String label) {
    }
}

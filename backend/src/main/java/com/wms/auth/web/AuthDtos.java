package com.wms.auth.web;

import jakarta.validation.constraints.NotBlank;
import java.util.List;

/** Request and response bodies of /api/v1/auth. */
public final class AuthDtos {

    private AuthDtos() {
    }

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    public record LoginResponse(String accessToken, long expiresIn, MeResponse user) {
    }

    public record WarehouseRef(Long id, String code, String name) {
    }

    public record MeResponse(Long id, String username, String fullName, String locale,
                             List<String> roles, List<String> permissions, List<WarehouseRef> warehouses,
                             boolean mustChangePassword) {
    }

    public record ChangePasswordRequest(@NotBlank String currentPassword, @NotBlank String newPassword) {
    }

    public record PreferencesRequest(@NotBlank String locale) {
    }
}

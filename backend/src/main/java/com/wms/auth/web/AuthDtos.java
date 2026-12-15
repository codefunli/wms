package com.wms.auth.web;

import jakarta.validation.constraints.NotBlank;
import java.util.List;

/** Request and response bodies of /api/v1/auth. */
public final class AuthDtos {

    private AuthDtos() {
    }

    /** client: PDA sessions are kept for one shift (auth.pdaRefreshTtlHours), web sessions longer. */
    public record LoginRequest(@NotBlank String username, @NotBlank String password,
                               com.wms.auth.service.RefreshTokenService.Client client) {
    }

    public record LoginResponse(String accessToken, long expiresIn, MeResponse user) {
    }

    public record WarehouseRef(Long id, String code, String name) {
    }

    /** owner: set for a client user, who works in the client portal (design doc 8.33). */
    public record MeResponse(Long id, String username, String fullName, String locale,
                             List<String> roles, List<String> permissions, List<WarehouseRef> warehouses,
                             boolean mustChangePassword, boolean hasPin, int pdaLockMinutes, OwnerRef owner) {
    }

    public record OwnerRef(Long id, String code, String name) {
    }

    public record ChangePasswordRequest(@NotBlank String currentPassword, @NotBlank String newPassword) {
    }

    public record PinRequest(@NotBlank String currentPassword, @NotBlank String pin) {
    }

    public record UnlockRequest(@NotBlank String pin) {
    }

    public record PreferencesRequest(@NotBlank String locale) {
    }
}

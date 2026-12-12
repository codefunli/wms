package com.wms.auth.web;

import com.wms.auth.service.AuthService;
import com.wms.auth.service.CurrentUser;
import com.wms.auth.web.AuthDtos.ChangePasswordRequest;
import com.wms.auth.web.AuthDtos.LoginRequest;
import com.wms.auth.web.AuthDtos.LoginResponse;
import com.wms.auth.web.AuthDtos.MeResponse;
import com.wms.auth.web.AuthDtos.PreferencesRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Login, current user and own password (SYS-01). Refresh tokens (Redis) are not wired yet. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest body) {
        return auth.login(body.username(), body.password());
    }

    @GetMapping("/me")
    public MeResponse me() {
        return auth.me(CurrentUser.idOrNull());
    }

    /** Changes the own password; the answer carries a new token because older tokens of the user are revoked. */
    @PutMapping("/me/password")
    public LoginResponse changePassword(@Valid @RequestBody ChangePasswordRequest body) {
        return auth.changePassword(CurrentUser.require().id(), body.currentPassword(), body.newPassword());
    }

    @PutMapping("/me/preferences")
    public MeResponse preferences(@Valid @RequestBody PreferencesRequest body) {
        return auth.updatePreferences(CurrentUser.idOrNull(), body.locale());
    }
}

package com.wms.auth.web;

import com.wms.auth.service.AuthService;
import com.wms.auth.service.AuthService.Issued;
import com.wms.auth.service.CurrentUser;
import com.wms.auth.web.AuthDtos.ChangePasswordRequest;
import com.wms.auth.web.AuthDtos.LoginRequest;
import com.wms.auth.web.AuthDtos.LoginResponse;
import com.wms.auth.web.AuthDtos.MeResponse;
import com.wms.auth.web.AuthDtos.PinRequest;
import com.wms.auth.web.AuthDtos.PreferencesRequest;
import com.wms.auth.web.AuthDtos.UnlockRequest;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Login, refresh, logout, current user and own password (SYS-01). The access token travels in the response body and
 * is kept in memory by the client; the refresh token only ever travels in an HttpOnly cookie scoped to /api/v1/auth,
 * so page scripts cannot read it (design doc 8.19).
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    static final String COOKIE = "refresh_token";
    private static final String COOKIE_PATH = "/api/v1/auth";

    private final AuthService auth;
    private final boolean secureCookie;

    public AuthController(AuthService auth, @Value("${wms.auth.cookie-secure:true}") boolean secureCookie) {
        this.auth = auth;
        this.secureCookie = secureCookie;
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest body, HttpServletRequest req, HttpServletResponse res) {
        return withCookie(auth.login(body.username(), body.password(), body.client(), userAgent(req), ip(req)), res);
    }

    /** A new access token for the refresh cookie; 401 when the session is gone (expired, revoked, signed out). */
    @PostMapping("/refresh")
    public LoginResponse refresh(@CookieValue(name = COOKIE, required = false) String token, HttpServletRequest req,
                                 HttpServletResponse res) {
        try {
            return withCookie(auth.refresh(token, userAgent(req), ip(req)), res);
        } catch (ApiException e) {
            // A locked session keeps its cookie: the PIN reopens it
            if (e.code() != ErrorCode.SESSION_LOCKED) {
                res.addHeader(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString());
            }
            throw e;
        } catch (RuntimeException e) {
            // A dead cookie is removed so the browser stops sending it
            res.addHeader(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString());
            throw e;
        }
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@CookieValue(name = COOKIE, required = false) String token, HttpServletResponse res) {
        auth.logout(token);
        res.addHeader(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString());
    }

    /** Locks this session (PDA idle or lock button): design doc 8.27. */
    @PostMapping("/lock")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void lock(@CookieValue(name = COOKIE, required = false) String token) {
        auth.lock(token);
    }

    /** Reopens a locked session with the PIN; answers like a refresh. */
    @PostMapping("/unlock")
    public LoginResponse unlock(@CookieValue(name = COOKIE, required = false) String token, @Valid @RequestBody UnlockRequest body,
                                HttpServletRequest req, HttpServletResponse res) {
        try {
            return withCookie(auth.unlock(token, body.pin(), userAgent(req), ip(req)), res);
        } catch (ApiException e) {
            if (e.code() == ErrorCode.PIN_ATTEMPTS_EXCEEDED || e.code() == ErrorCode.UNAUTHORIZED) {
                res.addHeader(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString());
            }
            throw e;
        }
    }

    @PutMapping("/me/pin")
    public MeResponse setPin(@Valid @RequestBody PinRequest body) {
        return auth.setPin(CurrentUser.require().id(), body.currentPassword(), body.pin());
    }

    @DeleteMapping("/me/pin")
    public MeResponse removePin() {
        return auth.removePin(CurrentUser.require().id());
    }

    @GetMapping("/me")
    public MeResponse me() {
        return auth.me(CurrentUser.idOrNull());
    }

    /** Changes the own password; the answer carries a new session because older sessions of the user are revoked. */
    @PutMapping("/me/password")
    public LoginResponse changePassword(@Valid @RequestBody ChangePasswordRequest body, HttpServletRequest req,
                                        HttpServletResponse res) {
        return withCookie(auth.changePassword(CurrentUser.require().id(), body.currentPassword(), body.newPassword(),
                userAgent(req), ip(req)), res);
    }

    @PutMapping("/me/preferences")
    public MeResponse preferences(@Valid @RequestBody PreferencesRequest body) {
        return auth.updatePreferences(CurrentUser.idOrNull(), body.locale());
    }

    private LoginResponse withCookie(Issued issued, HttpServletResponse res) {
        if (issued.refreshToken() != null) {
            res.addHeader(HttpHeaders.SET_COOKIE, cookie(issued.refreshToken(), issued.refreshTtl()).toString());
        }
        return issued.body();
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(secureCookie).sameSite("Strict")
                .path(COOKIE_PATH).maxAge(maxAge).build();
    }

    private static String userAgent(HttpServletRequest req) {
        return req.getHeader(HttpHeaders.USER_AGENT);
    }

    private static String ip(HttpServletRequest req) {
        String fwd = req.getHeader("X-Forwarded-For");
        return fwd != null && !fwd.isBlank() ? fwd.split(",")[0].trim() : req.getRemoteAddr();
    }
}

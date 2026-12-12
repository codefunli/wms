package com.wms.auth.service;

import com.wms.auth.domain.Permission;
import com.wms.auth.domain.User;
import com.wms.auth.domain.UserStatus;
import com.wms.auth.repository.UserRepository;
import com.wms.auth.web.AuthDtos.LoginResponse;
import com.wms.auth.web.AuthDtos.MeResponse;
import com.wms.auth.web.AuthDtos.WarehouseRef;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.LocaleConfig;
import com.wms.masterdata.repository.WarehouseRepository;
import com.wms.system.service.AuditService;
import com.wms.system.service.SettingsService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Login, current user and own password (SYS-01). Wrong passwords are counted per account; reaching
 * auth.maxFailedLogins (default 5) locks the account until an administrator unlocks it.
 */
@Service
public class AuthService {

    private final UserRepository users;
    private final WarehouseRepository warehouses;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final JdbcTemplate jdbc;
    private final SettingsService settings;
    private final PasswordPolicy policy;
    private final AuditService audit;
    private final SessionGuard guard;

    public AuthService(UserRepository users, WarehouseRepository warehouses, PasswordEncoder encoder, JwtService jwt,
                       JdbcTemplate jdbc, SettingsService settings, PasswordPolicy policy, AuditService audit, SessionGuard guard) {
        this.users = users;
        this.warehouses = warehouses;
        this.encoder = encoder;
        this.jwt = jwt;
        this.jdbc = jdbc;
        this.settings = settings;
        this.policy = policy;
        this.audit = audit;
        this.guard = guard;
    }

    /**
     * Not one transaction on purpose: the failure counter and the audit entries of a failed login must stay written
     * although the call ends with an error. Each statement commits on its own.
     */
    public LoginResponse login(String username, String password) {
        Optional<User> found = users.findWithAuthoritiesByUsername(username);
        if (found.isEmpty()) {
            audit.logSeparately(null, "LOGIN_FAILED", "USER", null, Map.of("username", username));
            throw new ApiException(ErrorCode.INVALID_CREDENTIALS);
        }
        User user = found.get();
        if (user.getStatus() == UserStatus.LOCKED) {
            audit.logSeparately(user.getId(), "LOGIN_FAILED", "USER", user.getId(), Map.of("reason", "LOCKED"));
            throw new ApiException(ErrorCode.ACCOUNT_LOCKED);
        }
        if (!encoder.matches(password, user.getPasswordHash())) {
            int max = settings.number(SettingsService.AUTH_MAX_FAILED_LOGINS, null, BigDecimal.valueOf(5)).intValue();
            Integer failed = jdbc.queryForObject("""
                    update users set failed_login_count = failed_login_count + 1,
                           status = case when failed_login_count + 1 >= ? then 'LOCKED' else status end,
                           tokens_revoked_at = case when failed_login_count + 1 >= ? then clock_timestamp() else tokens_revoked_at end
                    where id = ? returning failed_login_count""", Integer.class, max, max, user.getId());
            guard.forget(user.getId());
            boolean locked = failed != null && failed >= max;
            audit.logSeparately(user.getId(), locked ? "ACCOUNT_LOCKED" : "LOGIN_FAILED", "USER", user.getId(),
                    Map.of("failedLogins", failed == null ? 0 : failed, "max", max));
            throw new ApiException(locked ? ErrorCode.ACCOUNT_LOCKED : ErrorCode.INVALID_CREDENTIALS);
        }
        jdbc.update("update users set last_login_at = now(), failed_login_count = 0 where id = ?", user.getId());
        audit.logSeparately(user.getId(), "LOGIN", "USER", user.getId(), null);
        return issue(user);
    }

    @Transactional(readOnly = true)
    public MeResponse me(Long userId) {
        return toMe(load(userId));
    }

    @Transactional
    public MeResponse updatePreferences(Long userId, String locale) {
        String normalized = LocaleConfig.normalize(locale);
        if (normalized == null) {
            throw new ApiException(ErrorCode.UNSUPPORTED_LOCALE, locale);
        }
        User user = load(userId);
        user.setLocale(normalized);
        return toMe(user);
    }

    /**
     * Changes the own password. Every other session of the user ends (their tokens are revoked); the caller gets a new
     * token so this session continues.
     */
    @Transactional
    public LoginResponse changePassword(Long userId, String current, String next) {
        User user = load(userId);
        if (!encoder.matches(current, user.getPasswordHash())) {
            throw new ApiException(ErrorCode.WRONG_PASSWORD);
        }
        if (encoder.matches(next, user.getPasswordHash())) {
            throw new ApiException(ErrorCode.WEAK_PASSWORD, policy.minLength());
        }
        policy.check(user.getUsername(), next);
        Instant now = Instant.now();
        user.setPasswordHash(encoder.encode(next));
        user.setPasswordChangedAt(now);
        user.setMustChangePassword(false);
        user.setTokensRevokedAt(now);
        users.flush();
        guard.forget(userId);
        audit.log("PASSWORD_CHANGE", "USER", userId, null, null);
        return issue(user);
    }

    private LoginResponse issue(User user) {
        MeResponse me = toMe(user);
        String token = jwt.issue(user.getId(), user.getUsername(), Set.copyOf(me.permissions()),
                Set.copyOf(user.getWarehouseIds()), me.roles().contains("ADMIN"));
        return new LoginResponse(token, jwt.ttlSeconds(), me);
    }

    private User load(Long userId) {
        return users.findWithAuthoritiesById(userId).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
    }

    private MeResponse toMe(User user) {
        Set<String> roles = user.getRoles().stream().map(r -> r.getCode()).collect(Collectors.toCollection(TreeSet::new));
        Set<String> perms = user.getRoles().stream().flatMap(r -> r.getPermissions().stream())
                .map(Permission::getCode).collect(Collectors.toCollection(TreeSet::new));
        // ADMIN sees every warehouse; other users only the ones assigned in user_warehouses
        var whs = roles.contains("ADMIN") ? warehouses.findAll() : warehouses.findAllById(user.getWarehouseIds());
        return new MeResponse(user.getId(), user.getUsername(), user.getFullName(), user.getLocale(),
                roles.stream().toList(), perms.stream().toList(),
                whs.stream().map(w -> new WarehouseRef(w.getId(), w.getCode(), w.getName())).toList(),
                user.isMustChangePassword());
    }
}

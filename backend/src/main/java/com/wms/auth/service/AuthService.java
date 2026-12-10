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
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final UserRepository users;
    private final WarehouseRepository warehouses;
    private final PasswordEncoder encoder;
    private final JwtService jwt;

    public AuthService(UserRepository users, WarehouseRepository warehouses, PasswordEncoder encoder, JwtService jwt) {
        this.users = users;
        this.warehouses = warehouses;
        this.encoder = encoder;
        this.jwt = jwt;
    }

    @Transactional
    public LoginResponse login(String username, String password) {
        User user = users.findWithAuthoritiesByUsername(username)
                .filter(u -> encoder.matches(password, u.getPasswordHash()))
                .orElseThrow(() -> new ApiException(ErrorCode.INVALID_CREDENTIALS));
        if (user.getStatus() == UserStatus.LOCKED) {
            throw new ApiException(ErrorCode.ACCOUNT_LOCKED);
        }
        user.setLastLoginAt(Instant.now());
        MeResponse me = toMe(user);
        String token = jwt.issue(user.getId(), user.getUsername(), Set.copyOf(me.permissions()),
                Set.copyOf(user.getWarehouseIds()), me.roles().contains("ADMIN"));
        return new LoginResponse(token, jwt.ttlSeconds(), me);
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
                whs.stream().map(w -> new WarehouseRef(w.getId(), w.getCode(), w.getName())).toList());
    }
}

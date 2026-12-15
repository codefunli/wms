package com.wms.auth.service;

import com.wms.auth.domain.Permission;
import com.wms.auth.domain.Role;
import com.wms.auth.repository.PermissionRepository;
import com.wms.auth.repository.RoleRepository;
import com.wms.auth.web.UserDtos.PermissionView;
import com.wms.auth.web.UserDtos.RoleForm;
import com.wms.auth.web.UserDtos.RoleView;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.web.Versions;
import com.wms.system.service.AuditService;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Roles and their permissions (SYS-02). ADMIN is a system role: it always has every permission and cannot be deleted.
 * A role manager may only put permissions they hold into a role, and only edit roles whose permissions they hold.
 * Changing a role's permissions ends the sessions of its users, so the new rights apply at once.
 */
@Service
public class RoleAdminService {

    /** Display order of permission modules. */
    private static final List<String> MODULES = List.of("masterdata", "inbound", "outbound", "inventory", "task", "report", "system", "portal");

    private final RoleRepository roles;
    private final PermissionRepository permissions;
    private final AuditService audit;
    private final SessionGuard guard;
    private final JdbcTemplate jdbc;
    private final Messages messages;

    public RoleAdminService(RoleRepository roles, PermissionRepository permissions, AuditService audit, SessionGuard guard,
                            JdbcTemplate jdbc, Messages messages) {
        this.roles = roles;
        this.permissions = permissions;
        this.audit = audit;
        this.guard = guard;
        this.jdbc = jdbc;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public List<RoleView> list() {
        Map<Long, Long> counts = new java.util.HashMap<>();
        jdbc.query("select role_id, count(*) from user_roles group by role_id", rs -> {
            counts.put(rs.getLong(1), rs.getLong(2));
        });
        return roles.findAll().stream().sorted(Comparator.comparing(Role::getId))
                .map(r -> view(r, counts.getOrDefault(r.getId(), 0L))).toList();
    }

    @Transactional(readOnly = true)
    public List<PermissionView> permissions() {
        return permissions.findAll().stream()
                .sorted(Comparator.comparing((Permission p) -> MODULES.indexOf(p.getModule())).thenComparing(Permission::getId))
                .map(p -> new PermissionView(p.getCode(), p.getModule(), messages.get("perm." + p.getCode()))).toList();
    }

    @Transactional
    public RoleView create(RoleForm f) {
        String code = f.code().trim();
        if (roles.findByCode(code).isPresent()) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, code);
        }
        Role r = new Role();
        r.setCode(code);
        r.setName(f.name().trim());
        r.setDescription(blankToNull(f.description()));
        r.getPermissions().addAll(grantable(f.permissions()));
        roles.saveAndFlush(r);
        audit.log("CREATE", "ROLE", r.getId(), null, snapshot(r));
        return view(r, 0);
    }

    @Transactional
    public RoleView update(Long id, RoleForm f) {
        Role r = load(id);
        Versions.check(f.version(), r.getVersion());
        requireEditable(r);
        Map<String, Object> before = snapshot(r);
        r.setName(f.name().trim());
        r.setDescription(blankToNull(f.description()));
        Set<String> old = codes(r);
        Set<String> next = new HashSet<>(f.permissions());
        if (!isAdmin(r) && !old.equals(next)) {
            Set<String> changed = new HashSet<>(old);
            changed.addAll(next);
            changed.removeIf(c -> old.contains(c) && next.contains(c));
            grantable(changed);
            r.getPermissions().clear();
            r.getPermissions().addAll(permissions.findByCodeIn(next));
            // Users of the role get new rights with their next token
            List<Long> userIds = jdbc.queryForList("select user_id from user_roles where role_id = ?", Long.class, id);
            jdbc.update("update users set tokens_revoked_at = ? where id in (select user_id from user_roles where role_id = ?)",
                    java.sql.Timestamp.from(java.time.Instant.now()), id);
            userIds.forEach(guard::forget);
        }
        roles.flush();
        Map<String, Object> after = snapshot(r);
        if (!after.equals(before)) {
            audit.log("UPDATE", "ROLE", r.getId(), before, after);
        }
        return view(r, userCount(id));
    }

    @Transactional
    public void delete(Long id, Long version) {
        Role r = load(id);
        Versions.check(version, r.getVersion());
        requireEditable(r);
        if (isAdmin(r)) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.systemRole"));
        }
        long n = userCount(id);
        if (n > 0) {
            throw new ApiException(ErrorCode.IN_USE, messages.get("entity.role"), n);
        }
        Map<String, Object> before = snapshot(r);
        roles.delete(r);
        audit.log("DELETE", "ROLE", id, before, null);
    }

    /** The permissions of the codes; FORBIDDEN unless the current user holds each of them (ADMIN holds all). */
    private List<Permission> grantable(java.util.Collection<String> codes) {
        List<Permission> found = permissions.findByCodeIn(codes);
        if (found.size() != new HashSet<>(codes).size()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "permissions");
        }
        AuthenticatedUser me = CurrentUser.require();
        if (!me.allWarehouses() && !me.permissions().containsAll(codes)) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return found;
    }

    private void requireEditable(Role r) {
        AuthenticatedUser me = CurrentUser.require();
        if (!me.allWarehouses() && (isAdmin(r) || !me.permissions().containsAll(codes(r)))) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
    }

    private long userCount(Long roleId) {
        Long n = jdbc.queryForObject("select count(*) from user_roles where role_id = ?", Long.class, roleId);
        return n == null ? 0 : n;
    }

    private Role load(Long id) {
        return roles.findById(id).orElseThrow(() -> ApiException.notFound("role", id));
    }

    private static boolean isAdmin(Role r) {
        return UserAdminService.ADMIN.equals(r.getCode());
    }

    private static Set<String> codes(Role r) {
        return r.getPermissions().stream().map(Permission::getCode).collect(Collectors.toSet());
    }

    private static RoleView view(Role r, long users) {
        return new RoleView(r.getId(), r.getCode(), r.getName(), r.getDescription(), isAdmin(r), users,
                codes(r).stream().sorted().toList(), r.getVersion());
    }

    private static Map<String, Object> snapshot(Role r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", r.getCode());
        m.put("name", r.getName());
        m.put("description", r.getDescription());
        m.put("permissions", codes(r).stream().sorted().toList());
        return m;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}

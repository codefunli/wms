package com.wms.auth.service;

import com.wms.auth.domain.Permission;
import com.wms.auth.domain.Role;
import com.wms.auth.domain.User;
import com.wms.auth.domain.UserStatus;
import com.wms.auth.repository.RoleRepository;
import com.wms.auth.repository.UserRepository;
import com.wms.auth.web.AuthDtos.WarehouseRef;
import com.wms.auth.web.UserDtos.RoleRef;
import com.wms.auth.web.UserDtos.TemporaryPassword;
import com.wms.auth.web.UserDtos.UserForm;
import com.wms.auth.web.UserDtos.UserView;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.web.PageResponse;
import com.wms.common.web.Versions;
import com.wms.masterdata.domain.Warehouse;
import com.wms.masterdata.repository.WarehouseRepository;
import com.wms.system.service.AuditService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * User administration (SYS-01, SYS-02, design doc 8.19). A manager may only hand out what they hold themselves: a role
 * whose permissions they all have, a warehouse they may work in; and may only manage users whose roles they could hand
 * out. So USER_MANAGE alone never leads to more rights than its holder has.
 */
@Service
public class UserAdminService {

    public static final String ADMIN = "ADMIN";

    private final UserRepository users;
    private final RoleRepository roles;
    private final WarehouseRepository warehouses;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final AuditService audit;
    private final SessionGuard guard;
    private final JdbcTemplate jdbc;
    private final Messages messages;

    public UserAdminService(UserRepository users, RoleRepository roles, WarehouseRepository warehouses, PasswordEncoder encoder,
                            PasswordPolicy policy, AuditService audit, SessionGuard guard, JdbcTemplate jdbc, Messages messages) {
        this.users = users;
        this.roles = roles;
        this.warehouses = warehouses;
        this.encoder = encoder;
        this.policy = policy;
        this.audit = audit;
        this.guard = guard;
        this.jdbc = jdbc;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public PageResponse<UserView> search(String q, String status, Long roleId, int page, int size) {
        // Service accounts of API clients are managed on the integration screen, not here
        StringBuilder where = new StringBuilder(" where not u.is_service");
        List<Object> args = new ArrayList<>();
        if (q != null && !q.isBlank()) {
            where.append(" and (u.username ilike ? or u.full_name ilike ? or u.email ilike ?)");
            String like = "%" + q.trim().replace("%", "\\%").replace("_", "\\_") + "%";
            args.addAll(List.of(like, like, like));
        }
        if (status != null && !status.isBlank()) {
            where.append(" and u.status = ?");
            args.add(status);
        }
        if (roleId != null) {
            where.append(" and exists (select 1 from user_roles ur where ur.user_id = u.id and ur.role_id = ?)");
            args.add(roleId);
        }
        long total = jdbc.queryForObject("select count(*) from users u" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<Long> ids = jdbc.queryForList("select u.id from users u" + where + " order by u.username limit ? offset ?",
                Long.class, pageArgs.toArray());
        Map<Long, User> byId = users.findByIdIn(ids).stream().collect(Collectors.toMap(User::getId, Function.identity()));
        Map<Long, Warehouse> whs = warehouseMap();
        List<UserView> content = ids.stream().map(byId::get).filter(Objects::nonNull).map(u -> view(u, whs)).toList();
        return new PageResponse<>(content, page, size, total, (int) Math.ceil(total / (double) size));
    }

    @Transactional(readOnly = true)
    public UserView view(Long id) {
        return view(load(id), warehouseMap());
    }

    @Transactional
    public TemporaryPassword create(UserForm f) {
        String username = f.username().trim();
        if (users.existsByUsernameIgnoreCase(username)) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, username);
        }
        checkEmail(f.email(), null);
        User u = new User();
        u.setUsername(username);
        fill(u, f);
        u.getRoles().addAll(grantable(f.roleIds()));
        u.getWarehouseIds().addAll(assignable(f.warehouseIds(), Set.of()));
        u.setOwnerId(f.ownerId());
        checkClient(u);
        String temp = policy.temporary();
        u.setPasswordHash(encoder.encode(temp));
        u.setMustChangePassword(true);
        users.saveAndFlush(u);
        audit.log("CREATE", "USER", u.getId(), null, snapshot(u));
        return new TemporaryPassword(view(u, warehouseMap()), temp);
    }

    /** Edits profile, roles and warehouses. A change of roles or warehouses ends the user's sessions (new rights). */
    @Transactional
    public UserView update(Long id, UserForm f) {
        User u = load(id);
        Versions.check(f.version(), u.getVersion());
        requireManageable(u);
        checkEmail(f.email(), id);
        Map<String, Object> before = snapshot(u);
        Set<Long> oldRoles = u.getRoles().stream().map(Role::getId).collect(Collectors.toSet());
        Set<Long> oldWhs = Set.copyOf(u.getWarehouseIds());
        Long oldOwner = u.getOwnerId();
        fill(u, f);

        Set<Long> newRoleIds = new HashSet<>(f.roleIds());
        if (!newRoleIds.equals(oldRoles)) {
            Set<Long> changed = new HashSet<>(newRoleIds);
            changed.addAll(oldRoles);
            changed.removeIf(r -> newRoleIds.contains(r) && oldRoles.contains(r));
            grantable(changed); // adding or removing a role both need the right to hand it out
            boolean wasAdmin = u.getRoles().stream().anyMatch(r -> ADMIN.equals(r.getCode()));
            u.getRoles().clear();
            u.getRoles().addAll(roles.findAllById(newRoleIds));
            boolean isAdmin = u.getRoles().stream().anyMatch(r -> ADMIN.equals(r.getCode()));
            if (wasAdmin && !isAdmin) {
                requireAnotherAdmin(u.getId());
            }
        }
        Set<Long> newWhs = new HashSet<>(f.warehouseIds());
        if (!newWhs.equals(oldWhs)) {
            Set<Long> added = new HashSet<>(newWhs);
            added.removeAll(oldWhs);
            assignable(added, oldWhs);
            u.getWarehouseIds().clear();
            u.getWarehouseIds().addAll(newWhs);
        }
        u.setOwnerId(f.ownerId());
        checkClient(u);
        if (!newRoleIds.equals(oldRoles) || !newWhs.equals(oldWhs) || !Objects.equals(oldOwner, u.getOwnerId())) {
            revoke(u);
        }
        users.flush();
        Map<String, Object> after = snapshot(u);
        if (!after.equals(before)) {
            audit.log("UPDATE", "USER", u.getId(), before, after);
        }
        return view(u, warehouseMap());
    }

    @Transactional
    public UserView lock(Long id, Long version) {
        User u = load(id);
        Versions.check(version, u.getVersion());
        requireManageable(u);
        if (u.getId().equals(CurrentUser.require().id())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lockSelf"));
        }
        if (isAdmin(u)) {
            requireAnotherAdmin(u.getId());
        }
        if (u.getStatus() != UserStatus.LOCKED) {
            u.setStatus(UserStatus.LOCKED);
            revoke(u);
            users.flush();
            audit.log("LOCK", "USER", u.getId(), Map.of("status", "ACTIVE"), Map.of("status", "LOCKED"));
        }
        return view(u, warehouseMap());
    }

    /** Unlocks and clears the wrong-password counter. */
    @Transactional
    public UserView unlock(Long id, Long version) {
        User u = load(id);
        Versions.check(version, u.getVersion());
        requireManageable(u);
        if (u.getStatus() != UserStatus.ACTIVE || u.getFailedLoginCount() > 0) {
            Map<String, Object> before = Map.of("status", u.getStatus().name(), "failedLoginCount", u.getFailedLoginCount());
            u.setStatus(UserStatus.ACTIVE);
            u.setFailedLoginCount(0);
            users.flush();
            guard.forget(u.getId());
            audit.log("UNLOCK", "USER", u.getId(), before, Map.of("status", "ACTIVE", "failedLoginCount", 0));
        }
        return view(u, warehouseMap());
    }

    /** New one-time password; the user must change it at the next login, and current sessions end. */
    @Transactional
    public TemporaryPassword resetPassword(Long id, Long version) {
        User u = load(id);
        Versions.check(version, u.getVersion());
        requireManageable(u);
        String temp = policy.temporary();
        u.setPasswordHash(encoder.encode(temp));
        u.setPasswordChangedAt(Instant.now());
        u.setMustChangePassword(true);
        u.setFailedLoginCount(0);
        revoke(u);
        users.flush();
        audit.log("PASSWORD_RESET", "USER", u.getId(), null, null);
        return new TemporaryPassword(view(u, warehouseMap()), temp);
    }

    // ---------- rules

    /** The roles of the ids, failing with FORBIDDEN if the current user may not hand one of them out. */
    private List<Role> grantable(java.util.Collection<Long> roleIds) {
        List<Role> found = roles.findAllById(roleIds);
        if (found.size() != new HashSet<>(roleIds).size()) {
            throw ApiException.notFound("role", roleIds);
        }
        AuthenticatedUser me = CurrentUser.require();
        if (me.allWarehouses()) {
            return found; // ADMIN
        }
        for (Role r : found) {
            Set<String> perms = r.getPermissions().stream().map(Permission::getCode).collect(Collectors.toSet());
            // Portal rights only reach the data of the user's own owner: any user manager may hand them out
            perms.removeIf(p -> p.startsWith(AuthService.PORTAL_PREFIX));
            if (ADMIN.equals(r.getCode()) || !me.permissions().containsAll(perms)) {
                throw new ApiException(ErrorCode.FORBIDDEN);
            }
        }
        return found;
    }

    /** Checks the added warehouses exist and are the current user's; returns all of them. */
    private Set<Long> assignable(java.util.Collection<Long> added, Set<Long> kept) {
        Map<Long, Warehouse> whs = warehouseMap();
        for (Long w : added) {
            if (!whs.containsKey(w)) {
                throw ApiException.notFound("warehouse", w);
            }
            CurrentUser.requireWarehouse(w);
        }
        Set<Long> all = new HashSet<>(kept);
        all.addAll(added);
        return all;
    }

    /**
     * A client user (bound to an owner) holds only roles made of portal rights, and portal rights belong to client
     * users only: one account never mixes warehouse work with a client's view.
     */
    private void checkClient(User u) {
        Set<String> perms = u.getRoles().stream().flatMap(r -> r.getPermissions().stream()).map(Permission::getCode)
                .collect(Collectors.toSet());
        if (u.getOwnerId() == null) {
            if (perms.stream().anyMatch(p -> p.startsWith(AuthService.PORTAL_PREFIX))) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.clientNeedsOwner"));
            }
            return;
        }
        String[] owner = jdbc.query("select code, is_active from owners where id = ?",
                rs -> rs.next() ? new String[] {rs.getString(1), String.valueOf(rs.getBoolean(2))} : null, u.getOwnerId());
        if (owner == null) {
            throw ApiException.notFound("owner", u.getOwnerId());
        }
        if (!Boolean.parseBoolean(owner[1])) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.ownerInactive", owner[0]));
        }
        if (u.getRoles().isEmpty() || !perms.stream().allMatch(p -> p.startsWith(AuthService.PORTAL_PREFIX))) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.clientRolesOnly"));
        }
    }

    /** A user may only be managed by someone who could hand out all of that user's roles. */
    private void requireManageable(User u) {
        grantable(u.getRoles().stream().map(Role::getId).toList());
    }

    private void requireAnotherAdmin(Long exceptUserId) {
        Long others = jdbc.queryForObject("""
                select count(*) from users u join user_roles ur on ur.user_id = u.id join roles r on r.id = ur.role_id
                where r.code = 'ADMIN' and u.status = 'ACTIVE' and u.id <> ?""", Long.class, exceptUserId);
        if (others == null || others == 0) {
            throw new ApiException(ErrorCode.LAST_ADMIN);
        }
    }

    private void checkEmail(String email, Long exceptId) {
        if (email == null || email.isBlank()) {
            return;
        }
        Long n = jdbc.queryForObject("select count(*) from users where lower(email) = lower(?) and id is distinct from ?",
                Long.class, email.trim(), exceptId);
        if (n != null && n > 0) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, email.trim());
        }
    }

    private void revoke(User u) {
        u.setTokensRevokedAt(Instant.now());
        guard.forget(u.getId());
    }

    // ---------- mapping

    private static void fill(User u, UserForm f) {
        u.setFullName(f.fullName().trim());
        u.setEmail(f.email() == null || f.email().isBlank() ? null : f.email().trim());
        u.setPhone(f.phone() == null || f.phone().isBlank() ? null : f.phone().trim());
        u.setLocale(f.locale());
    }

    private User load(Long id) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("select is_service from users where id = ?", Boolean.class, id))) {
            throw ApiException.notFound("user", id);
        }
        return users.findWithAuthoritiesById(id).orElseThrow(() -> ApiException.notFound("user", id));
    }

    private Map<Long, Warehouse> warehouseMap() {
        return warehouses.findAll().stream().collect(Collectors.toMap(Warehouse::getId, Function.identity()));
    }

    private static boolean isAdmin(User u) {
        return u.getRoles().stream().anyMatch(r -> ADMIN.equals(r.getCode()));
    }

    private static UserView view(User u, Map<Long, Warehouse> whs) {
        List<RoleRef> rs = u.getRoles().stream().sorted(Comparator.comparing(Role::getCode))
                .map(r -> new RoleRef(r.getId(), r.getCode(), r.getName())).toList();
        List<WarehouseRef> ws = u.getWarehouseIds().stream().map(whs::get).filter(Objects::nonNull)
                .sorted(Comparator.comparing(Warehouse::getCode)).map(w -> new WarehouseRef(w.getId(), w.getCode(), w.getName())).toList();
        return new UserView(u.getId(), u.getUsername(), u.getFullName(), u.getEmail(), u.getPhone(), u.getStatus().name(),
                u.getLocale(), u.getLastLoginAt(), u.getFailedLoginCount(), u.isMustChangePassword(), u.getPasswordChangedAt(),
                rs, isAdmin(u), ws, u.getCreatedAt(), u.getVersion(), u.getOwnerId());
    }

    /** What the audit log keeps of a user: never the password hash. */
    private static Map<String, Object> snapshot(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("username", u.getUsername());
        m.put("fullName", u.getFullName());
        m.put("email", u.getEmail());
        m.put("phone", u.getPhone());
        m.put("locale", u.getLocale());
        m.put("status", u.getStatus().name());
        m.put("roles", u.getRoles().stream().map(Role::getCode).sorted().toList());
        m.put("warehouseIds", u.getWarehouseIds().stream().sorted().toList());
        m.put("ownerId", u.getOwnerId());
        return m;
    }
}

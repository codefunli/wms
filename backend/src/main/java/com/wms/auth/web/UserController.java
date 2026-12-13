package com.wms.auth.web;

import com.wms.auth.service.RoleAdminService;
import com.wms.auth.service.UserAdminService;
import com.wms.auth.web.UserDtos.PermissionView;
import com.wms.auth.web.UserDtos.RoleForm;
import com.wms.auth.web.UserDtos.RoleView;
import com.wms.auth.web.UserDtos.TemporaryPassword;
import com.wms.auth.web.UserDtos.UserForm;
import com.wms.auth.web.UserDtos.UserView;
import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Users, roles and permissions (SYS-01, SYS-02, design doc 8.19). */
@RestController
@RequestMapping("/api/v1")
public class UserController {

    private final UserAdminService users;
    private final RoleAdminService roles;

    public UserController(UserAdminService users, RoleAdminService roles) {
        this.users = users;
        this.roles = roles;
    }

    @GetMapping("/users")
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    public PageResponse<UserView> search(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
                                         @RequestParam(required = false) Long roleId, @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "50") int size) {
        return users.search(q, status, roleId, Math.max(0, page), Math.min(Math.max(1, size), 200));
    }

    @GetMapping("/users/{id}")
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    public UserView view(@PathVariable Long id) {
        return users.view(id);
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    public TemporaryPassword create(@Valid @RequestBody UserForm body) {
        return users.create(body);
    }

    @PutMapping("/users/{id}")
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    public UserView update(@PathVariable Long id, @Valid @RequestBody UserForm body) {
        return users.update(id, body);
    }

    @PostMapping("/users/{id}/lock")
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    public UserView lock(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return users.lock(id, body == null ? null : body.version());
    }

    @PostMapping("/users/{id}/unlock")
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    public UserView unlock(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return users.unlock(id, body == null ? null : body.version());
    }

    @PostMapping("/users/{id}/reset-password")
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    public TemporaryPassword resetPassword(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return users.resetPassword(id, body == null ? null : body.version());
    }

    /** Role list is also read by the user screen to pick roles. */
    @GetMapping("/roles")
    @PreAuthorize("hasAnyAuthority('ROLE_MANAGE', 'USER_MANAGE')")
    public List<RoleView> roles() {
        return roles.list();
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ROLE_MANAGE')")
    public RoleView createRole(@Valid @RequestBody RoleForm body) {
        return roles.create(body);
    }

    @PutMapping("/roles/{id}")
    @PreAuthorize("hasAuthority('ROLE_MANAGE')")
    public RoleView updateRole(@PathVariable Long id, @Valid @RequestBody RoleForm body) {
        return roles.update(id, body);
    }

    @DeleteMapping("/roles/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ROLE_MANAGE')")
    public void deleteRole(@PathVariable Long id, @RequestParam(required = false) Long version) {
        roles.delete(id, version);
    }

    @GetMapping("/permissions")
    @PreAuthorize("hasAnyAuthority('ROLE_MANAGE', 'USER_MANAGE')")
    public List<PermissionView> permissions() {
        return roles.permissions();
    }
}

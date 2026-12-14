package com.wms.system.web;

import com.wms.common.web.PageResponse;
import com.wms.system.service.AuditQueryService;
import com.wms.system.service.AuditQueryService.AuditEntry;
import com.wms.system.service.SettingsAdminService;
import com.wms.system.service.SettingsAdminService.SettingView;
import com.wms.system.service.SettingsAdminService.SettingsUpdate;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Settings (SYS-04) and audit log (SYS-03). */
@RestController
@RequestMapping("/api/v1")
public class SystemController {

    public record Option(String value, String label) {
    }

    public record AuditFacets(List<Option> actions, List<Option> entityTypes) {
    }

    private final SettingsAdminService settings;
    private final AuditQueryService audit;

    public SystemController(SettingsAdminService settings, AuditQueryService audit) {
        this.settings = settings;
        this.audit = audit;
    }

    /** Without warehouseId: global values; with it: also that warehouse's overrides; with ownerId: that owner's own values. */
    @GetMapping("/settings")
    @PreAuthorize("hasAuthority('SETTINGS_MANAGE')")
    public List<SettingView> settings(@RequestParam(required = false) Long warehouseId,
                                      @RequestParam(required = false) Long ownerId) {
        return settings.list(warehouseId, ownerId);
    }

    @PutMapping("/settings")
    @PreAuthorize("hasAuthority('SETTINGS_MANAGE')")
    public List<SettingView> updateSettings(@RequestBody SettingsUpdate body) {
        return settings.update(body);
    }

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAuthority('AUDIT_VIEW')")
    public PageResponse<AuditEntry> auditLogs(@RequestParam(required = false) Long userId,
                                              @RequestParam(required = false) String action,
                                              @RequestParam(required = false) String entityType,
                                              @RequestParam(required = false) Long entityId,
                                              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                                              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
                                              @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "50") int size) {
        return audit.search(new AuditQueryService.Filter(userId, action, entityType, entityId, fromDate, toDate),
                Math.max(0, page), Math.min(Math.max(1, size), 200));
    }

    @GetMapping("/audit-logs/facets")
    @PreAuthorize("hasAuthority('AUDIT_VIEW')")
    public AuditFacets auditFacets() {
        List<List<String>> f = audit.facets();
        return new AuditFacets(
                f.get(0).stream().map(a -> new Option(a, audit.label("audit.action." + a, a))).toList(),
                f.get(1).stream().map(e -> new Option(e, audit.label("audit.entity." + e, e))).toList());
    }
}

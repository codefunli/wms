package com.wms.inventory.web;

import com.wms.auth.service.CurrentUser;
import com.wms.inventory.domain.AbcClass;
import com.wms.inventory.service.AbcService;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** ABC classification report, manual recalculation and manager overrides. */
@RestController
@RequestMapping("/api/v1/abc-classifications")
public class AbcController {

    public record OverrideRequest(AbcClass overrideClass) {
    }

    private final AbcService service;

    public AbcController(AbcService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('REPORT_VIEW', 'MASTER_VIEW')")
    public List<AbcService.Row> list(@RequestParam Long warehouseId, @RequestParam(required = false) AbcClass abcClass) {
        return service.list(warehouseId, abcClass);
    }

    @PostMapping("/recalculate")
    @PreAuthorize("hasAuthority('MASTER_EDIT')")
    public AbcService.Result recalculate(@RequestParam Long warehouseId) {
        CurrentUser.requireWarehouse(warehouseId);
        return service.recalculate(warehouseId);
    }

    @PutMapping("/{warehouseId}/{productId}")
    @PreAuthorize("hasAuthority('MASTER_EDIT')")
    public List<AbcService.Row> override(@PathVariable Long warehouseId, @PathVariable Long productId,
                                         @RequestBody OverrideRequest body) {
        service.override(warehouseId, productId, body.overrideClass());
        return service.list(warehouseId, null).stream().filter(r -> r.productId().equals(productId)).toList();
    }
}

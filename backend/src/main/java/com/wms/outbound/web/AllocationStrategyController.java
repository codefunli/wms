package com.wms.outbound.web;

import com.wms.auth.service.CurrentUser;
import com.wms.common.tx.TxRetry;
import com.wms.outbound.domain.AllocationStrategy;
import com.wms.outbound.domain.OutboundOrderType;
import com.wms.outbound.service.AllocationService;
import com.wms.outbound.service.AllocationStrategyService;
import com.wms.outbound.web.OutboundDtos.AllocationPreview;
import com.wms.outbound.web.OutboundDtos.AllocationRuleRequest;
import com.wms.outbound.web.OutboundDtos.AllocationRuleView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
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

/** Allocation strategy rules and the dry-run preview (design doc 8.5). */
@RestController
@RequestMapping("/api/v1/allocation-rules")
public class AllocationStrategyController {

    private final AllocationStrategyService service;
    private final AllocationService allocation;
    private final TxRetry tx;

    public AllocationStrategyController(AllocationStrategyService service, AllocationService allocation, TxRetry tx) {
        this.service = service;
        this.allocation = allocation;
        this.tx = tx;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public List<AllocationRuleView> list(@RequestParam Long warehouseId) {
        return service.list(warehouseId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public AllocationRuleView create(@Valid @RequestBody AllocationRuleRequest body) {
        return tx.run(() -> service.save(null, body));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public AllocationRuleView update(@PathVariable Long id, @Valid @RequestBody AllocationRuleRequest body) {
        return tx.run(() -> service.save(id, body));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public void delete(@PathVariable Long id, @RequestParam(required = false) Long version) {
        tx.run(() -> {
            service.delete(id, version);
            return null;
        });
    }

    /** Which rule applies and which stock rows an allocation would take now; reserves nothing. */
    @GetMapping("/preview")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public AllocationPreview preview(@RequestParam Long warehouseId, @RequestParam Long productId,
                                     @RequestParam(required = false) Long customerId,
                                     @RequestParam(required = false) OutboundOrderType orderType,
                                     @RequestParam(required = false) AllocationStrategy strategy,
                                     @RequestParam @Positive BigDecimal qty) {
        CurrentUser.requireWarehouse(warehouseId);
        return allocation.preview(warehouseId, productId, customerId, orderType == null ? OutboundOrderType.SALES : orderType,
                qty, strategy);
    }
}

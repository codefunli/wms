package com.wms.inventory.web;

import com.wms.common.tx.TxRetry;
import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import com.wms.inventory.domain.AdjustmentReason;
import com.wms.inventory.domain.StockAdjustmentStatus;
import com.wms.inventory.service.StockAdjustmentService;
import com.wms.inventory.web.CountDtos.AdjustmentRequest;
import com.wms.inventory.web.CountDtos.AdjustmentSummary;
import com.wms.inventory.web.CountDtos.AdjustmentView;
import com.wms.inventory.web.CountDtos.RejectRequest;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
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

/** Stock adjustments with maker-checker approval (design doc 8.10, INV-07). */
@RestController
@RequestMapping("/api/v1/stock-adjustments")
public class AdjustmentController {

    private final StockAdjustmentService adjustments;
    private final TxRetry tx;

    public AdjustmentController(StockAdjustmentService adjustments, TxRetry tx) {
        this.adjustments = adjustments;
        this.tx = tx;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public PageResponse<AdjustmentSummary> list(@RequestParam(required = false) Long warehouseId, @RequestParam(required = false) Long ownerId,
                                                @RequestParam(required = false) StockAdjustmentStatus status,
                                                @RequestParam(required = false) AdjustmentReason reasonCode,
                                                @RequestParam(required = false) String q,
                                                @PageableDefault(size = 30, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.of(adjustments.search(warehouseId, ownerId, status, reasonCode, q, pageable), x -> x);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('INVENTORY_ADJUST')")
    public AdjustmentView create(@Valid @RequestBody AdjustmentRequest body) {
        return tx.run(() -> adjustments.view(adjustments.save(null, body).getId()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public AdjustmentView get(@PathVariable Long id) {
        return adjustments.view(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('INVENTORY_ADJUST')")
    public AdjustmentView update(@PathVariable Long id, @Valid @RequestBody AdjustmentRequest body) {
        return tx.run(() -> adjustments.view(adjustments.save(id, body).getId()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('INVENTORY_ADJUST')")
    public void delete(@PathVariable Long id, @RequestParam(required = false) Long version) {
        tx.run(() -> {
            adjustments.delete(id, version);
            return null;
        });
    }

    @PostMapping("/{id}/submit")
    @PreAuthorize("hasAuthority('INVENTORY_ADJUST')")
    public AdjustmentView submit(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> adjustments.view(adjustments.submit(id, body == null ? null : body.version()).getId()));
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAuthority('ADJUST_APPROVE')")
    public AdjustmentView approve(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> adjustments.view(adjustments.approve(id, body == null ? null : body.version()).getId()));
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAuthority('ADJUST_APPROVE')")
    public AdjustmentView reject(@PathVariable Long id, @Valid @RequestBody RejectRequest body) {
        return tx.run(() -> adjustments.view(adjustments.reject(id, body.version(), body.reason()).getId()));
    }
}

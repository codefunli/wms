package com.wms.inventory.web;

import com.wms.common.tx.TxRetry;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.service.PutawayStrategyService;
import com.wms.inventory.web.StrategyDtos.PickFaceRequest;
import com.wms.inventory.web.StrategyDtos.PickFaceView;
import com.wms.inventory.web.StrategyDtos.PutawayRuleRequest;
import com.wms.inventory.web.StrategyDtos.PutawayRuleView;
import com.wms.inventory.web.StrategyDtos.PutawaySimulation;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Putaway strategy: rules, fixed pick locations and simulation (design doc 8.4, 7.4.2). */
@RestController
public class PutawayStrategyController {

    private final PutawayStrategyService service;
    private final TxRetry tx;

    public PutawayStrategyController(PutawayStrategyService service, TxRetry tx) {
        this.service = service;
        this.tx = tx;
    }

    @GetMapping("/api/v1/putaway-rules")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public List<PutawayRuleView> list(@RequestParam Long warehouseId) {
        return service.list(warehouseId);
    }

    @PostMapping("/api/v1/putaway-rules")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public PutawayRuleView create(@Valid @RequestBody PutawayRuleRequest body) {
        return tx.run(() -> service.save(null, body));
    }

    @PutMapping("/api/v1/putaway-rules/{id}")
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public PutawayRuleView update(@PathVariable Long id, @Valid @RequestBody PutawayRuleRequest body) {
        return tx.run(() -> service.save(id, body));
    }

    @DeleteMapping("/api/v1/putaway-rules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public void delete(@PathVariable Long id, @RequestParam(required = false) Long version) {
        tx.run(() -> {
            service.delete(id, version);
            return null;
        });
    }

    @GetMapping("/api/v1/putaway-rules/simulate")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public PutawaySimulation simulate(@RequestParam Long warehouseId, @RequestParam Long productId,
                                      @RequestParam(required = false) Long lotId,
                                      @RequestParam(required = false) StockStatus status,
                                      @RequestParam @Positive BigDecimal qty) {
        return service.simulate(warehouseId, productId, lotId, status, qty);
    }

    @GetMapping("/api/v1/pick-faces")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public List<PickFaceView> faces(@RequestParam Long warehouseId, @RequestParam(required = false) Long productId) {
        return service.faces(warehouseId, productId);
    }

    @PostMapping("/api/v1/pick-faces")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public PickFaceView createFace(@Valid @RequestBody PickFaceRequest body) {
        return tx.run(() -> service.saveFace(null, body));
    }

    @PutMapping("/api/v1/pick-faces/{id}")
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public PickFaceView updateFace(@PathVariable Long id, @Valid @RequestBody PickFaceRequest body) {
        return tx.run(() -> service.saveFace(id, body));
    }

    @DeleteMapping("/api/v1/pick-faces/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public void deleteFace(@PathVariable Long id) {
        tx.run(() -> {
            service.deleteFace(id);
            return null;
        });
    }
}

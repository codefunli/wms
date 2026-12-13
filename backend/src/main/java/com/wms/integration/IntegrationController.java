package com.wms.integration;

import com.wms.common.tx.TxRetry;
import com.wms.integration.IntegrationDtos.DocumentStatus;
import com.wms.integration.IntegrationDtos.InboundOrderPush;
import com.wms.integration.IntegrationDtos.OutboundOrderPush;
import com.wms.integration.IntegrationDtos.PushResult;
import com.wms.integration.IntegrationDtos.StockPage;
import jakarta.validation.Valid;
import java.time.Instant;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** API for external systems, authenticated with X-API-Key (design doc 7.4.9). */
@RestController
@RequestMapping("/api/v1/integrations")
public class IntegrationController {

    private final IntegrationOrderService service;
    private final TxRetry tx;

    public IntegrationController(IntegrationOrderService service, TxRetry tx) {
        this.service = service;
        this.tx = tx;
    }

    /** 201 when created, 200 when an existing document was updated or the same content was sent again. */
    @PostMapping("/inbound-orders")
    @PreAuthorize("hasAuthority('SCOPE_inbound:write')")
    public ResponseEntity<PushResult> pushInbound(@Valid @RequestBody InboundOrderPush body) {
        PushResult r = tx.run(() -> service.pushInbound(body));
        return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK).body(r);
    }

    @GetMapping("/inbound-orders/{externalRef}")
    @PreAuthorize("hasAuthority('SCOPE_inbound:write')")
    public DocumentStatus inbound(@PathVariable String externalRef, @RequestParam String warehouseCode) {
        return service.inboundStatus(warehouseCode, externalRef);
    }

    @PostMapping("/inbound-orders/{externalRef}/cancel")
    @PreAuthorize("hasAuthority('SCOPE_inbound:write')")
    public DocumentStatus cancelInbound(@PathVariable String externalRef, @RequestParam String warehouseCode) {
        return tx.run(() -> service.cancelInbound(warehouseCode, externalRef));
    }

    @PostMapping("/outbound-orders")
    @PreAuthorize("hasAuthority('SCOPE_outbound:write')")
    public ResponseEntity<PushResult> pushOutbound(@Valid @RequestBody OutboundOrderPush body) {
        PushResult r = tx.run(() -> service.pushOutbound(body));
        return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK).body(r);
    }

    @GetMapping("/outbound-orders/{externalRef}")
    @PreAuthorize("hasAuthority('SCOPE_outbound:write')")
    public DocumentStatus outbound(@PathVariable String externalRef, @RequestParam String warehouseCode) {
        return service.outboundStatus(warehouseCode, externalRef);
    }

    @PostMapping("/outbound-orders/{externalRef}/cancel")
    @PreAuthorize("hasAuthority('SCOPE_outbound:write')")
    public DocumentStatus cancelOutbound(@PathVariable String externalRef, @RequestParam String warehouseCode) {
        return tx.run(() -> service.cancelOutbound(warehouseCode, externalRef));
    }

    /** Stock per product; updatedSince returns only products whose stock moved since then (incremental sync). */
    @GetMapping("/inventory")
    @PreAuthorize("hasAuthority('SCOPE_inventory:read')")
    public StockPage inventory(@RequestParam String warehouseCode, @RequestParam(required = false) String sku,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant updatedSince,
                               @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "100") int size) {
        return service.inventory(warehouseCode, sku, updatedSince, Math.max(0, page), size);
    }
}

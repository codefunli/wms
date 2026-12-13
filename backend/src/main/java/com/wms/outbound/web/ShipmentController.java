package com.wms.outbound.web;

import com.wms.common.tx.TxRetry;
import com.wms.common.web.PageResponse;
import com.wms.outbound.domain.ShipmentStatus;
import com.wms.outbound.service.ShipmentService;
import com.wms.outbound.web.OutboundDtos.AddPackagesRequest;
import com.wms.outbound.web.OutboundDtos.ShipRequest;
import com.wms.outbound.web.OutboundDtos.ShipmentRequest;
import com.wms.outbound.web.OutboundDtos.ShipmentSummary;
import com.wms.outbound.web.OutboundDtos.ShipmentUpdateRequest;
import com.wms.outbound.web.OutboundDtos.ShipmentView;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Shipments handed to carriers (OUT-07). */
@RestController
@RequestMapping("/api/v1/shipments")
public class ShipmentController {

    private final ShipmentService shipments;
    private final TxRetry tx;

    public ShipmentController(ShipmentService shipments, TxRetry tx) {
        this.shipments = shipments;
        this.tx = tx;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SHIPMENT_VIEW')")
    public PageResponse<ShipmentSummary> list(@RequestParam Long warehouseId, @RequestParam(required = false) ShipmentStatus status,
                                              @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.of(shipments.search(warehouseId, status, pageable), shipments::summary);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('SHIPMENT_VIEW')")
    public ShipmentView get(@PathVariable Long id) {
        return shipments.view(shipments.get(id));
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SHIPMENT_MANAGE')")
    public ResponseEntity<ShipmentView> create(@Valid @RequestBody ShipmentRequest body) {
        ShipmentView v = tx.run(() -> shipments.view(shipments.create(body.warehouseId(), body.carrierId(), body.trackingNo())));
        return ResponseEntity.created(URI.create("/api/v1/shipments/" + v.id())).body(v);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('SHIPMENT_MANAGE')")
    public ShipmentView update(@PathVariable Long id, @Valid @RequestBody ShipmentUpdateRequest body) {
        return tx.run(() -> shipments.view(shipments.update(id, body.version(), body.carrierId(), body.trackingNo())));
    }

    @PostMapping("/{id}/packages")
    @PreAuthorize("hasAuthority('SHIPMENT_MANAGE')")
    public ShipmentView addPackages(@PathVariable Long id, @Valid @RequestBody AddPackagesRequest body) {
        return tx.run(() -> shipments.view(shipments.addPackages(id, body.packageIds(), body.packageNos())));
    }

    @DeleteMapping("/{id}/packages/{packageId}")
    @PreAuthorize("hasAuthority('SHIPMENT_MANAGE')")
    public ShipmentView removePackage(@PathVariable Long id, @PathVariable Long packageId) {
        return tx.run(() -> shipments.view(shipments.removePackage(id, packageId)));
    }

    @PostMapping("/{id}/ship")
    @PreAuthorize("hasAuthority('SHIPMENT_MANAGE')")
    public ShipmentView ship(@PathVariable Long id, @Valid @RequestBody(required = false) ShipRequest body) {
        return tx.run(() -> shipments.view(shipments.ship(id, body == null ? null : body.version(),
                body == null ? null : body.trackingNo())));
    }
}

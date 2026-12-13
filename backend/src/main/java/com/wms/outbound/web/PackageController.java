package com.wms.outbound.web;

import com.wms.common.label.LabelFormat;
import com.wms.common.tx.TxRetry;
import com.wms.outbound.service.OutboundDocumentService;
import com.wms.outbound.service.PackingService;
import com.wms.outbound.web.OutboundDtos.ClosePackageRequest;
import com.wms.outbound.web.OutboundDtos.PackScanRequest;
import com.wms.outbound.web.OutboundDtos.PackageView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Cartons at the packing station (OUT-06). */
@RestController
@RequestMapping("/api/v1/packages")
public class PackageController {

    private final PackingService packing;
    private final OutboundDocumentService documents;
    private final TxRetry tx;

    public PackageController(PackingService packing, OutboundDocumentService documents, TxRetry tx) {
        this.packing = packing;
        this.documents = documents;
        this.tx = tx;
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public PackageView get(@PathVariable Long id) {
        return packing.packageView(packing.get(id));
    }

    @PostMapping("/{id}/scan")
    @PreAuthorize("hasAuthority('OUTBOUND_PACK')")
    public PackageView scan(@PathVariable Long id, @Valid @RequestBody PackScanRequest body) {
        return tx.run(() -> packing.packageView(packing.scan(id, body)));
    }

    @DeleteMapping("/{id}/items/{itemId}")
    @PreAuthorize("hasAuthority('OUTBOUND_PACK')")
    public PackageView removeItem(@PathVariable Long id, @PathVariable Long itemId) {
        return tx.run(() -> packing.packageView(packing.removeItem(id, itemId)));
    }

    @PostMapping("/{id}/close")
    @PreAuthorize("hasAuthority('OUTBOUND_PACK')")
    public PackageView close(@PathVariable Long id, @Valid @RequestBody(required = false) ClosePackageRequest body) {
        return tx.run(() -> packing.packageView(packing.close(id, body == null ? null : body.weightKg())));
    }

    @PostMapping("/{id}/reopen")
    @PreAuthorize("hasAuthority('OUTBOUND_PACK')")
    public PackageView reopen(@PathVariable Long id) {
        return tx.run(() -> packing.packageView(packing.reopen(id)));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('OUTBOUND_PACK')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void discard(@PathVariable Long id) {
        tx.run(() -> {
            packing.discard(id);
            return null;
        });
    }

    @GetMapping("/{id}/label")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public ResponseEntity<byte[]> label(@PathVariable Long id, @RequestParam(defaultValue = "pdf") String format) {
        var p = packing.get(id);
        return LabelFormat.of(format).respond(p.getPackageNo(),
                () -> documents.shippingPdf(p.getOutboundOrderId(), p.getId()),
                () -> documents.shippingZpl(p.getOutboundOrderId(), p.getId()));
    }
}

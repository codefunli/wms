package com.wms.inventory.web;

import com.wms.common.tx.TxRetry;
import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import com.wms.inventory.domain.TransferOrderStatus;
import com.wms.inventory.service.TransferService;
import com.wms.inventory.web.TransferDtos.TransferRequest;
import com.wms.inventory.web.TransferDtos.TransferSummary;
import com.wms.inventory.web.TransferDtos.TransferView;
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

/** Warehouse transfers (design doc 8.21, INV-04). */
@RestController
@RequestMapping("/api/v1/transfers")
public class TransferController {

    private final TransferService transfers;
    private final TxRetry tx;

    public TransferController(TransferService transfers, TxRetry tx) {
        this.transfers = transfers;
        this.tx = tx;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public PageResponse<TransferSummary> list(@RequestParam(required = false) Long warehouseId, @RequestParam(required = false) Long ownerId,
                                              @RequestParam(required = false) TransferOrderStatus status,
                                              @RequestParam(required = false) String q,
                                              @PageableDefault(size = 30, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.of(transfers.search(warehouseId, ownerId, status, q, pageable), x -> x);
    }

    /** Every active warehouse may receive a transfer, including ones the user cannot operate in. */
    @GetMapping("/destinations")
    @PreAuthorize("hasAuthority('TRANSFER_CREATE')")
    public java.util.List<TransferDtos.WarehouseRef> destinations() {
        return transfers.destinations();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public TransferView get(@PathVariable Long id) {
        return transfers.view(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('TRANSFER_CREATE')")
    public TransferView create(@Valid @RequestBody TransferRequest body) {
        return tx.run(() -> transfers.view(transfers.create(body).getId()));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('TRANSFER_CREATE')")
    public TransferView update(@PathVariable Long id, @Valid @RequestBody TransferRequest body) {
        return tx.run(() -> transfers.view(transfers.update(id, body).getId()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('TRANSFER_CREATE')")
    public void delete(@PathVariable Long id, @RequestParam(required = false) Long version) {
        tx.run(() -> {
            transfers.delete(id, version);
            return null;
        });
    }

    @PostMapping("/{id}/confirm")
    @PreAuthorize("hasAuthority('TRANSFER_CREATE')")
    public TransferView confirm(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> transfers.view(transfers.confirm(id, body == null ? null : body.version()).getId()));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('TRANSFER_CREATE')")
    public TransferView cancel(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> transfers.view(transfers.cancel(id, body == null ? null : body.version()).getId()));
    }
}

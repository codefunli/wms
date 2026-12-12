package com.wms.inventory.web;

import com.wms.common.tx.TxRetry;
import com.wms.common.web.PageResponse;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.service.DocRef;
import com.wms.inventory.service.InventoryQueryService;
import com.wms.inventory.service.InventoryQueryService.BalanceFilter;
import com.wms.inventory.service.InventoryQueryService.TxnFilter;
import com.wms.inventory.service.InventoryService;
import com.wms.inventory.service.StockKey;
import com.wms.inventory.web.InventoryDtos.BalanceView;
import com.wms.inventory.web.InventoryDtos.MoveRequest;
import com.wms.inventory.web.InventoryDtos.ProductSummary;
import com.wms.inventory.web.InventoryDtos.StatusChangeRequest;
import com.wms.inventory.web.InventoryDtos.TxnResponse;
import com.wms.inventory.web.InventoryDtos.TxnView;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {

    private final InventoryQueryService queries;
    private final InventoryService inventory;
    private final TxRetry tx;

    private final com.wms.inventory.service.StockAlertService alerts;

    public InventoryController(InventoryQueryService queries, InventoryService inventory, TxRetry tx,
                               com.wms.inventory.service.StockAlertService alerts) {
        this.alerts = alerts;
        this.queries = queries;
        this.inventory = inventory;
        this.tx = tx;
    }

    @GetMapping("/balances")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public PageResponse<BalanceView> balances(@RequestParam(required = false) Long warehouseId,
                                              @RequestParam(required = false) Long productId,
                                              @RequestParam(required = false) Long locationId,
                                              @RequestParam(required = false) Long lotId,
                                              @RequestParam(required = false) StockStatus status,
                                              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate expiryBefore,
                                              @RequestParam(defaultValue = "false") boolean availableOnly,
                                              @PageableDefault(size = 50) Pageable pageable) {
        var f = new BalanceFilter(warehouseId, productId, locationId, lotId, status, expiryBefore, availableOnly);
        return PageResponse.of(queries.balances(f, pageable), b -> b);
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public PageResponse<ProductSummary> summary(@RequestParam(required = false) Long warehouseId,
                                                @RequestParam(required = false) String q,
                                                @PageableDefault(size = 50) Pageable pageable) {
        return PageResponse.of(queries.summary(warehouseId, q, pageable), s -> s);
    }

    @GetMapping("/by-location/{locationId}")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public List<BalanceView> byLocation(@PathVariable Long locationId) {
        return queries.byLocation(locationId);
    }

    @GetMapping("/transactions")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public PageResponse<TxnView> transactions(@RequestParam(required = false) Long warehouseId,
                                              @RequestParam(required = false) Long productId,
                                              @RequestParam(required = false) Long locationId,
                                              @RequestParam(required = false) TxnType txnType,
                                              @RequestParam(required = false) String refType,
                                              @RequestParam(required = false) Long refId,
                                              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                                              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
                                              @RequestParam(required = false) Long performedBy,
                                              @PageableDefault(size = 50) Pageable pageable) {
        var f = new TxnFilter(warehouseId, productId, locationId, txnType, refType, refId, fromDate, toDate, performedBy);
        return PageResponse.of(queries.transactions(f, pageable), t -> t);
    }

    @PostMapping("/moves")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('INVENTORY_MOVE')")
    public TxnResponse move(@Valid @RequestBody MoveRequest r) {
        StockStatus status = r.status() == null ? StockStatus.AVAILABLE : r.status();
        StockKey from = new StockKey(r.warehouseId(), r.fromLocationId(), r.productId(), r.lotId(), status);
        return tx.run(() -> TxnResponse.of(inventory.move(from, from.withLocation(r.toLocationId()), r.qty(), false,
                TxnType.MOVE, DocRef.reason(r.reasonCode()))));
    }

    @PostMapping("/status-changes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('INVENTORY_ADJUST')")
    public TxnResponse changeStatus(@Valid @RequestBody StatusChangeRequest r) {
        StockKey from = new StockKey(r.warehouseId(), r.locationId(), r.productId(), r.lotId(), r.fromStatus());
        return tx.run(() -> TxnResponse.of(inventory.move(from, from.withStatus(r.toStatus()), r.qty(), false,
                TxnType.STATUS_CHANGE, DocRef.reason(r.reasonCode()))));
    }

    @GetMapping("/alerts")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public List<CountDtos.StockAlert> alerts(@RequestParam Long warehouseId,
                                             @RequestParam com.wms.inventory.service.StockAlertService.AlertType type,
                                             @RequestParam(required = false) @jakarta.validation.constraints.Min(1) Integer days) {
        return alerts.alerts(warehouseId, type, days);
    }
}

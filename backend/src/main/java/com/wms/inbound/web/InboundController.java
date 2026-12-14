package com.wms.inbound.web;

import com.wms.common.tx.TxRetry;
import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import com.wms.inbound.domain.InboundOrder;
import com.wms.inbound.domain.InboundOrderStatus;
import com.wms.inbound.domain.ReceiptStatus;
import com.wms.inbound.service.InboundOrderService;
import com.wms.inbound.service.ReceiptService;
import com.wms.inbound.service.ReceiptLabelService;
import com.wms.common.label.LabelFormat;
import com.wms.inbound.web.InboundDtos.CompleteResult;
import com.wms.inbound.web.InboundDtos.OrderRequest;
import com.wms.inbound.web.InboundDtos.OrderSummary;
import com.wms.inbound.web.InboundDtos.OrderView;
import com.wms.inbound.web.InboundDtos.QcRequest;
import com.wms.inbound.web.InboundDtos.ReceiptLineView;
import com.wms.inbound.web.InboundDtos.ReceiptView;
import com.wms.inbound.web.InboundDtos.ScanRequest;
import com.wms.inbound.web.InboundDtos.ScanResult;
import com.wms.inbound.web.InboundDtos.StartReceiptRequest;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.service.PutawayService;
import com.wms.auth.service.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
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

/** Inbound orders, receiving sessions and putaway suggestions (design doc 7.3, IN-01…IN-05). */
@RestController
@RequestMapping("/api/v1")
@Validated
public class InboundController {

    private final InboundOrderService orders;
    private final ReceiptService receipts;
    private final PutawayService putaway;
    private final ReceiptLabelService labels;
    private final com.wms.task.web.TaskViews taskViews;
    private final com.wms.task.repository.WarehouseTaskRepository taskRepo;
    private final TxRetry tx;

    public InboundController(InboundOrderService orders, ReceiptService receipts, PutawayService putaway,
                             ReceiptLabelService labels, com.wms.task.web.TaskViews taskViews,
                             com.wms.task.repository.WarehouseTaskRepository taskRepo, TxRetry tx) {
        this.taskViews = taskViews;
        this.taskRepo = taskRepo;
        this.orders = orders;
        this.receipts = receipts;
        this.putaway = putaway;
        this.labels = labels;
        this.tx = tx;
    }

    @GetMapping("/inbound-orders")
    @PreAuthorize("hasAuthority('INBOUND_VIEW')")
    public PageResponse<OrderSummary> list(@RequestParam(required = false) Long warehouseId,
                                           @RequestParam(required = false) Long ownerId,
                                           @RequestParam(required = false) InboundOrderStatus status,
                                           @RequestParam(required = false) String q,
                                           @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.of(orders.search(warehouseId, ownerId, status, q, pageable), orders::summary);
    }

    @GetMapping("/inbound-orders/{id}")
    @PreAuthorize("hasAuthority('INBOUND_VIEW')")
    public OrderView get(@PathVariable Long id) {
        return orders.view(orders.get(id));
    }

    @PostMapping("/inbound-orders")
    @PreAuthorize("hasAuthority('INBOUND_EDIT')")
    public ResponseEntity<OrderView> create(@Valid @RequestBody OrderRequest body) {
        OrderView v = tx.run(() -> orders.view(orders.create(body)));
        return ResponseEntity.created(URI.create("/api/v1/inbound-orders/" + v.id())).body(v);
    }

    @PutMapping("/inbound-orders/{id}")
    @PreAuthorize("hasAuthority('INBOUND_EDIT')")
    public OrderView update(@PathVariable Long id, @Valid @RequestBody OrderRequest body) {
        return tx.run(() -> orders.view(orders.update(id, body)));
    }

    @DeleteMapping("/inbound-orders/{id}")
    @PreAuthorize("hasAuthority('INBOUND_EDIT')")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id, @RequestParam(required = false) Long version) {
        tx.run(() -> {
            orders.delete(id, version);
            return null;
        });
    }

    @PostMapping("/inbound-orders/{id}/confirm")
    @PreAuthorize("hasAuthority('INBOUND_EDIT')")
    public OrderView confirm(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> orders.view(orders.confirm(id, version(body))));
    }

    @PostMapping("/inbound-orders/{id}/cancel")
    @PreAuthorize("hasAuthority('INBOUND_EDIT')")
    public OrderView cancel(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> orders.view(orders.cancel(id, version(body))));
    }

    @PostMapping("/inbound-orders/{id}/close")
    @PreAuthorize("hasAuthority('INBOUND_EDIT')")
    public OrderView close(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> orders.view(orders.close(id, version(body))));
    }

    @PostMapping("/inbound-orders/{id}/receipts")
    @PreAuthorize("hasAuthority('INBOUND_RECEIVE')")
    public ResponseEntity<ReceiptView> startReceipt(@PathVariable Long id, @Valid @RequestBody StartReceiptRequest body) {
        ReceiptView v = tx.run(() -> receipts.view(receipts.start(id, body.dockLocationId())));
        return ResponseEntity.created(URI.create("/api/v1/receipts/" + v.id())).body(v);
    }

    @GetMapping("/receipts")
    @PreAuthorize("hasAuthority('INBOUND_VIEW')")
    public PageResponse<ReceiptView> receipts(@RequestParam(required = false) Long warehouseId,
                                              @RequestParam(required = false) Long inboundOrderId,
                                              @RequestParam(required = false) ReceiptStatus status,
                                              @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.of(receipts.search(warehouseId, inboundOrderId, status, pageable), receipts::view);
    }

    @GetMapping("/receipts/{id}")
    @PreAuthorize("hasAuthority('INBOUND_VIEW')")
    public ReceiptView receipt(@PathVariable Long id) {
        return receipts.view(receipts.get(id));
    }

    @PostMapping("/receipts/{id}/scan")
    @PreAuthorize("hasAuthority('INBOUND_RECEIVE')")
    public ScanResult scan(@PathVariable Long id, @Valid @RequestBody ScanRequest body) {
        return tx.run(() -> receipts.scan(id, body));
    }

    @DeleteMapping("/receipts/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('INBOUND_RECEIVE')")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void deleteLine(@PathVariable Long id, @PathVariable Long lineId) {
        tx.run(() -> {
            receipts.deleteLine(id, lineId);
            return null;
        });
    }

    @PutMapping("/receipts/{id}/lines/{lineId}/qc")
    @PreAuthorize("hasAuthority('INBOUND_QC')")
    public ReceiptLineView qc(@PathVariable Long id, @PathVariable Long lineId, @Valid @RequestBody QcRequest body) {
        return tx.run(() -> receipts.qc(id, lineId, body));
    }

    @PostMapping("/receipts/{id}/complete")
    @PreAuthorize("hasAuthority('INBOUND_RECEIVE')")
    public CompleteResult complete(@PathVariable Long id) {
        return tx.run(() -> {
            List<Long> taskIds = receipts.complete(id);
            return new CompleteResult(receipts.view(receipts.get(id)), taskIds);
        });
    }

    /** Receiving labels: PDF for any printer, ZPL for thermal printers. copies per label, 1–20. */
    @GetMapping("/receipts/{id}/labels")
    @PreAuthorize("hasAuthority('INBOUND_RECEIVE')")
    public ResponseEntity<byte[]> labels(@PathVariable Long id, @RequestParam(defaultValue = "pdf") String format,
                                         @RequestParam(required = false) Long lineId,
                                         @RequestParam(defaultValue = "1") @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(20) int copies) {
        LabelFormat f = LabelFormat.of(format);
        String name = receipts.get(id).getReceiptNo();
        return f.respond(name, () -> labels.pdf(id, lineId, copies), () -> labels.zpl(id, lineId, copies));
    }

    @GetMapping("/inbound/docks")
    @PreAuthorize("hasAuthority('INBOUND_RECEIVE')")
    public List<InboundDtos.DockView> docks(@RequestParam Long warehouseId) {
        return receipts.docks(warehouseId);
    }

    /** Putaway tasks generated by every receipt of the order. */
    @GetMapping("/inbound-orders/{id}/tasks")
    @PreAuthorize("hasAuthority('INBOUND_VIEW')")
    public List<com.wms.task.web.TaskDtos.TaskView> orderTasks(@PathVariable Long id) {
        orders.get(id);
        List<Long> lineIds = receipts.lineIdsOfOrder(id);
        if (lineIds.isEmpty()) {
            return List.of();
        }
        return taskViews.of(taskRepo.findAll(com.wms.common.data.Specs.<com.wms.task.domain.WarehouseTask>eq("refType", ReceiptService.TASK_REF)
                .and((r, q, cb) -> r.get("refId").in(lineIds)), Sort.by("id")));
    }

    @GetMapping("/putaway/suggestions")
    @PreAuthorize("hasAuthority('INBOUND_RECEIVE')")
    public List<PutawayService.Suggestion> suggestions(@RequestParam Long warehouseId, @RequestParam Long productId,
                                                       @RequestParam(required = false) Long lotId,
                                                       @RequestParam(defaultValue = "AVAILABLE") StockStatus status,
                                                       @RequestParam @Positive BigDecimal qty) {
        CurrentUser.requireWarehouse(warehouseId);
        return putaway.suggest(warehouseId, productId, lotId, status, qty, 3);
    }

    private static Long version(ActionRequest body) {
        return body == null ? null : body.version();
    }
}

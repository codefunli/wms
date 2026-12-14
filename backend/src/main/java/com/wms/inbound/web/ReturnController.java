package com.wms.inbound.web;

import com.wms.common.tx.TxRetry;
import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import com.wms.inbound.domain.ReturnOrderStatus;
import com.wms.inbound.service.ReturnOrderService;
import com.wms.inbound.web.ReturnDtos.InspectRequest;
import com.wms.inbound.web.ReturnDtos.ReceiveRequest;
import com.wms.inbound.web.ReturnDtos.ReceiveResult;
import com.wms.inbound.web.ReturnDtos.ReturnRequest;
import com.wms.inbound.web.ReturnDtos.ReturnSummary;
import com.wms.inbound.web.ReturnDtos.ReturnView;
import com.wms.inbound.web.ReturnDtos.ReturnableLine;
import com.wms.inbound.web.ReturnDtos.ShippedOrder;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Customer returns / RMA (design doc 8.17, IN-08). */
@RestController
@RequestMapping("/api/v1/return-orders")
public class ReturnController {

    private final ReturnOrderService returns;
    private final TxRetry tx;

    public ReturnController(ReturnOrderService returns, TxRetry tx) {
        this.returns = returns;
        this.tx = tx;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('RETURN_VIEW')")
    public PageResponse<ReturnSummary> list(@RequestParam(required = false) Long warehouseId, @RequestParam(required = false) Long ownerId,
                                            @RequestParam(required = false) ReturnOrderStatus status,
                                            @RequestParam(required = false) Long outboundOrderId,
                                            @RequestParam(required = false) String q,
                                            @PageableDefault(size = 30, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.of(returns.search(warehouseId, ownerId, status, outboundOrderId, q, pageable), x -> x);
    }

    @GetMapping("/shipped-orders")
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public List<ShippedOrder> shippedOrders(@RequestParam Long warehouseId, @RequestParam(required = false) String q) {
        return returns.shippedOrders(warehouseId, q);
    }

    @GetMapping("/returnable")
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public List<ReturnableLine> returnable(@RequestParam Long outboundOrderId, @RequestParam(required = false) Long excludeReturnId) {
        return returns.returnable(outboundOrderId, excludeReturnId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public ReturnView create(@Valid @RequestBody ReturnRequest body) {
        return tx.run(() -> returns.view(returns.save(null, body).getId()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('RETURN_VIEW')")
    public ReturnView get(@PathVariable Long id) {
        return returns.view(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public ReturnView update(@PathVariable Long id, @Valid @RequestBody ReturnRequest body) {
        return tx.run(() -> returns.view(returns.save(id, body).getId()));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public ReturnView cancel(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> returns.view(returns.cancel(id, body == null ? null : body.version()).getId()));
    }

    @PostMapping("/{id}/receive")
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public ReceiveResult receive(@PathVariable Long id, @Valid @RequestBody ReceiveRequest body) {
        return tx.run(() -> returns.receive(id, body));
    }

    @PostMapping("/{id}/lines/{lineId}/reset")
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public ReturnView resetLine(@PathVariable Long id, @PathVariable Long lineId) {
        return tx.run(() -> returns.view(returns.resetLine(id, lineId).getId()));
    }

    @PostMapping("/{id}/finish-receiving")
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public ReturnView finishReceiving(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> returns.view(returns.finishReceiving(id, body == null ? null : body.version()).getId()));
    }

    @PostMapping("/{id}/lines/{lineId}/inspect")
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public ReturnView inspect(@PathVariable Long id, @PathVariable Long lineId, @Valid @RequestBody InspectRequest body) {
        return tx.run(() -> returns.view(returns.inspect(id, lineId, body).getId()));
    }

    @PostMapping("/{id}/close")
    @PreAuthorize("hasAuthority('RETURN_EDIT')")
    public ReturnView close(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> returns.view(returns.close(id, body == null ? null : body.version()).getId()));
    }
}

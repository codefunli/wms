package com.wms.inventory.web;

import com.wms.common.tx.TxRetry;
import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import com.wms.inventory.domain.CycleCountStatus;
import com.wms.inventory.domain.CycleCountType;
import com.wms.inventory.service.CycleCountService;
import com.wms.inventory.web.CountDtos.CountEntry;
import com.wms.inventory.web.CountDtos.CountLineView;
import com.wms.inventory.web.CountDtos.CountLpnView;
import com.wms.inventory.web.CountDtos.LpnCountRequest;
import com.wms.inventory.web.CountDtos.CountRequest;
import com.wms.inventory.web.CountDtos.CountSummary;
import com.wms.inventory.web.CountDtos.CountView;
import com.wms.inventory.web.CountDtos.RecountRequest;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Stock counts: plan, start, count bin by bin, recount, review and complete (design doc 8.10, INV-06). */
@RestController
@RequestMapping("/api/v1/cycle-counts")
public class CountController {

    private final CycleCountService counts;
    private final TxRetry tx;

    public CountController(CycleCountService counts, TxRetry tx) {
        this.counts = counts;
        this.tx = tx;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('COUNT_VIEW')")
    public PageResponse<CountSummary> list(@RequestParam(required = false) Long warehouseId, @RequestParam(required = false) Long ownerId,
                                           @RequestParam(required = false) CycleCountStatus status,
                                           @RequestParam(required = false) CycleCountType countType,
                                           @RequestParam(required = false) String q,
                                           @PageableDefault(size = 30, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.of(counts.search(warehouseId, ownerId, status, countType, q, pageable), x -> x);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('COUNT_MANAGE')")
    public CountView create(@Valid @RequestBody CountRequest body) {
        return tx.run(() -> counts.view(counts.create(body).getId()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('COUNT_VIEW')")
    public CountView get(@PathVariable Long id) {
        return counts.view(id);
    }

    @PostMapping("/{id}/start")
    @PreAuthorize("hasAuthority('COUNT_MANAGE')")
    public CountView start(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> counts.view(counts.start(id, version(body)).getId()));
    }

    @GetMapping("/{id}/locations/{locationId}/lines")
    @PreAuthorize("hasAuthority('COUNT_EXECUTE')")
    public List<CountLineView> locationLines(@PathVariable Long id, @PathVariable Long locationId) {
        return counts.locationLines(id, locationId);
    }

    @PostMapping("/{id}/count")
    @PreAuthorize("hasAuthority('COUNT_EXECUTE')")
    public CountLineView count(@PathVariable Long id, @Valid @RequestBody CountEntry body) {
        return tx.run(() -> counts.count(id, body));
    }

    @PostMapping("/{id}/lpns")
    @PreAuthorize("hasAuthority('COUNT_EXECUTE')")
    public CountLpnView countLpn(@PathVariable Long id, @Valid @RequestBody LpnCountRequest body) {
        return tx.run(() -> counts.countLpn(id, body));
    }

    @PostMapping("/{id}/locations/{locationId}/close")
    @PreAuthorize("hasAuthority('COUNT_EXECUTE')")
    public CountView closeLocation(@PathVariable Long id, @PathVariable Long locationId) {
        return tx.run(() -> counts.closeLocation(id, locationId));
    }

    @PostMapping("/{id}/recount")
    @PreAuthorize("hasAuthority('COUNT_MANAGE')")
    public CountView recount(@PathVariable Long id, @Valid @RequestBody RecountRequest body) {
        return tx.run(() -> counts.view(counts.recount(id, body.lineIds()).getId()));
    }

    @PostMapping("/{id}/submit")
    @PreAuthorize("hasAuthority('COUNT_MANAGE')")
    public CountView submit(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> counts.view(counts.submit(id, version(body)).getId()));
    }

    @PostMapping("/{id}/complete")
    @PreAuthorize("hasAuthority('COUNT_MANAGE')")
    public CountView complete(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> counts.view(counts.complete(id, version(body)).getId()));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('COUNT_MANAGE')")
    public CountView cancel(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> counts.view(counts.cancel(id, version(body)).getId()));
    }

    private static Long version(ActionRequest body) {
        return body == null ? null : body.version();
    }
}

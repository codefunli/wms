package com.wms.outbound.web;

import com.wms.common.tx.TxRetry;
import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import com.wms.outbound.domain.WaveStatus;
import com.wms.outbound.service.OutboundDocumentService;
import com.wms.outbound.service.SortService;
import com.wms.outbound.service.WaveService;
import com.wms.outbound.web.OutboundDtos.PackScanRequest;
import com.wms.outbound.web.OutboundDtos.ReleaseResult;
import com.wms.outbound.web.OutboundDtos.WaveRequest;
import com.wms.outbound.web.OutboundDtos.WaveView;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Pick waves (OUT-03, OUT-04). */
@RestController
@RequestMapping("/api/v1/waves")
public class WaveController {

    private final WaveService waves;
    private final OutboundDocumentService documents;
    private final TxRetry tx;

    private final SortService sorting;

    public WaveController(WaveService waves, OutboundDocumentService documents, TxRetry tx, SortService sorting) {
        this.sorting = sorting;
        this.waves = waves;
        this.documents = documents;
        this.tx = tx;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public PageResponse<WaveView> list(@RequestParam Long warehouseId, @RequestParam(required = false) WaveStatus status,
                                       @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.of(waves.search(warehouseId, status, pageable), w -> waves.view(w, false));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public WaveView get(@PathVariable Long id) {
        return waves.view(waves.get(id), true);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('WAVE_MANAGE')")
    public ResponseEntity<WaveView> create(@Valid @RequestBody WaveRequest body) {
        WaveView v = tx.run(() -> waves.view(waves.create(body.warehouseId(), body.orderIds(), body.pickMethod()), true));
        return ResponseEntity.created(URI.create("/api/v1/waves/" + v.id())).body(v);
    }

    @PostMapping("/{id}/release")
    @PreAuthorize("hasAuthority('WAVE_MANAGE')")
    public ReleaseResult release(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> waves.release(id, body == null ? null : body.version()));
    }

    /** Sort wall of a batch wave: one slot per order with picked and sorted totals. */
    @GetMapping("/{id}/sort")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public SortService.SortView sortView(@PathVariable Long id) {
        return sorting.view(id);
    }

    /** One scan at the sort wall: says which slot (order) the item goes to. */
    @PostMapping("/{id}/sort")
    @PreAuthorize("hasAuthority('OUTBOUND_PACK')")
    public SortService.SortResult sort(@PathVariable Long id, @Valid @RequestBody PackScanRequest body,
                                       @RequestParam(required = false) Long ownerId) {
        return tx.run(() -> sorting.sort(id, body, ownerId));
    }

    /** Takes goods back out of an order's slot; they wait to be sorted again (design doc 8.24). */
    @PostMapping("/{id}/sort/{orderId}/remove")
    @PreAuthorize("hasAuthority('OUTBOUND_PACK')")
    public SortService.SortResult unsort(@PathVariable Long id, @PathVariable Long orderId, @Valid @RequestBody PackScanRequest body) {
        return tx.run(() -> sorting.unsort(id, orderId, body));
    }

    /** Tote labels of the cart slots (one per order) of a released batch or cluster wave (design doc 8.29). */
    @GetMapping("/{id}/cart-labels")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public ResponseEntity<byte[]> cartLabels(@PathVariable Long id) {
        var w = waves.get(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + w.getWaveNo() + "-cart.pdf\"")
                .body(documents.cartLabelsPdf(w));
    }

    @GetMapping("/{id}/pick-list")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public ResponseEntity<byte[]> pickList(@PathVariable Long id) {
        var w = waves.get(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + w.getWaveNo() + ".pdf\"")
                .body(documents.pickListPdf(w));
    }
}

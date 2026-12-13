package com.wms.inventory.web;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.label.LabelFormat;
import com.wms.common.label.LabelRenderer;
import com.wms.common.label.LabelRenderer.LocationLabel;
import com.wms.common.web.PageResponse;
import com.wms.inventory.domain.LpnStatus;
import com.wms.inventory.service.LpnService;
import com.wms.inventory.service.LpnService.LpnRow;
import com.wms.inventory.service.LpnService.LpnView;
import com.wms.inventory.service.LpnService.TransferItem;
import com.wms.inventory.service.LpnService.TransferResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** License plates (design doc 8.26): create codes, look up, move a whole pallet, print labels. */
@RestController
@RequestMapping("/api/v1/lpns")
public class LpnController {

    public record CreateRequest(@NotNull Long warehouseId, @Min(1) @Max(200) Integer count) {
    }

    public record TransferItemRequest(@NotNull Long productId, Long lotId, @NotNull @Positive BigDecimal qty) {
    }

    /** Goods onto another pallet in the same bin: no items = the whole pallet (merge). */
    public record TransferRequest(@NotBlank @Size(max = 30) String toLpn,
                                  @Valid @Size(max = 200) List<TransferItemRequest> items) {
    }

    public record MoveRequest(@NotBlank String toLocation, boolean force) {
    }

    private static final int MAX_LABELS = 200;

    private final LpnService lpns;
    private final LabelRenderer renderer;

    private final com.wms.common.tx.TxRetry tx;
    private final com.wms.common.i18n.Messages messages;

    public LpnController(LpnService lpns, LabelRenderer renderer, com.wms.common.tx.TxRetry tx, com.wms.common.i18n.Messages messages) {
        this.tx = tx;
        this.messages = messages;
        this.lpns = lpns;
        this.renderer = renderer;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public PageResponse<LpnRow> search(@RequestParam Long warehouseId,
                                       @RequestParam(required = false) String q,
                                       @RequestParam(required = false) LpnStatus status,
                                       @RequestParam(required = false) Long locationId,
                                       @RequestParam(required = false) Long productId,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        return lpns.search(warehouseId, q, status, locationId, productId, Math.max(page, 0), Math.min(Math.max(size, 1), 200));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyAuthority('INBOUND_RECEIVE', 'INVENTORY_MOVE')")
    public List<LpnView> create(@Valid @RequestBody CreateRequest req) {
        return lpns.create(req.warehouseId(), req.count() == null ? 1 : req.count());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW') or hasAuthority('TASK_EXECUTE')")
    public LpnView get(@PathVariable Long id) {
        return lpns.view(id);
    }

    @GetMapping("/by-code")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW') or hasAuthority('TASK_EXECUTE')")
    public LpnView byCode(@RequestParam Long warehouseId, @RequestParam String code) {
        return lpns.byCode(warehouseId, code);
    }

    /** Puts away (when the LPN has open putaway tasks) or moves the whole LPN to the scanned location. */
    @PostMapping("/{id}/move")
    @PreAuthorize("hasAnyAuthority('INVENTORY_MOVE', 'TASK_EXECUTE')")
    public LpnView move(@PathVariable Long id, @Valid @RequestBody MoveRequest req) {
        return lpns.move(id, req.toLocation(), req.force());
    }

    @PostMapping("/{id}/transfer")
    @PreAuthorize("hasAnyAuthority('INVENTORY_MOVE', 'TASK_EXECUTE')")
    public TransferResult transfer(@PathVariable Long id, @Valid @RequestBody TransferRequest req) {
        return lpns.transfer(id, req.toLpn(), req.items() == null ? null
                : req.items().stream().map(i -> new TransferItem(i.productId(), i.lotId(), i.qty())).toList());
    }

    @GetMapping("/labels")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW') or hasAuthority('INBOUND_RECEIVE')")
    public ResponseEntity<byte[]> labels(@RequestParam List<Long> ids, @RequestParam(defaultValue = "pdf") String format) {
        LabelFormat f = LabelFormat.of(format);
        if (ids.isEmpty() || ids.size() > MAX_LABELS) {
            throw new ApiException(ErrorCode.BULK_LIMIT_EXCEEDED, ids.size(), MAX_LABELS);
        }
        if (f == LabelFormat.PDF) {
            // A6 pallet label with contents and SSCC (written when created, hence its own transaction)
            var labels = tx.run(() -> lpns.labels(ids));
            return f.respond("lpns", () -> renderer.lpnPdf(labels, messages.get("label.pallet"), messages.get("label.contents")), null);
        }
        List<LocationLabel> labels = ids.stream().map(lpns::view).map(v -> new LocationLabel(v.lpnNo(), lpns.labelSubtitle(v))).toList();
        return f.respond("lpns", () -> renderer.locationsPdf(labels), () -> renderer.locationsZpl(labels));
    }
}

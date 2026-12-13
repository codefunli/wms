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
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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

    public record MoveRequest(@NotBlank String toLocation, boolean force) {
    }

    private static final int MAX_LABELS = 200;

    private final LpnService lpns;
    private final LabelRenderer renderer;

    public LpnController(LpnService lpns, LabelRenderer renderer) {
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

    @GetMapping("/labels")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW') or hasAuthority('INBOUND_RECEIVE')")
    public ResponseEntity<byte[]> labels(@RequestParam List<Long> ids, @RequestParam(defaultValue = "pdf") String format) {
        LabelFormat f = LabelFormat.of(format);
        if (ids.isEmpty() || ids.size() > MAX_LABELS) {
            throw new ApiException(ErrorCode.BULK_LIMIT_EXCEEDED, ids.size(), MAX_LABELS);
        }
        List<LocationLabel> labels = ids.stream().map(lpns::view).map(v -> new LocationLabel(v.lpnNo(), lpns.labelSubtitle(v))).toList();
        return f.respond("lpns", () -> renderer.locationsPdf(labels), () -> renderer.locationsZpl(labels));
    }
}

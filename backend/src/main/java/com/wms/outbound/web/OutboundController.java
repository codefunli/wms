package com.wms.outbound.web;

import com.wms.common.label.LabelFormat;
import com.wms.common.tx.TxRetry;
import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.Reservation;
import com.wms.outbound.domain.ReservationStatus;
import com.wms.outbound.service.AllocationService;
import com.wms.outbound.service.OutboundCancelService;
import com.wms.outbound.service.OutboundDocumentService;
import com.wms.outbound.service.OutboundOrderService;
import com.wms.outbound.service.PackingService;
import com.wms.outbound.service.WaveService;
import com.wms.outbound.web.OutboundDtos.AllocateRequest;
import com.wms.outbound.web.OutboundDtos.AllocationResult;
import com.wms.outbound.web.OutboundDtos.BulkAllocateRequest;
import com.wms.outbound.web.OutboundDtos.BulkAllocationItem;
import com.wms.outbound.web.OutboundDtos.OrderRequest;
import com.wms.outbound.web.OutboundDtos.OrderSummary;
import com.wms.outbound.web.OutboundDtos.OrderView;
import com.wms.outbound.web.OutboundDtos.PackageView;
import com.wms.outbound.web.OutboundDtos.PackingView;
import com.wms.outbound.web.OutboundDtos.ReleaseResult;
import com.wms.outbound.web.OutboundDtos.ReservationView;
import com.wms.common.error.ApiException;
import com.wms.task.web.TaskDtos.TaskView;
import com.wms.task.web.TaskViews;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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

/** Outbound orders: CRUD, allocation, release to picking, cancel, packing station (design doc 7.4.5). */
@RestController
@RequestMapping("/api/v1/outbound-orders")
@Validated
public class OutboundController {

    private final OutboundOrderService orders;
    private final AllocationService allocation;
    private final WaveService waves;
    private final PackingService packing;
    private final OutboundCancelService cancels;
    private final OutboundDocumentService documents;
    private final TaskViews taskViews;
    private final TxRetry tx;
    private final com.wms.common.i18n.Messages messages;

    public OutboundController(com.wms.common.i18n.Messages messages, OutboundOrderService orders, AllocationService allocation, WaveService waves,
                              PackingService packing, OutboundCancelService cancels, OutboundDocumentService documents,
                              TaskViews taskViews, TxRetry tx) {
        this.orders = orders;
        this.allocation = allocation;
        this.waves = waves;
        this.packing = packing;
        this.cancels = cancels;
        this.documents = documents;
        this.taskViews = taskViews;
        this.tx = tx;
        this.messages = messages;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public PageResponse<OrderSummary> list(@RequestParam(required = false) Long warehouseId,
                                           @RequestParam(required = false) Long ownerId,
                                           @RequestParam(required = false) OutboundOrderStatus status,
                                           @RequestParam(required = false) Long waveId,
                                           @RequestParam(required = false) String q,
                                           @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.of(orders.search(warehouseId, ownerId, status, waveId, q, pageable), orders::summary);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public OrderView get(@PathVariable Long id) {
        return orders.view(orders.get(id));
    }

    @PostMapping
    @PreAuthorize("hasAuthority('OUTBOUND_EDIT')")
    public ResponseEntity<OrderView> create(@Valid @RequestBody OrderRequest body) {
        OrderView v = tx.run(() -> orders.view(orders.create(body)));
        return ResponseEntity.created(URI.create("/api/v1/outbound-orders/" + v.id())).body(v);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('OUTBOUND_EDIT')")
    public OrderView update(@PathVariable Long id, @Valid @RequestBody OrderRequest body) {
        return tx.run(() -> orders.view(orders.update(id, body)));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('OUTBOUND_EDIT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id, @RequestParam(required = false) Long version) {
        tx.run(() -> {
            orders.delete(id, version);
            return null;
        });
    }

    @PostMapping("/{id}/confirm")
    @PreAuthorize("hasAuthority('OUTBOUND_EDIT')")
    public OrderView confirm(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> orders.view(orders.confirm(id, version(body))));
    }

    @PostMapping("/{id}/allocate")
    @PreAuthorize("hasAuthority('OUTBOUND_ALLOCATE')")
    public AllocationResult allocate(@PathVariable Long id, @RequestBody(required = false) AllocateRequest body) {
        AllocateRequest req = body == null ? new AllocateRequest(null, null, false) : body;
        return tx.run(() -> allocation.allocate(id, req));
    }

    /** Allocates several orders by priority, required date and age; each order in its own transaction. */
    @PostMapping("/allocate")
    @PreAuthorize("hasAuthority('OUTBOUND_ALLOCATE')")
    public List<BulkAllocationItem> allocateMany(@Valid @RequestBody BulkAllocateRequest body) {
        List<OutboundOrder> sorted = new ArrayList<>(body.orderIds().stream().distinct().map(orders::get).toList());
        sorted.sort((a, b) -> {
            int c = Short.compare(a.getPriority(), b.getPriority());
            if (c != 0) {
                return c;
            }
            if (a.getRequiredDate() != null || b.getRequiredDate() != null) {
                if (a.getRequiredDate() == null) {
                    return 1;
                }
                if (b.getRequiredDate() == null) {
                    return -1;
                }
                c = a.getRequiredDate().compareTo(b.getRequiredDate());
                if (c != 0) {
                    return c;
                }
            }
            return a.getCreatedAt().compareTo(b.getCreatedAt());
        });
        List<BulkAllocationItem> out = new ArrayList<>();
        for (OutboundOrder o : sorted) {
            try {
                AllocationResult r = tx.run(() -> allocation.allocate(o.getId(), new AllocateRequest(null, body.strategy(), body.allowPartial())));
                out.add(new BulkAllocationItem(o.getId(), o.getOrderNo(), true, r.fullyAllocated(), null, null));
            } catch (ApiException e) {
                out.add(new BulkAllocationItem(o.getId(), o.getOrderNo(), false, null, e.code().name(),
                        messages.get("error." + e.code().name() + ".detail", e.args())));
            }
        }
        return out;
    }

    @PostMapping("/{id}/deallocate")
    @PreAuthorize("hasAuthority('OUTBOUND_ALLOCATE')")
    public OrderView deallocate(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> orders.view(allocation.deallocate(id, version(body))));
    }

    /** Order-level release: creates the pick tasks of this order now (a wave of one). */
    @PostMapping("/{id}/release")
    @PreAuthorize("hasAuthority('WAVE_MANAGE')")
    public ReleaseResult release(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> waves.releaseOrder(id, version(body)));
    }

    /** Cancels the order; returns the MOVE tasks that bring already picked goods back to storage. */
    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('OUTBOUND_EDIT')")
    public List<TaskView> cancel(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> taskViews.of(cancels.cancel(id, version(body))));
    }

    @GetMapping("/{id}/reservations")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public List<ReservationView> reservations(@PathVariable Long id) {
        OutboundOrder o = orders.get(id);
        var ls = orders.lines(o.getId());
        List<Reservation> rs = new ArrayList<>(allocation.reservations(ls, ReservationStatus.ACTIVE));
        rs.addAll(allocation.reservations(ls, ReservationStatus.PICKED));
        rs.addAll(allocation.reservations(ls, ReservationStatus.SHIPPED));
        return allocation.views(rs, ls);
    }

    @GetMapping("/{id}/packing")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public PackingView packingView(@PathVariable Long id) {
        return packing.view(orders.get(id));
    }

    /** Packing station lookup by order number or external (marketplace) reference, as scanned from the pick list. */
    @GetMapping("/by-code")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public OrderView byCode(@RequestParam Long warehouseId, @RequestParam String code) {
        String c = code.trim();
        var page = orders.search(warehouseId, null, null, null, c, Pageable.ofSize(5));
        OutboundOrder o = page.getContent().stream()
                .filter(x -> c.equalsIgnoreCase(x.getOrderNo()) || c.equalsIgnoreCase(x.getExternalRef()))
                .findFirst().orElseThrow(() -> new ApiException(com.wms.common.error.ErrorCode.BARCODE_NOT_FOUND, c));
        return orders.view(o);
    }

    @PostMapping("/{id}/packages")
    @PreAuthorize("hasAuthority('OUTBOUND_PACK')")
    public ResponseEntity<PackageView> openPackage(@PathVariable Long id) {
        PackageView v = tx.run(() -> packing.packageView(packing.open(id)));
        return ResponseEntity.created(URI.create("/api/v1/packages/" + v.id())).body(v);
    }

    /** Packs a pallet picked whole for the order as one closed package (design doc 8.26). */
    @PostMapping("/{id}/pallets")
    @PreAuthorize("hasAuthority('OUTBOUND_PACK')")
    public ResponseEntity<PackageView> packPallet(@PathVariable Long id, @Valid @RequestBody OutboundDtos.PalletPackRequest body) {
        PackageView v = tx.run(() -> packing.packageView(packing.packPallet(id, body.lpnCode(), body.weightKg())));
        return ResponseEntity.created(URI.create("/api/v1/packages/" + v.id())).body(v);
    }

    /** Shipping labels of every carton of the order. */
    @GetMapping("/{id}/labels")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public ResponseEntity<byte[]> labels(@PathVariable Long id, @RequestParam(defaultValue = "pdf") String format) {
        String name = orders.get(id).getOrderNo();
        return LabelFormat.of(format).respond(name, () -> documents.shippingPdf(id, null), () -> documents.shippingZpl(id, null));
    }

    /** Delivery note (A4 PDF) of the packed goods, with lots and serials; signed on hand-over. */
    @GetMapping("/{id}/delivery-note")
    @PreAuthorize("hasAuthority('OUTBOUND_VIEW')")
    public ResponseEntity<byte[]> deliveryNote(@PathVariable Long id) {
        String name = orders.get(id).getOrderNo();
        byte[] pdf = documents.deliveryNotePdf(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + name + "-delivery-note.pdf\"")
                .body(pdf);
    }

    private static Long version(ActionRequest body) {
        return body == null ? null : body.version();
    }
}

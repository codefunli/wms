package com.wms.inventory.service;

import com.wms.masterdata.service.OwnerService;
import com.wms.realtime.NotificationService;
import com.wms.auth.service.AuthenticatedUser;
import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.common.web.Versions;
import com.wms.inbound.domain.InboundOrder;
import com.wms.inbound.domain.InboundOrderLine;
import com.wms.inbound.domain.InboundOrderStatus;
import com.wms.inbound.domain.InboundOrderType;
import com.wms.inbound.repository.InboundOrderLineRepository;
import com.wms.inbound.repository.InboundOrderRepository;
import com.wms.inbound.service.InboundReceivedEvent;
import com.wms.inventory.domain.TransferOrder;
import com.wms.inventory.domain.TransferOrderLine;
import com.wms.inventory.domain.TransferOrderStatus;
import com.wms.inventory.repository.TransferOrderLineRepository;
import com.wms.inventory.repository.TransferOrderRepository;
import com.wms.inventory.web.TransferDtos.LineRequest;
import com.wms.inventory.web.TransferDtos.LineView;
import com.wms.inventory.web.TransferDtos.TransferRequest;
import com.wms.inventory.web.TransferDtos.TransferSummary;
import com.wms.inventory.web.TransferDtos.TransferView;
import com.wms.masterdata.domain.Lot;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.Warehouse;
import com.wms.masterdata.repository.LotRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.UomRepository;
import com.wms.masterdata.repository.WarehouseRepository;
import com.wms.masterdata.service.UomConversionService;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderLine;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.OutboundOrderType;
import com.wms.outbound.domain.Reservation;
import com.wms.outbound.domain.ReservationStatus;
import com.wms.outbound.repository.OutboundOrderRepository;
import com.wms.outbound.service.AllocationService;
import com.wms.outbound.service.OutboundCancelService;
import com.wms.outbound.service.OutboundOrderEvent;
import com.wms.outbound.service.OutboundOrderService;
import com.wms.outbound.web.OutboundDtos;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Warehouse transfers (design doc 8.21, INV-04).
 *
 * <p>Confirming a transfer creates a TRANSFER outbound order at the source warehouse, which then goes through the
 * normal allocate, pick, pack and ship flow. When that order ships, a TRANSFER inbound order is created at the
 * destination with exactly the lots and quantities that left, so receiving there checks against what is really on
 * the truck. The transfer is in transit in between and completes once the destination has received or closed it.
 */
@Service
@Transactional
public class TransferService {

    private final OwnerService owners;

    private final NotificationService notifications;

    public static final String PREFIX = "CK";

    private final TransferOrderRepository transfers;
    private final TransferOrderLineRepository lines;
    private final WarehouseRepository warehouses;
    private final ProductRepository products;
    private final UomRepository uoms;
    private final LotRepository lots;
    private final UomConversionService conversion;
    private final OutboundOrderService outbound;
    private final OutboundOrderRepository outboundOrders;
    private final OutboundCancelService outboundCancel;
    private final AllocationService allocation;
    private final InboundOrderRepository inboundOrders;
    private final InboundOrderLineRepository inboundLines;
    private final DocumentNumberService numbers;
    private final EntityManager em;
    private final Messages messages;

    public TransferService(OwnerService owners, TransferOrderRepository transfers, TransferOrderLineRepository lines,
                           WarehouseRepository warehouses, ProductRepository products, UomRepository uoms,
                           LotRepository lots, UomConversionService conversion, OutboundOrderService outbound,
                           OutboundOrderRepository outboundOrders, OutboundCancelService outboundCancel,
                           AllocationService allocation, InboundOrderRepository inboundOrders,
                           InboundOrderLineRepository inboundLines, DocumentNumberService numbers, EntityManager em,
                           Messages messages,
            NotificationService notifications) {
        this.owners = owners;
        this.notifications = notifications;
        this.transfers = transfers;
        this.lines = lines;
        this.warehouses = warehouses;
        this.products = products;
        this.uoms = uoms;
        this.lots = lots;
        this.conversion = conversion;
        this.outbound = outbound;
        this.outboundOrders = outboundOrders;
        this.outboundCancel = outboundCancel;
        this.allocation = allocation;
        this.inboundOrders = inboundOrders;
        this.inboundLines = inboundLines;
        this.numbers = numbers;
        this.em = em;
        this.messages = messages;
    }

    /** Transfers leaving or arriving at the warehouse (all accessible warehouses when none is given). */
    @Transactional(readOnly = true)
    public Page<TransferSummary> search(Long warehouseId, Long ownerId, TransferOrderStatus status, String q, Pageable pageable) {
        Specification<TransferOrder> spec = Specs.<TransferOrder>eq("status", status).and(Specs.eq("ownerId", ownerId)).and(Specs.search(q, "transferNo"));
        if (warehouseId != null) {
            CurrentUser.requireWarehouse(warehouseId);
            spec = spec.and((r, cq, cb) -> cb.or(cb.equal(r.get("fromWarehouseId"), warehouseId),
                    cb.equal(r.get("toWarehouseId"), warehouseId)));
        } else {
            AuthenticatedUser me = CurrentUser.require();
            if (!me.allWarehouses()) {
                List<Long> whs = List.copyOf(me.warehouseIds());
                spec = spec.and((r, cq, cb) -> whs.isEmpty() ? cb.disjunction()
                        : cb.or(r.get("fromWarehouseId").in(whs), r.get("toWarehouseId").in(whs)));
            }
        }
        return transfers.findAll(spec, pageable).map(this::summary);
    }

    @Transactional(readOnly = true)
    public TransferView view(Long id) {
        TransferOrder t = transfers.findById(id).orElseThrow(() -> ApiException.notFound("transfer", id));
        requireAccess(t);
        return view(t);
    }

    @Transactional(readOnly = true)
    public List<com.wms.inventory.web.TransferDtos.WarehouseRef> destinations() {
        return warehouses.findAll(Specs.<Warehouse>eq("isActive", true), Sort.by("code")).stream()
                .map(w -> new com.wms.inventory.web.TransferDtos.WarehouseRef(w.getId(), w.getCode(), w.getName())).toList();
    }

    public TransferOrder create(TransferRequest req) {
        TransferOrder t = new TransferOrder();
        t.setTransferNo(numbers.next(PREFIX));
        t.setStatus(TransferOrderStatus.DRAFT);
        apply(t, req);
        t = transfers.saveAndFlush(t);
        replaceLines(t, req.lines());
        return t;
    }

    public TransferOrder update(Long id, TransferRequest req) {
        TransferOrder t = lockChecked(id, req.version(), TransferOrderStatus.DRAFT);
        apply(t, req);
        replaceLines(t, req.lines());
        return t;
    }

    public void delete(Long id, Long version) {
        TransferOrder t = lockChecked(id, version, TransferOrderStatus.DRAFT);
        lines.deleteAll(lines(t.getId()));
        transfers.delete(t);
    }

    /** DRAFT → CONFIRMED: the outbound order at the source is created already confirmed, ready for allocation. */
    public TransferOrder confirm(Long id, Long version) {
        TransferOrder t = lockChecked(id, version, TransferOrderStatus.DRAFT);
        List<TransferOrderLine> ls = lines(t.getId());
        if (ls.isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.noLines"));
        }
        Warehouse to = warehouses.findById(t.getToWarehouseId()).orElseThrow();
        List<OutboundDtos.OrderLineRequest> orderLines = ls.stream()
                .map(l -> new OutboundDtos.OrderLineRequest(l.getProductId(), l.getUomId(), l.getQty())).toList();
        OutboundOrder o = outbound.create(new OutboundDtos.OrderRequest(t.getFromWarehouseId(), t.getOwnerId(), null, null,
                OutboundOrderType.TRANSFER, t.getTransferNo(), (short) 5, t.getRequiredDate(),
                to.getCode() + " · " + to.getName(), null, to.getAddress(), t.getNote(), null, orderLines));
        outbound.confirm(o.getId(), null);
        t.setOutboundOrderId(o.getId());
        t.setStatus(TransferOrderStatus.CONFIRMED);
        return t;
    }

    /**
     * Cancels before the goods leave. The outbound order is cancelled with it: its reservations are released and
     * anything already picked gets a task to put it back.
     */
    public TransferOrder cancel(Long id, Long version) {
        TransferOrder t = lockChecked(id, version, TransferOrderStatus.DRAFT, TransferOrderStatus.CONFIRMED);
        if (t.getOutboundOrderId() != null) {
            OutboundOrder o = outboundOrders.findById(t.getOutboundOrderId()).orElseThrow();
            if (o.getStatus() == OutboundOrderStatus.SHIPPED) {
                throw stateError(t);
            }
            if (o.getStatus() != OutboundOrderStatus.CANCELLED) {
                outboundCancel.cancel(o.getId(), null);
            }
        }
        t.setStatus(TransferOrderStatus.CANCELLED);
        return t;
    }

    /** Follows the outbound order of a transfer: shipping puts the transfer in transit, cancelling cancels it. */
    @EventListener
    public void onOutbound(OutboundOrderEvent e) {
        TransferOrder t = transfers.findOne(Specs.eq("outboundOrderId", e.orderId())).orElse(null);
        if (t == null) {
            return;
        }
        t = em.find(TransferOrder.class, t.getId(), LockModeType.PESSIMISTIC_WRITE);
        if (t.getStatus() != TransferOrderStatus.CONFIRMED) {
            return;
        }
        if (e.kind() == OutboundOrderEvent.Kind.CANCELLED) {
            t.setStatus(TransferOrderStatus.CANCELLED);
            return;
        }
        t.setShippedAt(Instant.now());
        InboundOrder in = createInbound(t);
        if (in == null) {
            // Nothing left the source (everything short): there is nothing to receive
            t.setStatus(TransferOrderStatus.COMPLETED);
            t.setReceivedAt(Instant.now());
            return;
        }
        t.setInboundOrderId(in.getId());
        t.setStatus(TransferOrderStatus.IN_TRANSIT);
        // The destination learns that goods are on their way and which inbound order to receive them on
        notifications.notifyPermission(t.getToWarehouseId(), "INBOUND_RECEIVE", NotificationService.TRANSFER_IN_TRANSIT,
                Map.of("transferNo", t.getTransferNo(), "from", code(t.getFromWarehouseId()), "inboundOrderNo", in.getOrderNo()),
                "/inbound/orders/" + in.getId());
    }

    /** The destination finished receiving (or closed the order with a shortage): the transfer is complete. */
    @EventListener
    public void onReceived(InboundReceivedEvent e) {
        TransferOrder t = transfers.findOne(Specs.eq("inboundOrderId", e.orderId())).orElse(null);
        if (t == null) {
            return;
        }
        t = em.find(TransferOrder.class, t.getId(), LockModeType.PESSIMISTIC_WRITE);
        if (t.getStatus() == TransferOrderStatus.IN_TRANSIT) {
            t.setStatus(TransferOrderStatus.COMPLETED);
            t.setReceivedAt(Instant.now());
        }
    }

    /**
     * One inbound line per product and lot actually shipped, in base units, carrying lot number and expiry so the
     * receiver does not have to key them in. The user shipping may have no access to the destination warehouse, so
     * the order is written directly rather than through the inbound service.
     */
    private InboundOrder createInbound(TransferOrder t) {
        List<OutboundOrderLine> ols = outbound.lines(t.getOutboundOrderId());
        Map<String, Object[]> shipped = new LinkedHashMap<>();
        for (Reservation r : allocation.reservations(ols, ReservationStatus.SHIPPED)) {
            Object[] acc = shipped.computeIfAbsent(r.getProductId() + ":" + r.getLotId(),
                    k -> new Object[] {r.getProductId(), r.getLotId(), BigDecimal.ZERO});
            acc[2] = ((BigDecimal) acc[2]).add(r.getQty());
        }
        if (shipped.isEmpty()) {
            return null;
        }
        InboundOrder in = new InboundOrder();
        in.setOrderNo(numbers.next("PN"));
        in.setWarehouseId(t.getToWarehouseId());
        in.setOwnerId(t.getOwnerId());
        in.setOrderType(InboundOrderType.TRANSFER);
        in.setExternalRef(t.getTransferNo());
        in.setExpectedDate(t.getRequiredDate());
        in.setStatus(InboundOrderStatus.CONFIRMED);
        in.setNote(t.getNote());
        in = inboundOrders.saveAndFlush(in);
        int no = 1;
        for (Object[] s : shipped.values()) {
            Product p = products.findById((Long) s[0]).orElseThrow();
            Lot lot = s[1] == null ? null : lots.findById((Long) s[1]).orElseThrow();
            InboundOrderLine l = new InboundOrderLine();
            l.setInboundOrderId(in.getId());
            l.setLineNo(no++);
            l.setProductId(p.getId());
            l.setUomId(p.getBaseUomId());
            l.setExpectedQty((BigDecimal) s[2]);
            l.setReceivedQty(BigDecimal.ZERO);
            l.setLotNo(lot == null ? null : lot.getLotNo());
            l.setExpiryDate(lot == null ? null : lot.getExpiryDate());
            inboundLines.save(l);
        }
        return in;
    }

    private TransferView view(TransferOrder t) {
        Warehouse from = warehouses.findById(t.getFromWarehouseId()).orElseThrow();
        Warehouse to = warehouses.findById(t.getToWarehouseId()).orElseThrow();
        OutboundOrder o = t.getOutboundOrderId() == null ? null : outboundOrders.findById(t.getOutboundOrderId()).orElse(null);
        InboundOrder in = t.getInboundOrderId() == null ? null : inboundOrders.findById(t.getInboundOrderId()).orElse(null);

        Map<Integer, BigDecimal> shippedByLine = new HashMap<>();
        if (o != null) {
            outbound.lines(o.getId()).forEach(l -> shippedByLine.put(l.getLineNo(), l.getShippedQty()));
        }
        Map<Long, BigDecimal> receivedByProduct = new HashMap<>();
        if (in != null) {
            inboundLines.findAll(Specs.<InboundOrderLine>eq("inboundOrderId", in.getId()))
                    .forEach(l -> receivedByProduct.merge(l.getProductId(), l.getReceivedQty(), BigDecimal::add));
        }
        boolean completed = t.getStatus() == TransferOrderStatus.COMPLETED;
        List<LineView> lvs = new ArrayList<>();
        for (TransferOrderLine l : lines(t.getId())) {
            Product p = products.findById(l.getProductId()).orElseThrow();
            BigDecimal base = conversion.toBase(l.getQty(), conversion.factor(p, l.getUomId()));
            BigDecimal shippedQty = shippedByLine.getOrDefault(l.getLineNo(), BigDecimal.ZERO);
            BigDecimal received = receivedByProduct.getOrDefault(p.getId(), BigDecimal.ZERO);
            BigDecimal gap = shippedQty.subtract(received).max(BigDecimal.ZERO);
            lvs.add(new LineView(l.getId(), l.getLineNo(), p.getId(), p.getSku(), p.getName(), l.getUomId(),
                    uoms.findById(l.getUomId()).map(u -> u.getCode()).orElse(null), l.getQty(), base, shippedQty,
                    received, completed ? BigDecimal.ZERO : gap, completed ? gap : BigDecimal.ZERO));
        }
        return new TransferView(t.getId(), t.getTransferNo(), from.getId(), from.getCode(), from.getName(), to.getId(),
                to.getCode(), to.getName(), t.getStatus(), t.getRequiredDate(), t.getNote(),
                o == null ? null : o.getId(), o == null ? null : o.getOrderNo(), o == null ? null : o.getStatus().name(),
                in == null ? null : in.getId(), in == null ? null : in.getOrderNo(), in == null ? null : in.getStatus().name(),
                t.getShippedAt(), t.getReceivedAt(), t.getCreatedAt(), t.getVersion(), lvs, allowedActions(t.getStatus()), t.getOwnerId(), owners.code(t.getOwnerId()));
    }

    private TransferSummary summary(TransferOrder t) {
        return new TransferSummary(t.getId(), t.getTransferNo(), t.getFromWarehouseId(), code(t.getFromWarehouseId()),
                t.getToWarehouseId(), code(t.getToWarehouseId()), t.getStatus(), t.getRequiredDate(),
                (int) lines.count(Specs.<TransferOrderLine>eq("transferOrderId", t.getId())),
                t.getOutboundOrderId() == null ? null : outboundOrders.findById(t.getOutboundOrderId()).map(OutboundOrder::getOrderNo).orElse(null),
                t.getInboundOrderId() == null ? null : inboundOrders.findById(t.getInboundOrderId()).map(InboundOrder::getOrderNo).orElse(null),
                t.getShippedAt(), t.getReceivedAt(), t.getCreatedAt(), t.getOwnerId(), owners.code(t.getOwnerId()));
    }

    public static List<String> allowedActions(TransferOrderStatus s) {
        return switch (s) {
            case DRAFT -> List.of("edit", "delete", "confirm", "cancel");
            case CONFIRMED -> List.of("cancel");
            default -> List.of();
        };
    }

    private String code(Long warehouseId) {
        return warehouses.findById(warehouseId).map(Warehouse::getCode).orElse(null);
    }

    /** The source warehouse owns the document: creating, editing and cancelling need access to it. */
    private void apply(TransferOrder t, TransferRequest req) {
        if (Objects.equals(req.fromWarehouseId(), req.toWarehouseId())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "toWarehouseId");
        }
        CurrentUser.requireWarehouse(req.fromWarehouseId());
        warehouses.findById(req.fromWarehouseId()).orElseThrow(() -> ApiException.notFound("warehouse", req.fromWarehouseId()));
        Warehouse to = warehouses.findById(req.toWarehouseId()).orElseThrow(() -> ApiException.notFound("warehouse", req.toWarehouseId()));
        if (!Boolean.TRUE.equals(to.getIsActive())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.warehouseInactive", to.getCode()));
        }
        t.setOwnerId(owners.ownerOf(req.lines().stream().map(LineRequest::productId).toList(), req.ownerId()));
        t.setFromWarehouseId(req.fromWarehouseId());
        t.setToWarehouseId(req.toWarehouseId());
        t.setRequiredDate(req.requiredDate());
        t.setNote(Specs.trimToNull(req.note()));
    }

    private void replaceLines(TransferOrder t, List<LineRequest> reqs) {
        lines.deleteAll(lines(t.getId()));
        lines.flush();
        var seen = new HashSet<Long>();
        int no = 1;
        for (LineRequest r : reqs) {
            Product p = products.findById(r.productId()).orElseThrow(() -> ApiException.notFound("product", r.productId()));
            uoms.findById(r.uomId()).orElseThrow(() -> ApiException.notFound("uom", r.uomId()));
            // One line per product: received quantities at the destination are matched back by product
            if (!seen.add(p.getId())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.transferDuplicateProduct", p.getSku()));
            }
            conversion.toBase(r.qty(), conversion.factor(p, r.uomId()));
            TransferOrderLine l = new TransferOrderLine();
            l.setTransferOrderId(t.getId());
            l.setLineNo(no++);
            l.setProductId(p.getId());
            l.setUomId(r.uomId());
            l.setQty(r.qty());
            lines.save(l);
        }
    }

    private List<TransferOrderLine> lines(Long transferId) {
        return lines.findAll(Specs.<TransferOrderLine>eq("transferOrderId", transferId), Sort.by("lineNo"));
    }

    private TransferOrder lockChecked(Long id, Long version, TransferOrderStatus... allowed) {
        TransferOrder t = em.find(TransferOrder.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (t == null) {
            throw ApiException.notFound("transfer", id);
        }
        CurrentUser.requireWarehouse(t.getFromWarehouseId());
        Versions.check(version, t.getVersion());
        if (!List.of(allowed).contains(t.getStatus())) {
            throw stateError(t);
        }
        return t;
    }

    private void requireAccess(TransferOrder t) {
        AuthenticatedUser me = CurrentUser.require();
        if (!me.canAccessWarehouse(t.getFromWarehouseId()) && !me.canAccessWarehouse(t.getToWarehouseId())) {
            CurrentUser.requireWarehouse(t.getFromWarehouseId());
        }
    }

    private ApiException stateError(TransferOrder t) {
        return new ApiException(ErrorCode.INVALID_STATE, messages.get("state.orderStatus", t.getTransferNo(), t.getStatus()));
    }
}

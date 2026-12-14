package com.wms.inbound.service;

import com.wms.masterdata.service.OwnerService;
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
import com.wms.inbound.domain.Receipt;
import com.wms.inbound.domain.ReceiptStatus;
import com.wms.inbound.repository.InboundOrderLineRepository;
import com.wms.inbound.repository.InboundOrderRepository;
import com.wms.inbound.repository.ReceiptRepository;
import com.wms.inbound.web.InboundDtos.OrderLineRequest;
import com.wms.inbound.web.InboundDtos.OrderLineView;
import com.wms.inbound.web.InboundDtos.OrderRequest;
import com.wms.inbound.web.InboundDtos.OrderView;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.Uom;
import com.wms.masterdata.repository.PartnerRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.UomRepository;
import com.wms.masterdata.repository.WarehouseRepository;
import com.wms.masterdata.service.UomConversionService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Inbound orders (ASN / PO), design doc 3.8 and 8.3. Expected quantities are kept in the unit the user chose;
 * received_qty is in base units, so comparisons always convert expected_qty first.
 */
@Service
@Transactional
public class InboundOrderService {

    private final OwnerService owners;

    private final ApplicationEventPublisher events;

    private final InboundOrderRepository orders;
    private final InboundOrderLineRepository lines;
    private final ReceiptRepository receipts;
    private final WarehouseRepository warehouses;
    private final PartnerRepository partners;
    private final ProductRepository products;
    private final UomRepository uoms;
    private final UomConversionService conversion;
    private final DocumentNumberService numbers;
    private final EntityManager em;
    private final Messages messages;

    public InboundOrderService(OwnerService owners, InboundOrderRepository orders, InboundOrderLineRepository lines, ReceiptRepository receipts,
                               WarehouseRepository warehouses, PartnerRepository partners, ProductRepository products,
                               UomRepository uoms, UomConversionService conversion, DocumentNumberService numbers,
                               EntityManager em, Messages messages,
            ApplicationEventPublisher events) {
        this.owners = owners;
        this.events = events;
        this.orders = orders;
        this.lines = lines;
        this.receipts = receipts;
        this.warehouses = warehouses;
        this.partners = partners;
        this.products = products;
        this.uoms = uoms;
        this.conversion = conversion;
        this.numbers = numbers;
        this.em = em;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public Page<InboundOrder> search(Long warehouseId, Long ownerId, InboundOrderStatus status, String q, Pageable pageable) {
        Specification<InboundOrder> spec = Specs.<InboundOrder>eq("status", status).and(Specs.eq("ownerId", ownerId))
                .and(Specs.search(q, "orderNo", "externalRef"));
        if (warehouseId != null) {
            CurrentUser.requireWarehouse(warehouseId);
            spec = spec.and(Specs.eq("warehouseId", warehouseId));
        } else {
            AuthenticatedUser me = CurrentUser.require();
            if (!me.allWarehouses()) {
                List<Long> whs = List.copyOf(me.warehouseIds());
                spec = spec.and((r, cq, cb) -> whs.isEmpty() ? cb.disjunction() : r.get("warehouseId").in(whs));
            }
        }
        return orders.findAll(spec, pageable);
    }

    @Transactional(readOnly = true)
    public InboundOrder get(Long id) {
        InboundOrder o = orders.findById(id).orElseThrow(() -> ApiException.notFound("inboundOrder", id));
        CurrentUser.requireWarehouse(o.getWarehouseId());
        return o;
    }

    /** Loads the order with a row lock; every scan and status change of one order runs one at a time. */
    public InboundOrder lock(Long id) {
        InboundOrder o = em.find(InboundOrder.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (o == null) {
            throw ApiException.notFound("inboundOrder", id);
        }
        CurrentUser.requireWarehouse(o.getWarehouseId());
        return o;
    }

    @Transactional(readOnly = true)
    public List<InboundOrderLine> lines(Long orderId) {
        return lines.findAll(Specs.<InboundOrderLine>eq("inboundOrderId", orderId), Sort.by("lineNo"));
    }

    public InboundOrder create(OrderRequest req) {
        CurrentUser.requireWarehouse(req.warehouseId());
        warehouses.findById(req.warehouseId()).orElseThrow(() -> ApiException.notFound("warehouse", req.warehouseId()));
        InboundOrder o = new InboundOrder();
        o.setOrderNo(numbers.next("PN"));
        o.setStatus(InboundOrderStatus.DRAFT);
        apply(o, req);
        o = orders.saveAndFlush(o);
        replaceLines(o, req.lines());
        return o;
    }

    public InboundOrder update(Long id, OrderRequest req) {
        InboundOrder o = draft(id, req.version());
        // An order may not be moved to a warehouse the user cannot access
        CurrentUser.requireWarehouse(req.warehouseId());
        warehouses.findById(req.warehouseId()).orElseThrow(() -> ApiException.notFound("warehouse", req.warehouseId()));
        apply(o, req);
        replaceLines(o, req.lines());
        return o;
    }

    public void delete(Long id, Long version) {
        InboundOrder o = draft(id, version);
        lines.deleteAll(lines(o.getId()));
        orders.delete(o);
    }

    public InboundOrder confirm(Long id, Long version) {
        InboundOrder o = draft(id, version);
        if (lines(o.getId()).isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.noLines"));
        }
        o.setStatus(InboundOrderStatus.CONFIRMED);
        return o;
    }

    /**
     * Only before anything was received: afterwards the order is closed instead. Transfer orders are never cancelled
     * here: the goods already left the source warehouse, so a shortage is recorded by closing.
     */
    public InboundOrder cancel(Long id, Long version) {
        InboundOrder o = lockChecked(id, version, InboundOrderStatus.DRAFT, InboundOrderStatus.CONFIRMED);
        if (o.getOrderType() == InboundOrderType.TRANSFER || receipts.exists(Specs.<Receipt>eq("inboundOrderId", o.getId()))) {
            throw stateError(o);
        }
        o.setStatus(InboundOrderStatus.CANCELLED);
        return o;
    }

    /** Accepts the shortage and closes the order; a receiving session still open must be completed first. */
    public InboundOrder close(Long id, Long version) {
        InboundOrder o = lockChecked(id, version, InboundOrderStatus.RECEIVING, InboundOrderStatus.RECEIVED);
        if (receipts.exists(Specs.<Receipt>eq("inboundOrderId", o.getId()).and(Specs.eq("status", ReceiptStatus.IN_PROGRESS)))) {
            throw stateError(o);
        }
        boolean wasReceived = o.getStatus() == InboundOrderStatus.RECEIVED;
        o.setStatus(InboundOrderStatus.COMPLETED);
        if (!wasReceived) {
            events.publishEvent(new InboundReceivedEvent(o.getId()));
        }
        return o;
    }

    /** Remaining base quantity of a line (negative when over-received). */
    public BigDecimal expectedBase(InboundOrderLine line, Product product) {
        return conversion.toBase(line.getExpectedQty(), conversion.factor(product, line.getUomId()));
    }

    public boolean fullyReceived(Long orderId) {
        for (InboundOrderLine l : lines(orderId)) {
            Product p = products.findById(l.getProductId()).orElseThrow();
            if (l.getReceivedQty().compareTo(expectedBase(l, p)) < 0) {
                return false;
            }
        }
        return true;
    }

    public ApiException stateError(InboundOrder o) {
        return new ApiException(ErrorCode.INVALID_STATE, messages.get("state.orderStatus", o.getOrderNo(), o.getStatus()));
    }

    @Transactional(readOnly = true)
    public OrderView view(InboundOrder o) {
        List<InboundOrderLine> ls = lines(o.getId());
        Map<Long, Product> ps = products.findAllById(ls.stream().map(InboundOrderLine::getProductId).toList()).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        Map<Long, Uom> us = uoms.findAllById(ls.stream().map(InboundOrderLine::getUomId).toList()).stream()
                .collect(Collectors.toMap(Uom::getId, Function.identity()));
        List<OrderLineView> views = new ArrayList<>();
        for (InboundOrderLine l : ls) {
            Product p = ps.get(l.getProductId());
            BigDecimal factor = conversion.factor(p, l.getUomId());
            BigDecimal expected = conversion.toBase(l.getExpectedQty(), factor);
            views.add(new OrderLineView(l.getId(), l.getLineNo(), p.getId(), p.getSku(), p.getName(), l.getUomId(),
                    us.get(l.getUomId()).getCode(), factor, l.getExpectedQty(), expected, l.getReceivedQty(),
                    expected.subtract(l.getReceivedQty()).max(BigDecimal.ZERO), l.getLotNo(), l.getExpiryDate()));
        }
        return new OrderView(o.getId(), o.getOrderNo(), o.getStatus(), o.getVersion(), o.getWarehouseId(),
                warehouses.findById(o.getWarehouseId()).map(w -> w.getCode()).orElse(null), o.getSupplierId(),
                o.getSupplierId() == null ? null : partners.findById(o.getSupplierId()).map(p -> p.getName()).orElse(null), o.getOrderType(), o.getExternalRef(), o.getExpectedDate(), o.getNote(),
                o.getCreatedAt(), views, o.getOrderType() == InboundOrderType.TRANSFER
                        ? allowedActions(o.getStatus()).stream().filter(a -> !a.equals("cancel")).toList()
                        : allowedActions(o.getStatus()), o.getOwnerId(), owners.code(o.getOwnerId()));
    }

    @Transactional(readOnly = true)
    public com.wms.inbound.web.InboundDtos.OrderSummary summary(InboundOrder o) {
        List<InboundOrderLine> ls = lines(o.getId());
        BigDecimal expected = BigDecimal.ZERO, received = BigDecimal.ZERO;
        for (InboundOrderLine l : ls) {
            Product p = products.findById(l.getProductId()).orElseThrow();
            BigDecimal e = expectedBase(l, p);
            expected = expected.add(e);
            received = received.add(l.getReceivedQty().min(e));
        }
        int pct = expected.signum() == 0 ? 0
                : received.multiply(BigDecimal.valueOf(100)).divide(expected, 0, java.math.RoundingMode.DOWN).intValue();
        return new com.wms.inbound.web.InboundDtos.OrderSummary(o.getId(), o.getOrderNo(), o.getStatus(), o.getOrderType(),
                o.getWarehouseId(), warehouses.findById(o.getWarehouseId()).map(w -> w.getCode()).orElse(null),
                o.getSupplierId(), o.getSupplierId() == null ? null : partners.findById(o.getSupplierId()).map(p -> p.getName()).orElse(null),
                o.getExternalRef(), o.getExpectedDate(), o.getCreatedAt(), ls.size(), pct, o.getOwnerId(), owners.code(o.getOwnerId()));
    }

    /** Actions the UI may offer for a status; the server still checks each one. */
    public static List<String> allowedActions(InboundOrderStatus s) {
        return switch (s) {
            case DRAFT -> List.of("edit", "confirm", "delete", "cancel");
            case CONFIRMED -> List.of("receive", "cancel");
            case RECEIVING -> List.of("receive", "close");
            case RECEIVED -> List.of("close");
            case COMPLETED, CANCELLED -> List.of();
        };
    }

    private InboundOrder draft(Long id, Long version) {
        return lockChecked(id, version, InboundOrderStatus.DRAFT);
    }

    private InboundOrder lockChecked(Long id, Long version, InboundOrderStatus... allowed) {
        InboundOrder o = lock(id);
        Versions.check(version, o.getVersion());
        if (!List.of(allowed).contains(o.getStatus())) {
            throw stateError(o);
        }
        return o;
    }

    private void apply(InboundOrder o, OrderRequest req) {
        Long ownerId = owners.ownerOf(req.lines().stream().map(OrderLineRequest::productId).toList(), req.ownerId());
        owners.checkPartner(req.supplierId(), ownerId);
        o.setOwnerId(ownerId);
        o.setWarehouseId(req.warehouseId());
        o.setSupplierId(req.supplierId());
        o.setOrderType(req.orderType() == null ? InboundOrderType.PURCHASE : req.orderType());
        o.setExternalRef(Specs.trimToNull(req.externalRef()));
        o.setExpectedDate(req.expectedDate());
        o.setNote(Specs.trimToNull(req.note()));
    }

    private void replaceLines(InboundOrder o, List<OrderLineRequest> reqs) {
        lines.deleteAll(lines(o.getId()));
        lines.flush();
        int no = 1;
        for (OrderLineRequest r : reqs) {
            Product p = products.findById(r.productId()).orElseThrow(() -> ApiException.notFound("product", r.productId()));
            uoms.findById(r.uomId()).orElseThrow(() -> ApiException.notFound("uom", r.uomId()));
            // Fails early when the unit has no conversion or the quantity is not a whole number of base units
            conversion.toBase(r.expectedQty(), conversion.factor(p, r.uomId()));
            InboundOrderLine l = new InboundOrderLine();
            l.setInboundOrderId(o.getId());
            l.setLineNo(no++);
            l.setProductId(p.getId());
            l.setUomId(r.uomId());
            l.setExpectedQty(r.expectedQty());
            l.setReceivedQty(BigDecimal.ZERO);
            l.setLotNo(Specs.trimToNull(r.lotNo()));
            l.setExpiryDate(r.expiryDate());
            lines.save(l);
        }
    }
}

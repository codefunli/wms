package com.wms.outbound.service;

import com.wms.masterdata.service.OwnerService;
import com.wms.auth.service.AuthenticatedUser;
import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.common.web.Versions;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.Uom;
import com.wms.masterdata.repository.PartnerRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.UomRepository;
import com.wms.masterdata.repository.WarehouseRepository;
import com.wms.masterdata.service.UomConversionService;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderLine;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.OutboundOrderType;
import com.wms.outbound.repository.OutboundOrderLineRepository;
import com.wms.outbound.repository.OutboundOrderRepository;
import com.wms.outbound.repository.WaveRepository;
import com.wms.outbound.web.OutboundDtos.OrderLineRequest;
import com.wms.outbound.web.OutboundDtos.OrderLineView;
import com.wms.outbound.web.OutboundDtos.OrderRequest;
import com.wms.outbound.web.OutboundDtos.OrderSummary;
import com.wms.outbound.web.OutboundDtos.OrderView;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Outbound orders (design doc 3.8, OUT-01). ordered_qty is kept in the unit the user chose; allocated, picked,
 * shipped and short quantities are in base units and cumulative (allocated includes what was picked since), so
 * comparisons always convert ordered_qty first. Still to allocate = ordered - allocated - short.
 */
@Service
@Transactional
public class OutboundOrderService {

    private final OwnerService owners;

    private final OutboundOrderRepository orders;
    private final OutboundOrderLineRepository lines;
    private final WaveRepository waves;
    private final WarehouseRepository warehouses;
    private final PartnerRepository partners;
    private final ProductRepository products;
    private final UomRepository uoms;
    private final UomConversionService conversion;
    private final DocumentNumberService numbers;
    private final JdbcTemplate jdbc;
    private final EntityManager em;
    private final Messages messages;

    public OutboundOrderService(OwnerService owners, OutboundOrderRepository orders, OutboundOrderLineRepository lines, WaveRepository waves,
                                WarehouseRepository warehouses, PartnerRepository partners, ProductRepository products,
                                UomRepository uoms, UomConversionService conversion, DocumentNumberService numbers,
                                JdbcTemplate jdbc, EntityManager em, Messages messages) {
        this.owners = owners;
        this.orders = orders;
        this.lines = lines;
        this.waves = waves;
        this.warehouses = warehouses;
        this.partners = partners;
        this.products = products;
        this.uoms = uoms;
        this.conversion = conversion;
        this.numbers = numbers;
        this.jdbc = jdbc;
        this.em = em;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public Page<OutboundOrder> search(Long warehouseId, Long ownerId, OutboundOrderStatus status, Long waveId, String q, Pageable pageable) {
        Specification<OutboundOrder> spec = Specs.<OutboundOrder>eq("status", status).and(Specs.eq("waveId", waveId)).and(Specs.eq("ownerId", ownerId))
                .and(Specs.search(q, "orderNo", "externalRef", "shipToName", "shipToPhone"));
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
    public OutboundOrder get(Long id) {
        OutboundOrder o = orders.findById(id).orElseThrow(() -> ApiException.notFound("outboundOrder", id));
        CurrentUser.requireWarehouse(o.getWarehouseId());
        return o;
    }

    /** Loads the order with a row lock: allocation, picking, packing and cancel of one order run one at a time. */
    public OutboundOrder lock(Long id) {
        OutboundOrder o = em.find(OutboundOrder.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (o == null) {
            throw ApiException.notFound("outboundOrder", id);
        }
        CurrentUser.requireWarehouse(o.getWarehouseId());
        return o;
    }

    /** Locks the order, checks the version the client saw and that the order is in one of the allowed states. */
    public OutboundOrder lockChecked(Long id, Long version, OutboundOrderStatus... allowed) {
        OutboundOrder o = lock(id);
        Versions.check(version, o.getVersion());
        if (!List.of(allowed).contains(o.getStatus())) {
            throw stateError(o);
        }
        return o;
    }

    @Transactional(readOnly = true)
    public List<OutboundOrderLine> lines(Long orderId) {
        return lines.findAll(Specs.<OutboundOrderLine>eq("outboundOrderId", orderId), Sort.by("lineNo"));
    }

    public OutboundOrder create(OrderRequest req) {
        CurrentUser.requireWarehouse(req.warehouseId());
        warehouses.findById(req.warehouseId()).orElseThrow(() -> ApiException.notFound("warehouse", req.warehouseId()));
        OutboundOrder o = new OutboundOrder();
        o.setOrderNo(numbers.next("PX"));
        o.setStatus(OutboundOrderStatus.DRAFT);
        apply(o, req);
        o = orders.saveAndFlush(o);
        replaceLines(o, req.lines());
        return o;
    }

    public OutboundOrder update(Long id, OrderRequest req) {
        OutboundOrder o = lockChecked(id, req.version(), OutboundOrderStatus.DRAFT);
        CurrentUser.requireWarehouse(req.warehouseId());
        warehouses.findById(req.warehouseId()).orElseThrow(() -> ApiException.notFound("warehouse", req.warehouseId()));
        apply(o, req);
        replaceLines(o, req.lines());
        return o;
    }

    public void delete(Long id, Long version) {
        OutboundOrder o = lockChecked(id, version, OutboundOrderStatus.DRAFT);
        lines.deleteAll(lines(o.getId()));
        orders.delete(o);
    }

    public OutboundOrder confirm(Long id, Long version) {
        OutboundOrder o = lockChecked(id, version, OutboundOrderStatus.DRAFT);
        if (lines(o.getId()).isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.noLines"));
        }
        o.setStatus(OutboundOrderStatus.CONFIRMED);
        return o;
    }

    /** Ordered quantity of a line in base units. */
    public BigDecimal orderedBase(OutboundOrderLine line) {
        Product p = products.findById(line.getProductId()).orElseThrow();
        return conversion.toBase(line.getOrderedQty(), conversion.factor(p, line.getUomId()));
    }

    /** Packed base quantity per order line (sum of package items, open cartons included). */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> packedByLine(Long orderId) {
        Map<Long, BigDecimal> out = new HashMap<>();
        em.flush();
        jdbc.query("""
                select i.outbound_order_line_id, sum(i.qty) from package_items i
                join packages p on p.id = i.package_id where p.outbound_order_id = ? group by i.outbound_order_line_id""",
                rs -> {
                    out.put(rs.getLong(1), rs.getBigDecimal(2));
                }, orderId);
        return out;
    }

    public ApiException stateError(OutboundOrder o) {
        return new ApiException(ErrorCode.INVALID_STATE, messages.get("state.orderStatus", o.getOrderNo(), o.getStatus()));
    }

    @Transactional(readOnly = true)
    public OrderView view(OutboundOrder o) {
        List<OutboundOrderLine> ls = lines(o.getId());
        Map<Long, Product> ps = products.findAllById(ls.stream().map(OutboundOrderLine::getProductId).toList()).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        Map<Long, Uom> us = new HashMap<>();
        uoms.findAllById(ls.stream().flatMap(l -> java.util.stream.Stream.of(l.getUomId(), ps.get(l.getProductId()).getBaseUomId())).toList())
                .forEach(u -> us.put(u.getId(), u));
        Map<Long, BigDecimal> packed = packedByLine(o.getId());
        List<OrderLineView> views = new ArrayList<>();
        for (OutboundOrderLine l : ls) {
            Product p = ps.get(l.getProductId());
            BigDecimal factor = conversion.factor(p, l.getUomId());
            views.add(new OrderLineView(l.getId(), l.getLineNo(), p.getId(), p.getSku(), p.getName(), l.getUomId(),
                    us.get(l.getUomId()).getCode(), us.get(p.getBaseUomId()).getCode(), factor, l.getOrderedQty(),
                    conversion.toBase(l.getOrderedQty(), factor), l.getAllocatedQty(), l.getPickedQty(),
                    packed.getOrDefault(l.getId(), BigDecimal.ZERO), l.getShippedQty(), l.getShortQty()));
        }
        return new OrderView(o.getId(), o.getOrderNo(), o.getStatus(), o.getVersion(), o.getWarehouseId(),
                warehouseCode(o.getWarehouseId()), o.getCustomerId(), partnerName(o.getCustomerId()), o.getCarrierId(),
                partnerName(o.getCarrierId()), o.getWaveId(), waveNo(o.getWaveId()), o.getOrderType(), o.getExternalRef(),
                o.getPriority(), o.getRequiredDate(), o.getShipToName(), o.getShipToPhone(), o.getShipToAddress(), o.getNote(),
                o.getCreatedAt(), views, allowedActions(o.getStatus()), o.getOwnerId(), owners.code(o.getOwnerId()));
    }

    @Transactional(readOnly = true)
    public OrderSummary summary(OutboundOrder o) {
        List<OutboundOrderLine> ls = lines(o.getId());
        BigDecimal ordered = BigDecimal.ZERO, allocated = BigDecimal.ZERO, picked = BigDecimal.ZERO;
        for (OutboundOrderLine l : ls) {
            BigDecimal b = orderedBase(l);
            ordered = ordered.add(b);
            allocated = allocated.add(l.getAllocatedQty().min(b));
            picked = picked.add(l.getPickedQty().min(b));
        }
        return new OrderSummary(o.getId(), o.getOrderNo(), o.getStatus(), o.getOrderType(), o.getWarehouseId(),
                warehouseCode(o.getWarehouseId()), partnerName(o.getCustomerId()), partnerName(o.getCarrierId()),
                o.getExternalRef(), o.getPriority(), o.getRequiredDate(), waveNo(o.getWaveId()), o.getCreatedAt(), ls.size(),
                percent(allocated, ordered), percent(picked, ordered), o.getOwnerId(), owners.code(o.getOwnerId()));
    }

    /** Actions the UI may offer for a status; the server still checks each one. */
    public static List<String> allowedActions(OutboundOrderStatus s) {
        return switch (s) {
            case DRAFT -> List.of("edit", "confirm", "delete", "cancel");
            case CONFIRMED -> List.of("allocate", "cancel");
            case ALLOCATED -> List.of("allocate", "deallocate", "release", "cancel");
            case PICKING -> List.of("cancel");
            case PICKED -> List.of("pack", "cancel");
            case PACKED -> List.of("pack", "ship", "cancel");
            case SHIPPED, CANCELLED -> List.of();
        };
    }

    public String partnerName(Long id) {
        return id == null ? null : partners.findById(id).map(p -> p.getName()).orElse(null);
    }

    public String warehouseCode(Long id) {
        return warehouses.findById(id).map(w -> w.getCode()).orElse(null);
    }

    private String waveNo(Long id) {
        return id == null ? null : waves.findById(id).map(w -> w.getWaveNo()).orElse(null);
    }

    private static int percent(BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? 0 : part.multiply(BigDecimal.valueOf(100)).divide(whole, 0, RoundingMode.DOWN).intValue();
    }

    private void apply(OutboundOrder o, OrderRequest req) {
        Long ownerId = owners.ownerOf(req.lines().stream().map(OrderLineRequest::productId).toList(), req.ownerId());
        for (Long pid : new Long[] {req.customerId(), req.carrierId()}) {
            owners.checkPartner(pid, ownerId);
        }
        o.setOwnerId(ownerId);
        o.setWarehouseId(req.warehouseId());
        o.setCustomerId(req.customerId());
        o.setCarrierId(req.carrierId());
        o.setOrderType(req.orderType() == null ? OutboundOrderType.SALES : req.orderType());
        o.setExternalRef(Specs.trimToNull(req.externalRef()));
        o.setPriority(req.priority() == null ? (short) 5 : req.priority());
        o.setRequiredDate(req.requiredDate());
        o.setShipToName(Specs.trimToNull(req.shipToName()));
        o.setShipToPhone(Specs.trimToNull(req.shipToPhone()));
        o.setShipToAddress(Specs.trimToNull(req.shipToAddress()));
        o.setNote(Specs.trimToNull(req.note()));
    }

    private void replaceLines(OutboundOrder o, List<OrderLineRequest> reqs) {
        lines.deleteAll(lines(o.getId()));
        lines.flush();
        int no = 1;
        for (OrderLineRequest r : reqs) {
            Product p = products.findById(r.productId()).orElseThrow(() -> ApiException.notFound("product", r.productId()));
            uoms.findById(r.uomId()).orElseThrow(() -> ApiException.notFound("uom", r.uomId()));
            // Fails early when the unit has no conversion or the quantity is not a whole number of base units
            conversion.toBase(r.orderedQty(), conversion.factor(p, r.uomId()));
            OutboundOrderLine l = new OutboundOrderLine();
            l.setOutboundOrderId(o.getId());
            l.setLineNo(no++);
            l.setProductId(p.getId());
            l.setUomId(r.uomId());
            l.setOrderedQty(r.orderedQty());
            l.setAllocatedQty(BigDecimal.ZERO);
            l.setPickedQty(BigDecimal.ZERO);
            l.setShippedQty(BigDecimal.ZERO);
            l.setSortedQty(BigDecimal.ZERO);
            l.setShortQty(BigDecimal.ZERO);
            lines.save(l);
        }
    }
}

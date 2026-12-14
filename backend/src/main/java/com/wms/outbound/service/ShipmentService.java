package com.wms.outbound.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.common.web.Versions;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.service.DocRef;
import com.wms.inventory.service.InventoryService;
import com.wms.inventory.service.SerialService;
import com.wms.inventory.service.StockKey;
import com.wms.masterdata.repository.PartnerRepository;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderLine;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.Reservation;
import com.wms.outbound.domain.ReservationStatus;
import com.wms.outbound.domain.Shipment;
import com.wms.outbound.domain.ShipmentStatus;
import com.wms.outbound.domain.ShippingPackage;
import com.wms.outbound.repository.ShipmentRepository;
import com.wms.outbound.repository.ShippingPackageRepository;
import com.wms.outbound.web.OutboundDtos.ShipmentOrder;
import com.wms.outbound.web.OutboundDtos.ShipmentSummary;
import com.wms.outbound.web.OutboundDtos.ShipmentView;
import com.wms.system.service.SettingsService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Shipments (design doc 8.17): closed cartons are loaded on a carrier's truck; confirming the shipment issues the
 * picked stock from the packing location, consuming its reservations, and closes the orders as SHIPPED.
 */
@Service
@Transactional
public class ShipmentService {

    private final ApplicationEventPublisher events;
    private final SerialService serials;

    private final ShipmentRepository shipments;
    private final ShippingPackageRepository packages;
    private final OutboundOrderService orders;
    private final AllocationService allocation;
    private final PackingService packing;
    private final InventoryService inventory;
    private final PartnerRepository partners;
    private final SettingsService settings;
    private final DocumentNumberService numbers;
    private final JdbcTemplate jdbc;
    private final Messages messages;

    public ShipmentService(ShipmentRepository shipments, ShippingPackageRepository packages, OutboundOrderService orders,
                           AllocationService allocation, PackingService packing, InventoryService inventory,
                           PartnerRepository partners, SettingsService settings, DocumentNumberService numbers,
                           JdbcTemplate jdbc, Messages messages,
            ApplicationEventPublisher events, SerialService serials) {
        this.events = events;
        this.serials = serials;
        this.shipments = shipments;
        this.packages = packages;
        this.orders = orders;
        this.allocation = allocation;
        this.packing = packing;
        this.inventory = inventory;
        this.partners = partners;
        this.settings = settings;
        this.numbers = numbers;
        this.jdbc = jdbc;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public Page<Shipment> search(Long warehouseId, ShipmentStatus status, Pageable pageable) {
        CurrentUser.requireWarehouse(warehouseId);
        return shipments.findAll(Specs.<Shipment>eq("warehouseId", warehouseId).and(Specs.eq("status", status)), pageable);
    }

    @Transactional(readOnly = true)
    public Shipment get(Long id) {
        Shipment s = shipments.findById(id).orElseThrow(() -> ApiException.notFound("shipment", id));
        CurrentUser.requireWarehouse(s.getWarehouseId());
        return s;
    }

    public Shipment create(Long warehouseId, Long carrierId, String trackingNo) {
        CurrentUser.requireWarehouse(warehouseId);
        if (carrierId != null) {
            partners.findById(carrierId).orElseThrow(() -> ApiException.notFound("partner", carrierId));
        }
        Shipment s = new Shipment();
        s.setShipmentNo(numbers.next("GH"));
        s.setWarehouseId(warehouseId);
        s.setCarrierId(carrierId);
        s.setTrackingNo(Specs.trimToNull(trackingNo));
        s.setStatus(ShipmentStatus.PACKING);
        return shipments.save(s);
    }

    public Shipment update(Long id, Long version, Long carrierId, String trackingNo) {
        Shipment s = editable(id, version);
        if (carrierId != null) {
            partners.findById(carrierId).orElseThrow(() -> ApiException.notFound("partner", carrierId));
        }
        s.setCarrierId(carrierId);
        s.setTrackingNo(Specs.trimToNull(trackingNo));
        return s;
    }

    /** Loads closed cartons of PACKED orders of the same warehouse; a carton can be on one shipment only. */
    public Shipment addPackages(Long id, List<Long> packageIds, List<String> packageNos) {
        Shipment s = editable(id, null);
        List<ShippingPackage> ps = new ArrayList<>();
        if (packageIds != null) {
            for (Long pid : packageIds) {
                ps.add(packages.findById(pid).orElseThrow(() -> ApiException.notFound("package", pid)));
            }
        }
        if (packageNos != null) {
            for (String no : packageNos) {
                String code = no.trim().toUpperCase();
                ps.add(packages.findOne(Specs.<ShippingPackage>eq("packageNo", code))
                        .orElseThrow(() -> new ApiException(ErrorCode.BARCODE_NOT_FOUND, code)));
            }
        }
        for (ShippingPackage p : ps) {
            OutboundOrder o = orders.lock(p.getOutboundOrderId());
            if (!o.getWarehouseId().equals(s.getWarehouseId())) {
                throw new ApiException(ErrorCode.INVALID_STATE,
                        messages.get("state.orderOtherWarehouse", o.getOrderNo(), s.getWarehouseId()));
            }
            if (p.getPackedAt() == null) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.packageOpen", p.getPackageNo()));
            }
            if (p.getShipmentId() != null && !p.getShipmentId().equals(s.getId())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.packageOnShipment", p.getPackageNo()));
            }
            if (o.getStatus() != OutboundOrderStatus.PACKED) {
                throw orders.stateError(o);
            }
            p.setShipmentId(s.getId());
        }
        if (!ps.isEmpty()) {
            s.setStatus(ShipmentStatus.READY);
        }
        return s;
    }

    public Shipment removePackage(Long id, Long packageId) {
        Shipment s = editable(id, null);
        ShippingPackage p = packages.findById(packageId).filter(x -> s.getId().equals(x.getShipmentId()))
                .orElseThrow(() -> ApiException.notFound("package", packageId));
        p.setShipmentId(null);
        packages.flush();
        if (!packages.exists(Specs.<ShippingPackage>eq("shipmentId", s.getId()))) {
            s.setStatus(ShipmentStatus.PACKING);
        }
        return s;
    }

    /**
     * Goods leave the warehouse. Every order on the shipment must be PACKED with all its cartons loaded here; an
     * order that is short can only ship when outbound.allowPartialShipment is on, and the shortage is recorded.
     */
    public Shipment ship(Long id, Long version, String trackingNo) {
        Shipment s = editable(id, version);
        if (trackingNo != null) {
            s.setTrackingNo(Specs.trimToNull(trackingNo));
        }
        List<ShippingPackage> loaded = packages.findAll(Specs.<ShippingPackage>eq("shipmentId", s.getId()), Sort.by("id"));
        if (loaded.isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.shipmentEmpty", s.getShipmentNo()));
        }
        List<Long> packageIds = loaded.stream().map(ShippingPackage::getId).toList();
        serials.requireComplete(packageIds);
        for (Long orderId : new TreeSet<>(loaded.stream().map(ShippingPackage::getOutboundOrderId).toList())) {
            OutboundOrder o = orders.lock(orderId);
            if (o.getStatus() != OutboundOrderStatus.PACKED) {
                throw orders.stateError(o);
            }
            if (packing.packagesOf(o.getId()).stream().anyMatch(p -> !s.getId().equals(p.getShipmentId()))) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.orderSplitShipment", o.getOrderNo()));
            }
            List<OutboundOrderLine> ls = orders.lines(o.getId());
            boolean shortage = ls.stream().anyMatch(l -> l.getPickedQty().compareTo(orders.orderedBase(l)) < 0);
            // A shipment may carry several owners' orders: each order follows its owner's rule
            if (shortage && !settings.flag(SettingsService.OUT_ALLOW_PARTIAL_SHIPMENT, s.getWarehouseId(), o.getOwnerId(), false)) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.partialShipment", o.getOrderNo()));
            }
            Map<Long, OutboundOrderLine> byId = new LinkedHashMap<>();
            ls.forEach(l -> byId.put(l.getId(), l));
            for (Reservation r : allocation.reservations(ls, ReservationStatus.PICKED)) {
                StockKey at = new StockKey(o.getWarehouseId(), r.getLocationId(), r.getProductId(), r.getLotId(), StockStatus.AVAILABLE);
                inventory.issue(at, r.getQty(), true, TxnType.SHIP, new DocRef("SHIPMENT", s.getId(), r.getOutboundOrderLineId(), null));
                r.setStatus(ReservationStatus.SHIPPED);
                OutboundOrderLine l = byId.get(r.getOutboundOrderLineId());
                l.setShippedQty(l.getShippedQty().add(r.getQty()));
            }
            // Anything still reserved but never picked is given back; what was not shipped is recorded as short
            allocation.releaseActive(ls, allocation.reservations(ls, ReservationStatus.ACTIVE));
            for (OutboundOrderLine l : ls) {
                l.setShortQty(orders.orderedBase(l).subtract(l.getShippedQty()).max(BigDecimal.ZERO));
            }
            o.setStatus(OutboundOrderStatus.SHIPPED);
            events.publishEvent(new OutboundOrderEvent(o.getId(), OutboundOrderEvent.Kind.SHIPPED));
        }
        serials.ship(packageIds, s.getId(), s.getShipmentNo());
        // Pallets shipped whole leave with their label (design doc 8.26)
        packing.palletsShipped(loaded.stream().map(ShippingPackage::getLpnId).filter(java.util.Objects::nonNull).toList());
        s.setStatus(ShipmentStatus.SHIPPED);
        s.setShippedAt(Instant.now());
        s.setShippedBy(CurrentUser.require().id());
        return s;
    }

    @Transactional(readOnly = true)
    public ShipmentView view(Shipment s) {
        List<ShippingPackage> ps = packages.findAll(Specs.<ShippingPackage>eq("shipmentId", s.getId()), Sort.by("id"));
        Map<Long, int[]> counts = new LinkedHashMap<>();
        for (ShippingPackage p : ps) {
            counts.computeIfAbsent(p.getOutboundOrderId(), k -> new int[2])[1]++;
        }
        List<ShipmentOrder> os = new ArrayList<>();
        for (Map.Entry<Long, int[]> e : counts.entrySet()) {
            OutboundOrder o = orders.get(e.getKey());
            os.add(new ShipmentOrder(o.getId(), o.getOrderNo(), o.getStatus(), orders.partnerName(o.getCustomerId()),
                    packing.packagesOf(o.getId()).size(), e.getValue()[1]));
        }
        BigDecimal weight = ps.stream().map(ShippingPackage::getWeightKg).filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        String shippedBy = s.getShippedBy() == null ? null
                : jdbc.queryForList("select full_name from users where id = ?", String.class, s.getShippedBy()).stream().findFirst().orElse(null);
        return new ShipmentView(s.getId(), s.getShipmentNo(), s.getWarehouseId(), s.getStatus(), s.getVersion(), s.getCarrierId(),
                orders.partnerName(s.getCarrierId()), s.getTrackingNo(), s.getShippedAt(), shippedBy, s.getCreatedAt(), ps.size(),
                weight, os, ps.stream().map(packing::packageView).toList());
    }

    @Transactional(readOnly = true)
    public ShipmentSummary summary(Shipment s) {
        List<ShippingPackage> ps = packages.findAll(Specs.<ShippingPackage>eq("shipmentId", s.getId()));
        return new ShipmentSummary(s.getId(), s.getShipmentNo(), s.getStatus(), orders.partnerName(s.getCarrierId()),
                s.getTrackingNo(), ps.size(), (int) ps.stream().map(ShippingPackage::getOutboundOrderId).distinct().count(),
                s.getShippedAt(), s.getCreatedAt());
    }

    private Shipment editable(Long id, Long version) {
        Shipment s = get(id);
        if (version != null) {
            Versions.check(version, s.getVersion());
        }
        if (s.getStatus() == ShipmentStatus.SHIPPED || s.getStatus() == ShipmentStatus.DELIVERED) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.shipmentStatus", s.getShipmentNo(), s.getStatus()));
        }
        return s;
    }
}

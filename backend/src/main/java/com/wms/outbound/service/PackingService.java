package com.wms.outbound.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.inventory.service.SerialService;
import com.wms.masterdata.domain.Lot;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.repository.LotRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.UomRepository;
import com.wms.masterdata.service.UomConversionService;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderLine;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.Reservation;
import com.wms.outbound.domain.ReservationStatus;
import com.wms.outbound.domain.ShippingPackage;
import com.wms.outbound.domain.ShippingPackageItem;
import com.wms.outbound.repository.ShipmentRepository;
import com.wms.outbound.repository.ShippingPackageItemRepository;
import com.wms.outbound.repository.ShippingPackageRepository;
import com.wms.outbound.web.OutboundDtos.PackScanRequest;
import com.wms.outbound.web.OutboundDtos.PackageItemView;
import com.wms.outbound.web.OutboundDtos.PackageView;
import com.wms.outbound.web.OutboundDtos.PackingLine;
import com.wms.outbound.web.OutboundDtos.PackingView;
import com.wms.system.service.SettingsService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Packing station (design doc 8.17): picked goods are scanned into cartons. Each carton line keeps the lot it came
 * from, so the shipping step can consume exactly the reservations that were picked.
 */
@Service
@Transactional
public class PackingService {

    private final OutboundOrderService orders;
    private final AllocationService allocation;
    private final ShippingPackageRepository packages;
    private final ShippingPackageItemRepository items;
    private final ShipmentRepository shipments;
    private final ProductRepository products;
    private final UomRepository uoms;
    private final LotRepository lots;
    private final UomConversionService conversion;
    private final SettingsService settings;
    private final DocumentNumberService numbers;
    private final JdbcTemplate jdbc;
    private final Messages messages;
    private final SortService sorting;
    private final SerialService serials;

    public PackingService(OutboundOrderService orders, AllocationService allocation, ShippingPackageRepository packages,
                          ShippingPackageItemRepository items, ShipmentRepository shipments, ProductRepository products,
                          UomRepository uoms, LotRepository lots, UomConversionService conversion, SettingsService settings,
                          DocumentNumberService numbers, JdbcTemplate jdbc, Messages messages, SortService sorting,
                          SerialService serials) {
        this.sorting = sorting;
        this.serials = serials;
        this.orders = orders;
        this.allocation = allocation;
        this.packages = packages;
        this.items = items;
        this.shipments = shipments;
        this.products = products;
        this.uoms = uoms;
        this.lots = lots;
        this.conversion = conversion;
        this.settings = settings;
        this.numbers = numbers;
        this.jdbc = jdbc;
        this.messages = messages;
    }

    /** Opens a new carton; packing may start while the last picks of the order are still on their way. */
    public ShippingPackage open(Long orderId) {
        OutboundOrder o = orders.lock(orderId);
        if (o.getStatus() != OutboundOrderStatus.PICKING && o.getStatus() != OutboundOrderStatus.PICKED
                && o.getStatus() != OutboundOrderStatus.PACKED) {
            throw orders.stateError(o);
        }
        ShippingPackage p = new ShippingPackage();
        p.setPackageNo(numbers.next("TH"));
        p.setOutboundOrderId(o.getId());
        p = packages.save(p);
        if (o.getStatus() == OutboundOrderStatus.PACKED) {
            o.setStatus(OutboundOrderStatus.PICKED);
        }
        return p;
    }

    @Transactional(readOnly = true)
    public ShippingPackage get(Long id) {
        ShippingPackage p = packages.findById(id).orElseThrow(() -> ApiException.notFound("package", id));
        orders.get(p.getOutboundOrderId());
        return p;
    }

    /**
     * Scans goods into an open carton. The quantity is in the scanned unit (a carton barcode counts its factor);
     * a GS1 label supplies count and lot. Lots are taken from what was picked for the order, the given lot only.
     */
    public ShippingPackage scan(Long packageId, PackScanRequest req) {
        ShippingPackage p = openPackage(packageId);
        OutboundOrder o = orders.lock(p.getOutboundOrderId());
        UomConversionService.ScanMatch m = conversion.resolveScan(req.barcode().trim());
        Product product = m.scanned().product();
        BigDecimal units = req.qty() != null ? req.qty()
                : m.gs1() != null && m.gs1().count() != null ? BigDecimal.valueOf(m.gs1().count()) : BigDecimal.ONE;
        BigDecimal qty = conversion.toBase(units, m.scanned().factor());
        String lotNo = Specs.trimToNull(req.lotNo());
        if (lotNo == null && m.gs1() != null) {
            lotNo = m.gs1().lot();
        }
        List<OutboundOrderLine> ls = orders.lines(o.getId()).stream().filter(l -> l.getProductId().equals(product.getId())).toList();
        if (ls.isEmpty()) {
            throw new ApiException(ErrorCode.WRONG_PRODUCT, product.getSku(), o.getOrderNo());
        }
        Long lotFilter = null;
        if (lotNo != null && Boolean.TRUE.equals(product.getTrackLot())) {
            String wanted = lotNo;
            lotFilter = lots.findOne(Specs.<Lot>eq("productId", product.getId()).and(Specs.eq("lotNo", wanted)))
                    .map(Lot::getId).orElseThrow(() -> new ApiException(ErrorCode.WRONG_LOT, wanted, "—"));
        }
        // What is picked but not packed yet, per (line, lot)
        Map<String, BigDecimal> free = new LinkedHashMap<>();
        Map<String, Object[]> keyOf = new HashMap<>();
        List<Reservation> picked = allocation.reservations(ls, ReservationStatus.PICKED);
        for (Reservation r : picked) {
            if (lotFilter != null && !lotFilter.equals(r.getLotId())) {
                continue;
            }
            String k = r.getOutboundOrderLineId() + ":" + r.getLotId();
            free.merge(k, r.getQty(), BigDecimal::add);
            keyOf.put(k, new Object[] {r.getOutboundOrderLineId(), r.getLotId()});
        }
        for (ShippingPackageItem i : itemsOfOrder(o.getId())) {
            String k = i.getOutboundOrderLineId() + ":" + i.getLotId();
            free.computeIfPresent(k, (kk, v) -> v.subtract(i.getQty()));
        }
        BigDecimal available = free.values().stream().filter(v -> v.signum() > 0).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (available.compareTo(qty) < 0) {
            if (lotFilter != null && available.signum() == 0) {
                throw new ApiException(ErrorCode.WRONG_LOT, lotNo, "—");
            }
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.overPack", product.getSku(), available, qty));
        }
        // Batch waves: only what was sorted into the order's slot can be packed (design doc 8.24)
        Map<Long, BigDecimal> sortedLeft = sorting.needsSorting(o) ? sorting.sortedNotPacked(o) : null;
        if (sortedLeft != null) {
            BigDecimal sortable = ls.stream().map(l -> sortedLeft.getOrDefault(l.getId(), BigDecimal.ZERO))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sortable.compareTo(qty) < 0) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.notSorted", product.getSku(), sortable, qty));
            }
        }
        // Serial-tracked products: one serial per unit, checked before anything is written
        List<SerialService.Serial> sx = Boolean.TRUE.equals(product.getTrackSerial())
                ? serials.forPacking(product, o.getWarehouseId(), ls.stream().map(OutboundOrderLine::getId).toList(), o.getWaveId(),
                        SerialService.parse(product, req.serials(), qty))
                : List.of();
        if (!sx.isEmpty() && sx.get(0).status() == com.wms.inventory.domain.SerialStatus.PICKED) {
            // Units scanned at picking go to the order line and lot they were picked for
            for (SerialService.Serial x : sx) {
                String k = x.outboundOrderLineId() + ":" + x.lotId();
                Long lineId = x.outboundOrderLineId();
                boolean fits = free.getOrDefault(k, BigDecimal.ZERO).compareTo(BigDecimal.ONE) >= 0
                        && (sortedLeft == null || sortedLeft.getOrDefault(lineId, BigDecimal.ZERO).compareTo(BigDecimal.ONE) >= 0);
                if (!fits) {
                    throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.overPack", product.getSku(),
                            free.getOrDefault(k, BigDecimal.ZERO), BigDecimal.ONE));
                }
                free.merge(k, BigDecimal.ONE.negate(), BigDecimal::add);
                if (sortedLeft != null) {
                    sortedLeft.merge(lineId, BigDecimal.ONE.negate(), BigDecimal::add);
                }
                addItem(p, product, lineId, x.lotId(), BigDecimal.ONE);
                serials.pack(x, p.getId(), p.getPackageNo(), lineId, x.lotId());
            }
            return p;
        }
        int nextSerial = 0;
        BigDecimal left = qty;
        for (Map.Entry<String, BigDecimal> e : free.entrySet()) {
            if (left.signum() == 0) {
                break;
            }
            Long lineId = (Long) keyOf.get(e.getKey())[0];
            BigDecimal take = left.min(e.getValue());
            if (sortedLeft != null) {
                take = take.min(sortedLeft.getOrDefault(lineId, BigDecimal.ZERO));
                sortedLeft.merge(lineId, take.negate(), BigDecimal::add);
            }
            if (take.signum() <= 0) {
                continue;
            }
            Long lotId = (Long) keyOf.get(e.getKey())[1];
            addItem(p, product, lineId, lotId, take);
            for (int k = 0; k < take.intValue() && nextSerial < sx.size(); k++) {
                serials.pack(sx.get(nextSerial++), p.getId(), p.getPackageNo(), lineId, lotId);
            }
            left = left.subtract(take);
        }
        if (left.signum() > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.notSorted", product.getSku(), qty.subtract(left), qty));
        }
        return p;
    }

    /** Adds qty to the carton's item of this order line and lot (one item per line and lot). */
    private void addItem(ShippingPackage p, Product product, Long lineId, Long lotId, BigDecimal qty) {
        ShippingPackageItem item = items.findAll(Specs.<ShippingPackageItem>eq("packageId", p.getId())
                .and(Specs.eq("outboundOrderLineId", lineId))).stream()
                .filter(i -> Objects.equals(i.getLotId(), lotId)).findFirst().orElse(null);
        if (item == null) {
            item = new ShippingPackageItem();
            item.setPackageId(p.getId());
            item.setOutboundOrderLineId(lineId);
            item.setProductId(product.getId());
            item.setLotId(lotId);
            item.setQty(qty);
            items.save(item);
        } else {
            item.setQty(item.getQty().add(qty));
        }
    }

    public ShippingPackage removeItem(Long packageId, Long itemId) {
        ShippingPackage p = openPackage(packageId);
        orders.lock(p.getOutboundOrderId());
        ShippingPackageItem i = items.findById(itemId).filter(x -> x.getPackageId().equals(p.getId()))
                .orElseThrow(() -> ApiException.notFound("packageItem", itemId));
        items.delete(i);
        serials.unpack(p.getId(), p.getPackageNo(), i.getOutboundOrderLineId(), i.getLotId());
        return p;
    }

    /** Closes a carton (not empty; weight required by setting) and marks the order PACKED when all is packed. */
    public ShippingPackage close(Long packageId, BigDecimal weightKg) {
        ShippingPackage p = openPackage(packageId);
        OutboundOrder o = orders.lock(p.getOutboundOrderId());
        if (!items.exists(Specs.<ShippingPackageItem>eq("packageId", p.getId()))) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.emptyPackage", p.getPackageNo()));
        }
        if (weightKg == null && settings.flag(SettingsService.OUT_REQUIRE_PACKAGE_WEIGHT, o.getWarehouseId(), false)) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.weightRequired", p.getPackageNo()));
        }
        p.setWeightKg(weightKg);
        p.setPackedAt(Instant.now());
        p.setPackedBy(CurrentUser.require().id());
        packages.flush();
        updatePacked(o);
        return p;
    }

    /** Re-opens a closed carton that is not on a shipment yet, e.g. to fix its content; the order goes back to PICKED. */
    public ShippingPackage reopen(Long packageId) {
        ShippingPackage p = get(packageId);
        OutboundOrder o = orders.lock(p.getOutboundOrderId());
        if (p.getPackedAt() == null || p.getShipmentId() != null) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.packageOnShipment", p.getPackageNo()));
        }
        p.setPackedAt(null);
        p.setPackedBy(null);
        if (o.getStatus() == OutboundOrderStatus.PACKED) {
            o.setStatus(OutboundOrderStatus.PICKED);
        }
        return p;
    }

    /** Deletes an empty open carton (opened by mistake). */
    public void discard(Long packageId) {
        ShippingPackage p = openPackage(packageId);
        OutboundOrder o = orders.lock(p.getOutboundOrderId());
        if (items.exists(Specs.<ShippingPackageItem>eq("packageId", p.getId()))) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.packageNotEmpty", p.getPackageNo()));
        }
        packages.delete(p);
        packages.flush();
        updatePacked(o);
    }

    /** PICKED → PACKED when every picked unit is in a closed carton (and there is at least one carton). */
    void updatePacked(OutboundOrder o) {
        if (o.getStatus() != OutboundOrderStatus.PICKED) {
            return;
        }
        List<ShippingPackage> ps = packagesOf(o.getId());
        if (ps.isEmpty() || ps.stream().anyMatch(x -> x.getPackedAt() == null)) {
            return;
        }
        Map<Long, BigDecimal> packed = orders.packedByLine(o.getId());
        for (OutboundOrderLine l : orders.lines(o.getId())) {
            BigDecimal toPack = l.getPickedQty().subtract(l.getShippedQty());
            if (packed.getOrDefault(l.getId(), BigDecimal.ZERO).compareTo(toPack) != 0) {
                return;
            }
        }
        o.setStatus(OutboundOrderStatus.PACKED);
    }

    public List<ShippingPackage> packagesOf(Long orderId) {
        return packages.findAll(Specs.<ShippingPackage>eq("outboundOrderId", orderId), Sort.by("id"));
    }

    public List<ShippingPackageItem> itemsOfOrder(Long orderId) {
        List<Long> ids = packagesOf(orderId).stream().map(ShippingPackage::getId).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        return items.findAll((r, q, cb) -> r.get("packageId").in(ids), Sort.by("id"));
    }

    @Transactional(readOnly = true)
    public PackingView view(OutboundOrder o) {
        List<OutboundOrderLine> ls = orders.lines(o.getId());
        Map<Long, BigDecimal> packed = orders.packedByLine(o.getId());
        List<PackingLine> out = new ArrayList<>();
        boolean complete = !ls.isEmpty();
        Map<Long, List<String>> picked = serials.pickedOf(ls.stream().map(OutboundOrderLine::getId).toList());
        for (OutboundOrderLine l : ls) {
            Product p = products.findById(l.getProductId()).orElseThrow();
            BigDecimal pk = packed.getOrDefault(l.getId(), BigDecimal.ZERO);
            BigDecimal toPack = l.getPickedQty().subtract(pk).max(BigDecimal.ZERO);
            complete &= toPack.signum() == 0;
            out.add(new PackingLine(l.getId(), l.getLineNo(), p.getId(), p.getSku(), p.getName(),
                    uoms.findById(p.getBaseUomId()).map(u -> u.getCode()).orElse(null), orders.orderedBase(l),
                    l.getPickedQty(), pk, toPack, Boolean.TRUE.equals(p.getTrackSerial()), picked.getOrDefault(l.getId(), List.of())));
        }
        List<PackageView> pv = packagesOf(o.getId()).stream().map(this::packageView).toList();
        return new PackingView(o.getId(), o.getOrderNo(), o.getStatus(), o.getVersion(), orders.partnerName(o.getCustomerId()),
                orders.partnerName(o.getCarrierId()), o.getShipToName(), o.getShipToAddress(), complete, out, pv);
    }

    @Transactional(readOnly = true)
    public PackageView packageView(ShippingPackage p) {
        String orderNo = orders.get(p.getOutboundOrderId()).getOrderNo();
        String shipmentNo = p.getShipmentId() == null ? null : shipments.findById(p.getShipmentId()).map(s -> s.getShipmentNo()).orElse(null);
        String packedBy = p.getPackedBy() == null ? null
                : jdbc.queryForList("select full_name from users where id = ?", String.class, p.getPackedBy()).stream().findFirst().orElse(null);
        List<PackageItemView> iv = new ArrayList<>();
        Map<String, List<String>> sn = serials.ofPackage(p.getId());
        for (ShippingPackageItem i : items.findAll(Specs.<ShippingPackageItem>eq("packageId", p.getId()), Sort.by("id"))) {
            Product pr = products.findById(i.getProductId()).orElseThrow();
            String lotNo = i.getLotId() == null ? null : lots.findById(i.getLotId()).map(Lot::getLotNo).orElse(null);
            iv.add(new PackageItemView(i.getId(), i.getOutboundOrderLineId(), pr.getId(), pr.getSku(), pr.getName(), i.getLotId(),
                    lotNo, i.getQty(), sn.getOrDefault(i.getOutboundOrderLineId() + ":" + i.getLotId(), List.of())));
        }
        return new PackageView(p.getId(), p.getPackageNo(), p.getOutboundOrderId(), orderNo, p.getShipmentId(), shipmentNo,
                p.getPackedAt() != null, p.getWeightKg(), p.getPackedAt(), packedBy, iv);
    }

    private ShippingPackage openPackage(Long id) {
        ShippingPackage p = get(id);
        if (p.getPackedAt() != null) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.packageClosed", p.getPackageNo()));
        }
        return p;
    }
}

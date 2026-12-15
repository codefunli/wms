package com.wms.outbound.service;

import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.service.UomConversionService;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderLine;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.PickMethod;
import com.wms.outbound.domain.Wave;
import com.wms.outbound.domain.WaveStatus;
import com.wms.outbound.repository.OutboundOrderRepository;
import com.wms.outbound.web.OutboundDtos.PackScanRequest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sort to order after a batch pick (design doc 8.24): the goods of a BATCH wave arrive mixed at the packing area;
 * each scan tells the sorter which slot (order) the item goes to, most urgent order first. Packing an order of
 * such a wave is limited to what was sorted into its slot.
 */
@Service
@Transactional
public class SortService {

    public record Placement(Long orderId, String orderNo, Integer slot, Long lineId, Integer lineNo, BigDecimal qty,
                            BigDecimal lineSorted, BigDecimal linePicked, boolean orderSorted) {
    }

    public record SortResult(Long productId, String sku, String productName, BigDecimal qty, List<Placement> placements,
                             BigDecimal waveLeft) {
    }

    public record SlotView(Integer slot, Long orderId, String orderNo, OutboundOrderStatus status, BigDecimal ordered,
                           BigDecimal picked, BigDecimal sorted, boolean picking, boolean complete, Long ownerId, String ownerCode) {
    }

    public record SortView(Long waveId, String waveNo, WaveStatus status, PickMethod pickMethod, BigDecimal toSort,
                           List<SlotView> slots) {
    }

    private final WaveService waves;
    private final OutboundOrderRepository orderRepo;
    private final OutboundOrderService orders;
    private final UomConversionService conversion;
    private final Messages messages;
    private final com.wms.system.service.AuditService audit;
    private final com.wms.masterdata.service.OwnerService owners;

    public SortService(WaveService waves, OutboundOrderRepository orderRepo, OutboundOrderService orders,
                       UomConversionService conversion, Messages messages, com.wms.system.service.AuditService audit,
                       com.wms.masterdata.service.OwnerService owners) {
        this.audit = audit;
        this.owners = owners;
        this.waves = waves;
        this.orderRepo = orderRepo;
        this.orders = orders;
        this.conversion = conversion;
        this.messages = messages;
    }

    /**
     * One scan at the sort wall: the quantity (scanned unit, a case counts its factor) goes to the most urgent
     * order still waiting for that product; if it is more than that order needs, the rest spills to the next.
     * A code that several owners use is read as the product still waiting to be sorted in this wave; when the goods of
     * two owners wait (identical items), ownerId says whose item was scanned.
     */
    public SortResult sort(Long waveId, PackScanRequest req, Long ownerId) {
        Wave w = batchWave(waveId);
        java.util.Set<Long> waiting = new java.util.HashSet<>();
        for (OutboundOrder o : ordersOf(w)) {
            if (o.getStatus() == OutboundOrderStatus.PICKING || o.getStatus() == OutboundOrderStatus.PICKED) {
                orders.lines(o.getId()).stream().filter(l -> l.getPickedQty().compareTo(l.getSortedQty()) > 0)
                        .forEach(l -> waiting.add(l.getProductId()));
            }
        }
        java.util.function.Predicate<Product> inWave = waveOwners(w);
        UomConversionService.ScanMatch m = conversion.resolveScan(req.barcode().trim(),
                p -> (ownerId == null || ownerId.equals(p.getOwnerId())) && (waiting.isEmpty() ? inWave.test(p) : waiting.contains(p.getId())));
        Product product = m.scanned().product();
        BigDecimal units = req.qty() != null ? req.qty()
                : m.gs1() != null && m.gs1().count() != null ? BigDecimal.valueOf(m.gs1().count()) : BigDecimal.ONE;
        BigDecimal qty = conversion.toBase(units, m.scanned().factor());

        // Lock in id order (concurrent sorters and pickers), then serve by urgency
        List<OutboundOrder> os = new ArrayList<>();
        for (OutboundOrder o : ordersOf(w)) {
            if (o.getStatus() == OutboundOrderStatus.PICKING || o.getStatus() == OutboundOrderStatus.PICKED) {
                os.add(orders.lock(o.getId()));
            }
        }
        os.sort(Comparator.comparing(OutboundOrder::getPriority).thenComparing(o -> o.getSortSlot() == null ? Integer.MAX_VALUE : o.getSortSlot()));
        List<Object[]> need = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (OutboundOrder o : os) {
            for (OutboundOrderLine l : orders.lines(o.getId())) {
                BigDecimal n = l.getPickedQty().subtract(l.getSortedQty());
                if (l.getProductId().equals(product.getId()) && n.signum() > 0) {
                    need.add(new Object[] {o, l, n});
                    total = total.add(n);
                }
            }
        }
        if (total.signum() == 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.nothingToSort", product.getSku(), w.getWaveNo()));
        }
        if (total.compareTo(qty) < 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.overSort", product.getSku(), total, qty));
        }
        List<Placement> out = new ArrayList<>();
        BigDecimal left = qty;
        for (Object[] e : need) {
            if (left.signum() == 0) {
                break;
            }
            OutboundOrder o = (OutboundOrder) e[0];
            OutboundOrderLine l = (OutboundOrderLine) e[1];
            BigDecimal take = left.min((BigDecimal) e[2]);
            l.setSortedQty(l.getSortedQty().add(take));
            left = left.subtract(take);
            out.add(new Placement(o.getId(), o.getOrderNo(), o.getSortSlot(), l.getId(), l.getLineNo(), take, l.getSortedQty(),
                    l.getPickedQty(), sorted(o)));
        }
        return new SortResult(product.getId(), product.getSku(), product.getName(), qty, out, toSort(w));
    }

    /**
     * Takes goods back out of one slot (put in the wrong slot, or the sorter is not sure what is in it): the order's
     * sorted quantity drops, the goods are waiting to be sorted again and the next scan of them says where they go.
     * Only what is sorted and not packed yet can leave the slot; latest lines first.
     */
    public SortResult unsort(Long waveId, Long orderId, PackScanRequest req) {
        Wave w = batchWave(waveId);
        OutboundOrder o = orders.lock(orderId);
        // Goods in one order's slot are that order owner's
        UomConversionService.ScanMatch m = conversion.resolveScan(req.barcode().trim(),
                p -> java.util.Objects.equals(p.getOwnerId(), o.getOwnerId()));
        Product product = m.scanned().product();
        BigDecimal units = req.qty() != null ? req.qty()
                : m.gs1() != null && m.gs1().count() != null ? BigDecimal.valueOf(m.gs1().count()) : BigDecimal.ONE;
        BigDecimal qty = conversion.toBase(units, m.scanned().factor());
        if (!w.getId().equals(o.getWaveId())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.orderNotInWave", o.getOrderNo(), w.getWaveNo()));
        }
        if (o.getStatus() != OutboundOrderStatus.PICKING && o.getStatus() != OutboundOrderStatus.PICKED
                && o.getStatus() != OutboundOrderStatus.PACKED) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.slotNotOpen", o.getOrderNo(), o.getStatus()));
        }
        Map<Long, BigDecimal> free = sortedNotPacked(o);
        List<OutboundOrderLine> ls = new ArrayList<>(orders.lines(o.getId()).stream()
                .filter(l -> l.getProductId().equals(product.getId()) && free.get(l.getId()).signum() > 0).toList());
        ls.sort(Comparator.comparing(OutboundOrderLine::getLineNo).reversed());
        BigDecimal removable = ls.stream().map(l -> free.get(l.getId())).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (removable.compareTo(qty) < 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.overUnsort", product.getSku(), o.getSortSlot(), removable, qty));
        }
        List<Placement> out = new ArrayList<>();
        BigDecimal left = qty;
        for (OutboundOrderLine l : ls) {
            if (left.signum() == 0) {
                break;
            }
            BigDecimal take = left.min(free.get(l.getId()));
            l.setSortedQty(l.getSortedQty().subtract(take));
            left = left.subtract(take);
            out.add(new Placement(o.getId(), o.getOrderNo(), o.getSortSlot(), l.getId(), l.getLineNo(), take.negate(), l.getSortedQty(),
                    l.getPickedQty(), sorted(o)));
        }
        audit.log("SORT_REMOVE", "OUTBOUND_ORDER", o.getId(), null,
                Map.of("waveNo", w.getWaveNo(), "slot", String.valueOf(o.getSortSlot()), "sku", product.getSku(), "qty", qty));
        return new SortResult(product.getId(), product.getSku(), product.getName(), qty, out, toSort(w));
    }

    @Transactional(readOnly = true)
    public SortView view(Long waveId) {
        Wave w = waves.get(waveId);
        List<SlotView> slots = new ArrayList<>();
        for (OutboundOrder o : ordersOf(w)) {
            BigDecimal ordered = BigDecimal.ZERO;
            BigDecimal picked = BigDecimal.ZERO;
            BigDecimal sorted = BigDecimal.ZERO;
            for (OutboundOrderLine l : orders.lines(o.getId())) {
                ordered = ordered.add(orders.orderedBase(l));
                picked = picked.add(l.getPickedQty());
                sorted = sorted.add(l.getSortedQty());
            }
            slots.add(new SlotView(o.getSortSlot(), o.getId(), o.getOrderNo(), o.getStatus(), ordered, picked, sorted,
                    o.getStatus() == OutboundOrderStatus.ALLOCATED || o.getStatus() == OutboundOrderStatus.PICKING, sorted(o),
                    o.getOwnerId(), owners.code(o.getOwnerId())));
        }
        return new SortView(w.getId(), w.getWaveNo(), w.getStatus(), w.getPickMethod(), toSort(w), slots);
    }

    /** Whether packing this order needs its goods sorted first (its wave is a batch wave). */
    @Transactional(readOnly = true)
    public boolean needsSorting(OutboundOrder o) {
        return o.getWaveId() != null && waves.get(o.getWaveId()).getPickMethod() == PickMethod.BATCH;
    }

    /** Sorted per line minus what is packed already: the most packing may still take from each line. */
    public Map<Long, BigDecimal> sortedNotPacked(OutboundOrder o) {
        Map<Long, BigDecimal> packed = orders.packedByLine(o.getId());
        Map<Long, BigDecimal> out = new java.util.HashMap<>();
        for (OutboundOrderLine l : orders.lines(o.getId())) {
            out.put(l.getId(), l.getSortedQty().subtract(packed.getOrDefault(l.getId(), BigDecimal.ZERO)).max(BigDecimal.ZERO));
        }
        return out;
    }

    /** An order's slot is complete when picking is over and everything picked is in it. */
    private boolean sorted(OutboundOrder o) {
        if (o.getStatus() != OutboundOrderStatus.PICKED && o.getStatus() != OutboundOrderStatus.PACKED
                && o.getStatus() != OutboundOrderStatus.SHIPPED) {
            return false;
        }
        return orders.lines(o.getId()).stream().allMatch(l -> l.getSortedQty().compareTo(l.getPickedQty()) >= 0);
    }

    private BigDecimal toSort(Wave w) {
        BigDecimal left = BigDecimal.ZERO;
        for (OutboundOrder o : ordersOf(w)) {
            if (o.getStatus() == OutboundOrderStatus.PICKING || o.getStatus() == OutboundOrderStatus.PICKED) {
                for (OutboundOrderLine l : orders.lines(o.getId())) {
                    left = left.add(l.getPickedQty().subtract(l.getSortedQty()).max(BigDecimal.ZERO));
                }
            }
        }
        return left;
    }

    private List<OutboundOrder> ordersOf(Wave w) {
        return orderRepo.findAll(Specs.<OutboundOrder>eq("waveId", w.getId()), Sort.by("id"));
    }

    private Wave batchWave(Long waveId) {
        Wave w = waves.get(waveId);
        if (w.getPickMethod() != PickMethod.BATCH
                || (w.getStatus() != WaveStatus.RELEASED && w.getStatus() != WaveStatus.COMPLETED)) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.waveNotSortable", w.getWaveNo()));
        }
        return w;
    }

    /** A wave may mix owners: a code shared between owners is read as the product of an owner in the wave. */
    private java.util.function.Predicate<com.wms.masterdata.domain.Product> waveOwners(Wave w) {
        java.util.Set<Long> ids = orderRepo.findAll(com.wms.common.data.Specs.<OutboundOrder>eq("waveId", w.getId())).stream()
                .map(OutboundOrder::getOwnerId).collect(java.util.stream.Collectors.toSet());
        return p -> ids.contains(p.getOwnerId());
    }

}

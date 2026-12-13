package com.wms.outbound.service;

import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.service.InventoryService;
import com.wms.inventory.service.SerialService;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderLine;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.Reservation;
import com.wms.outbound.domain.ReservationStatus;
import com.wms.outbound.domain.ShippingPackage;
import com.wms.outbound.repository.ShippingPackageItemRepository;
import com.wms.outbound.repository.ShippingPackageRepository;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.service.TaskService;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cancelling an outbound order (design doc 8.9): reservations are released, open pick tasks cancelled, cartons
 * unpacked, and goods already brought to the packing area get a MOVE task back to storage.
 */
@Service
@Transactional
public class OutboundCancelService {

    private final ApplicationEventPublisher events;

    private final OutboundOrderService orders;
    private final AllocationService allocation;
    private final PackingService packing;
    private final WaveService waves;
    private final TaskService taskService;
    private final InventoryService inventory;
    private final ShippingPackageRepository packages;
    private final ShippingPackageItemRepository items;
    private final SerialService serials;

    public OutboundCancelService(OutboundOrderService orders, AllocationService allocation, PackingService packing,
                                 WaveService waves, TaskService taskService, InventoryService inventory,
                                 ShippingPackageRepository packages, ShippingPackageItemRepository items,
            ApplicationEventPublisher events, SerialService serials) {
        this.events = events;
        this.serials = serials;
        this.orders = orders;
        this.allocation = allocation;
        this.packing = packing;
        this.waves = waves;
        this.taskService = taskService;
        this.inventory = inventory;
        this.packages = packages;
        this.items = items;
    }

    /** Returns the MOVE tasks created to bring picked goods back to storage. */
    public List<WarehouseTask> cancel(Long orderId, Long version) {
        OutboundOrder o = orders.lockChecked(orderId, version, OutboundOrderStatus.DRAFT, OutboundOrderStatus.CONFIRMED,
                OutboundOrderStatus.ALLOCATED, OutboundOrderStatus.PICKING, OutboundOrderStatus.PICKED, OutboundOrderStatus.PACKED);
        List<WarehouseTask> moves = new java.util.ArrayList<>();
        if (o.getStatus() != OutboundOrderStatus.DRAFT && o.getStatus() != OutboundOrderStatus.CONFIRMED) {
            List<OutboundOrderLine> ls = orders.lines(o.getId());
            allocation.releaseActive(ls, allocation.reservations(ls, ReservationStatus.ACTIVE));

            // Picked goods stay at the packing location until someone puts them back: one task per product and lot
            Map<String, Object[]> back = new HashMap<>();
            Map<Long, OutboundOrderLine> byId = new HashMap<>();
            ls.forEach(l -> byId.put(l.getId(), l));
            for (Reservation r : allocation.reservations(ls, ReservationStatus.PICKED)) {
                inventory.release(r.getInventoryBalanceId(), r.getQty());
                r.setStatus(ReservationStatus.RELEASED);
                OutboundOrderLine l = byId.get(r.getOutboundOrderLineId());
                l.setAllocatedQty(l.getAllocatedQty().subtract(r.getQty()).max(BigDecimal.ZERO));
                Object[] acc = back.computeIfAbsent(r.getProductId() + ":" + r.getLotId() + ":" + r.getLocationId(),
                        k -> new Object[] {r.getProductId(), r.getLotId(), r.getLocationId(), BigDecimal.ZERO});
                acc[3] = ((BigDecimal) acc[3]).add(r.getQty());
            }
            for (Object[] b : back.values()) {
                WarehouseTask t = taskService.createPutaway(o.getWarehouseId(), (Long) b[0], (Long) b[1], StockStatus.AVAILABLE,
                        (Long) b[2], (BigDecimal) b[3], WaveService.REF_TYPE, o.getId());
                t.setTaskType(TaskType.MOVE);
                moves.add(t);
            }
            for (ShippingPackage p : packing.packagesOf(o.getId())) {
                items.deleteAll(items.findAll((r, q, cb) -> cb.equal(r.get("packageId"), p.getId())));
                serials.unpackAll(p.getId(), p.getPackageNo());
                packages.delete(p);
            }
            serials.releasePicked(ls.stream().map(OutboundOrderLine::getId).toList(), o.getId(), o.getOrderNo());
            // Pallets picked whole stay at the packing location, free again (design doc 8.26)
            packing.releasePallets(o.getId());
        }
        o.setStatus(OutboundOrderStatus.CANCELLED);
        events.publishEvent(new OutboundOrderEvent(o.getId(), OutboundOrderEvent.Kind.CANCELLED));
        waves.completeIfDone(o.getWaveId());
        return moves;
    }
}

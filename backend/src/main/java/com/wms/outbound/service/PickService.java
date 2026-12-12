package com.wms.outbound.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.service.DocRef;
import com.wms.inventory.service.InventoryService;
import com.wms.inventory.service.StockKey;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.Lot;
import com.wms.masterdata.domain.LotStatus;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.LotRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.service.UomConversionService;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderLine;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.Reservation;
import com.wms.outbound.domain.ReservationStatus;
import com.wms.outbound.repository.OutboundOrderLineRepository;
import com.wms.outbound.repository.ReservationRepository;
import com.wms.outbound.web.OutboundDtos.ShortRequest;
import com.wms.outbound.web.OutboundDtos.ShortResult;
import com.wms.system.service.SettingsService;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.domain.WarehouseTaskStatus;
import com.wms.task.repository.WarehouseTaskRepository;
import com.wms.task.service.TaskConfirmHandler;
import com.wms.task.service.TaskService;
import com.wms.task.web.TaskDtos.ConfirmRequest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Picking (design doc 8.7). A PICK confirmation moves reserved stock from the bin to the packing location
 * together with its reservation, so the goods stay promised to the order until they are shipped.
 */
@Service
@Transactional
public class PickService implements TaskConfirmHandler {

    private final OutboundOrderService orders;
    private final OutboundOrderLineRepository lines;
    private final ReservationRepository reservations;
    private final AllocationService allocation;
    private final WaveService waves;
    private final TaskService taskService;
    private final WarehouseTaskRepository tasks;
    private final InventoryService inventory;
    private final LocationRepository locations;
    private final LotRepository lots;
    private final ProductRepository products;
    private final UomConversionService conversion;
    private final SettingsService settings;
    private final JdbcTemplate jdbc;
    private final Messages messages;
    private final jakarta.persistence.EntityManager em;

    private final com.wms.inventory.service.CycleCountService counts;

    public PickService(jakarta.persistence.EntityManager em, OutboundOrderService orders, OutboundOrderLineRepository lines, ReservationRepository reservations,
                       AllocationService allocation, WaveService waves, TaskService taskService, WarehouseTaskRepository tasks,
                       InventoryService inventory, LocationRepository locations, LotRepository lots, ProductRepository products,
                       UomConversionService conversion, SettingsService settings, JdbcTemplate jdbc, Messages messages,
                       com.wms.inventory.service.CycleCountService counts) {
        this.counts = counts;
        this.orders = orders;
        this.lines = lines;
        this.reservations = reservations;
        this.allocation = allocation;
        this.waves = waves;
        this.taskService = taskService;
        this.tasks = tasks;
        this.inventory = inventory;
        this.locations = locations;
        this.lots = lots;
        this.products = products;
        this.conversion = conversion;
        this.settings = settings;
        this.jdbc = jdbc;
        this.messages = messages;
        this.em = em;
    }

    @Override
    public boolean supports(TaskType type) {
        return type == TaskType.PICK;
    }

    /**
     * Checks, in this order: the scanned bin is the task's source (WRONG_LOCATION), the scanned barcode is the
     * task's product (WRONG_PRODUCT), the lot is the reserved one or an allowed substitute (WRONG_LOT), and the
     * quantity does not exceed what is left on the task.
     */
    @Override
    public WarehouseTask confirm(WarehouseTask t, ConfirmRequest req) {
        OutboundOrder o = orders.lock(t.getRefId());
        Reservation r = reservations.findById(t.getReservationId()).orElseThrow();
        Location from = locations.findById(t.getFromLocationId()).orElseThrow();
        String code = req.scannedLocation().trim().toUpperCase();
        if (!code.equals(from.getCode())) {
            throw new ApiException(ErrorCode.WRONG_LOCATION, code, from.getCode());
        }
        String lotNo = Specs.trimToNull(req.lotNo());
        if (Specs.trimToNull(req.scannedBarcode()) != null) {
            UomConversionService.ScanMatch m = conversion.resolveScan(req.scannedBarcode().trim());
            if (!m.scanned().product().getId().equals(t.getProductId())) {
                throw new ApiException(ErrorCode.WRONG_PRODUCT, m.scanned().product().getSku(), t.getTaskNo());
            }
            if (lotNo == null && m.gs1() != null) {
                lotNo = m.gs1().lot();
            }
        }
        if (t.getLotId() != null && lotNo != null) {
            Lot reserved = lots.findById(t.getLotId()).orElseThrow();
            if (!reserved.getLotNo().equalsIgnoreCase(lotNo)) {
                substitute(o, t, r, reserved, lotNo);
            }
        }
        BigDecimal remaining = t.getQty().subtract(t.getDoneQty());
        if (req.qty().compareTo(remaining) > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskQtyExceeded", remaining, req.qty()));
        }
        pick(o, t, r, req.qty());
        return t;
    }

    /**
     * The bin holds less than the task asks for (design doc 8.7): what was found is picked, the rest is released,
     * the stock still on the books for it is put on HOLD for a count, and the line is re-allocated from other bins.
     */
    public ShortResult reportShort(Long taskId, ShortRequest req) {
        WarehouseTask t = taskService.openForAction(taskId, req.version());
        if (t.getTaskType() != TaskType.PICK) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskStatus", t.getTaskNo(), t.getTaskType()));
        }
        OutboundOrder o = orders.lock(t.getRefId());
        Reservation r = reservations.findById(t.getReservationId()).orElseThrow();
        BigDecimal remaining = t.getQty().subtract(t.getDoneQty());
        BigDecimal found = req.pickedQty();
        if (found.compareTo(remaining) > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskQtyExceeded", remaining, found));
        }
        if (found.signum() > 0) {
            pick(o, t, r, found);
        }
        BigDecimal missing = remaining.subtract(found);
        if (missing.signum() == 0) {
            return new ShortResult(t.getId(), found, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, List.of());
        }
        OutboundOrderLine line = lines.findById(r.getOutboundOrderLineId()).orElseThrow();
        inventory.release(r.getInventoryBalanceId(), missing);
        r.setStatus(ReservationStatus.RELEASED);
        line.setAllocatedQty(line.getAllocatedQty().subtract(missing).max(BigDecimal.ZERO));

        // Whatever the books still show as free at this bin is suspect until counted
        StockKey key = new StockKey(t.getWarehouseId(), t.getFromLocationId(), t.getProductId(), t.getLotId(), StockStatus.AVAILABLE);
        em.flush(); // balance changes made through JPA must be visible to the SQL below
        BigDecimal free = jdbc.queryForObject("select qty_on_hand - qty_reserved from inventory_balances where id = ?",
                BigDecimal.class, r.getInventoryBalanceId());
        BigDecimal held = missing.min(free == null ? BigDecimal.ZERO : free);
        if (held.signum() > 0) {
            inventory.move(key, key.withStatus(StockStatus.HOLD), held, false, TxnType.STATUS_CHANGE,
                    new DocRef("TASK", t.getId(), null, "SHORT_PICK"));
        }
        if (settings.flag(SettingsService.COUNT_SPOT_ON_SHORT_PICK, t.getWarehouseId(), true)) {
            // Spot count of the bin settles the held stock: lost goods become an adjustment, found goods go back to AVAILABLE
            Location bin = locations.findById(t.getFromLocationId()).orElseThrow();
            counts.spotAfterShortPick(t.getWarehouseId(), bin.getId(), t.getProductId(),
                    messages.get("state.spotCountNote", t.getTaskNo(), bin.getCode()));
        }
        if (t.getStatus() != WarehouseTaskStatus.DONE) {
            taskService.finish(t);
        }

        List<Long> newTasks = new ArrayList<>();
        BigDecimal again = BigDecimal.ZERO;
        for (Reservation n : allocation.allocateLine(o, line, missing, null)) {
            newTasks.add(waves.createPickTask(o, n, t.getToLocationId()).getId());
            again = again.add(n.getQty());
        }
        BigDecimal shortQty = missing.subtract(again);
        line.setShortQty(line.getShortQty().add(shortQty));
        afterPick(o);
        return new ShortResult(t.getId(), found, missing, held, again, shortQty, newTasks);
    }

    /** Moves qty from the bin to the packing location; the reservation follows the goods (split on partial picks). */
    private void pick(OutboundOrder o, WarehouseTask t, Reservation r, BigDecimal qty) {
        StockKey from = new StockKey(t.getWarehouseId(), t.getFromLocationId(), t.getProductId(), t.getLotId(), StockStatus.AVAILABLE);
        StockKey to = from.withLocation(t.getToLocationId());
        inventory.move(from, to, qty, true, TxnType.PICK, new DocRef(WaveService.REF_TYPE, o.getId(), r.getOutboundOrderLineId(), null));
        Long packRow = jdbc.queryForObject("""
                select id from inventory_balances where location_id = ? and product_id = ?
                  and lot_id is not distinct from ? and status = 'AVAILABLE'""", Long.class,
                to.locationId(), to.productId(), to.lotId());
        if (qty.compareTo(r.getQty()) == 0) {
            r.setInventoryBalanceId(packRow);
            r.setLocationId(to.locationId());
            r.setStatus(ReservationStatus.PICKED);
        } else {
            r.setQty(r.getQty().subtract(qty));
            Reservation p = new Reservation();
            p.setOutboundOrderLineId(r.getOutboundOrderLineId());
            p.setInventoryBalanceId(packRow);
            p.setProductId(r.getProductId());
            p.setLocationId(to.locationId());
            p.setLotId(r.getLotId());
            p.setQty(qty);
            p.setStatus(ReservationStatus.PICKED);
            reservations.save(p);
        }
        OutboundOrderLine line = lines.findById(r.getOutboundOrderLineId()).orElseThrow();
        line.setPickedQty(line.getPickedQty().add(qty));
        taskService.markDone(t, qty, null);
        afterPick(o);
    }

    /**
     * Picking another lot of the same bin (design doc 8.7): allowed by setting, before anything of the task was
     * picked, for an active lot expiring no later than the reserved one with enough free stock. Audited.
     */
    private void substitute(OutboundOrder o, WarehouseTask t, Reservation r, Lot reserved, String lotNo) {
        boolean allowed = settings.flag(SettingsService.OUT_ALLOW_LOT_SUBSTITUTION, o.getWarehouseId(), true);
        Lot other = lots.findOne(Specs.<Lot>eq("productId", t.getProductId()).and(Specs.eq("lotNo", lotNo.toUpperCase())))
                .or(() -> lots.findOne(Specs.<Lot>eq("productId", t.getProductId()).and(Specs.eq("lotNo", lotNo))))
                .orElse(null);
        boolean expiryOk = other != null && (reserved.getExpiryDate() == null
                || (other.getExpiryDate() != null && !other.getExpiryDate().isAfter(reserved.getExpiryDate())));
        if (!allowed || t.getDoneQty().signum() > 0 || other == null || other.getStatus() != LotStatus.ACTIVE || !expiryOk) {
            throw new ApiException(ErrorCode.WRONG_LOT, lotNo, reserved.getLotNo());
        }
        StockKey key = new StockKey(t.getWarehouseId(), t.getFromLocationId(), t.getProductId(), other.getId(), StockStatus.AVAILABLE);
        List<Long> row = jdbc.queryForList("""
                select id from inventory_balances where location_id = ? and product_id = ? and lot_id = ? and status = 'AVAILABLE'
                  and qty_on_hand - qty_reserved >= ?""", Long.class, key.locationId(), key.productId(), key.lotId(), r.getQty());
        if (row.isEmpty()) {
            throw new ApiException(ErrorCode.WRONG_LOT, lotNo, reserved.getLotNo());
        }
        inventory.release(r.getInventoryBalanceId(), r.getQty());
        inventory.reserve(row.get(0), r.getQty());
        r.setInventoryBalanceId(row.get(0));
        r.setLotId(other.getId());
        t.setLotId(other.getId());
        jdbc.update("""
                insert into audit_logs (user_id, action, entity_type, entity_id, old_value, new_value, created_by)
                values (?, 'LOT_SUBSTITUTION', 'TASK', ?, ?::jsonb, ?::jsonb, ?)""",
                CurrentUser.require().id(), t.getId(), "{\"lotNo\":\"" + reserved.getLotNo().replace("\"", "") + "\"}",
                "{\"lotNo\":\"" + other.getLotNo().replace("\"", "") + "\"}", CurrentUser.require().id());
    }

    /** PICKING → PICKED once no pick task of the order is open any more; then maybe the wave is complete too. */
    void afterPick(OutboundOrder o) {
        if (o.getStatus() != OutboundOrderStatus.PICKING) {
            return;
        }
        boolean open = tasks.exists(Specs.<WarehouseTask>eq("refType", WaveService.REF_TYPE).and(Specs.eq("refId", o.getId()))
                .and(Specs.eq("taskType", TaskType.PICK))
                .and((r, q, cb) -> r.get("status").in(WarehouseTaskStatus.PENDING, WarehouseTaskStatus.ASSIGNED,
                        WarehouseTaskStatus.IN_PROGRESS)));
        if (!open) {
            o.setStatus(OutboundOrderStatus.PICKED);
            waves.completeIfDone(o.getWaveId());
        }
    }

}

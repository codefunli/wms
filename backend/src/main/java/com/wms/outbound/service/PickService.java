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
import com.wms.inventory.service.LpnService;
import com.wms.inventory.service.SerialService;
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
import com.wms.outbound.web.OutboundDtos.LpnPickRequest;
import com.wms.outbound.web.OutboundDtos.LpnPickResult;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    private final SerialService serials;
    private final LpnService lpns;

    public PickService(jakarta.persistence.EntityManager em, OutboundOrderService orders, OutboundOrderLineRepository lines, ReservationRepository reservations,
                       AllocationService allocation, WaveService waves, TaskService taskService, WarehouseTaskRepository tasks,
                       InventoryService inventory, LocationRepository locations, LotRepository lots, ProductRepository products,
                       UomConversionService conversion, SettingsService settings, JdbcTemplate jdbc, Messages messages,
                       com.wms.inventory.service.CycleCountService counts, SerialService serials,
                       LpnService lpns) {
        this.lpns = lpns;
        this.counts = counts;
        this.serials = serials;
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
        if (WaveService.BATCH_REF_TYPE.equals(t.getRefType())) {
            return confirmBatch(t, req);
        }
        OutboundOrder o = orders.lock(t.getRefId());
        Reservation r = reservations.findById(t.getReservationId()).orElseThrow();
        Location from = locations.findById(t.getFromLocationId()).orElseThrow();
        String code = req.scannedLocation().trim().toUpperCase();
        if (!code.equals(from.getCode())) {
            throw new ApiException(ErrorCode.WRONG_LOCATION, code, from.getCode());
        }
        String lotNo = Specs.trimToNull(req.lotNo());
        if (Specs.trimToNull(req.scannedBarcode()) != null) {
            UomConversionService.ScanMatch m = conversion.resolveScan(req.scannedBarcode().trim(), p -> p.getId().equals(t.getProductId()));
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
        pick(o, t, r, req.qty(), serialsFor(t, req.serials(), req.qty()));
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
        if (WaveService.BATCH_REF_TYPE.equals(t.getRefType())) {
            return shortBatch(t, req.pickedQty(), req.serials());
        }
        return shortOne(t, req.pickedQty(), req.serials());
    }

    private ShortResult shortOne(WarehouseTask t, BigDecimal found, List<String> scanned) {
        OutboundOrder o = orders.lock(t.getRefId());
        Reservation r = reservations.findById(t.getReservationId()).orElseThrow();
        BigDecimal remaining = t.getQty().subtract(t.getDoneQty());
        if (found.compareTo(remaining) > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskQtyExceeded", remaining, found));
        }
        if (found.signum() > 0) {
            pick(o, t, r, found, serialsFor(t, scanned, found));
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

    // ---------- whole pallets (design doc 8.26)

    /**
     * Picks a whole pallet instead of scanning goods: the pallet is at the task's bin, and the order's open pick tasks
     * at that bin (this one first, others not claimed by someone else) cover every product and lot on it. Each task
     * is picked for its share, the pallet goes to the packing location with the goods and is kept for the order, to
     * be packed and shipped as one package. A pallet holding more than the order needs is split first (LPN transfer);
     * batch picks and serial-tracked goods are picked unit by unit.
     */
    public LpnPickResult pickLpn(Long taskId, LpnPickRequest req) {
        WarehouseTask t = taskService.openForAction(taskId, req.version());
        if (t.getTaskType() != TaskType.PICK) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskStatus", t.getTaskNo(), t.getTaskType()));
        }
        if (WaveService.BATCH_REF_TYPE.equals(t.getRefType())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnPickBatch", t.getTaskNo()));
        }
        OutboundOrder o = orders.lock(t.getRefId());
        Location from = locations.findById(t.getFromLocationId()).orElseThrow();
        String code = req.scannedLocation().trim().toUpperCase();
        if (!code.equals(from.getCode())) {
            throw new ApiException(ErrorCode.WRONG_LOCATION, code, from.getCode());
        }
        LpnService.LpnView pallet = lpns.forPick(t.getWarehouseId(), req.lpnCode(), from.getId());
        Long me = CurrentUser.require().id();
        List<WarehouseTask> open = new ArrayList<>(tasks.findAll(Specs.<WarehouseTask>eq("refType", WaveService.REF_TYPE)
                        .and(Specs.eq("refId", o.getId())).and(Specs.eq("taskType", TaskType.PICK))
                        .and(Specs.eq("fromLocationId", from.getId()))
                        .and((r, q, cb) -> r.get("status").in(WarehouseTaskStatus.PENDING, WarehouseTaskStatus.ASSIGNED,
                                WarehouseTaskStatus.IN_PROGRESS)),
                org.springframework.data.domain.Sort.by("id")).stream()
                .filter(x -> x.getParentTaskId() == null && (x.getAssignedTo() == null || x.getAssignedTo().equals(me)))
                .toList());
        open.sort(java.util.Comparator.comparing((WarehouseTask x) -> !x.getId().equals(t.getId())));
        for (LpnService.ContentView c : pallet.contents()) {
            Product p = products.findById(c.productId()).orElseThrow();
            if (Boolean.TRUE.equals(p.getTrackSerial())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnPickSerial", pallet.lpnNo(), p.getSku()));
            }
            BigDecimal need = open.stream().filter(x -> covers(x, c)).map(x -> x.getQty().subtract(x.getDoneQty()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (need.compareTo(c.qty()) < 0) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnPickTooMuch", pallet.lpnNo(), p.getSku(),
                        c.lotNo() == null ? "—" : c.lotNo(), c.qty().stripTrailingZeros().toPlainString(),
                        need.stripTrailingZeros().toPlainString(), o.getOrderNo()));
            }
        }
        lpns.pickedFor(pallet.id(), t.getToLocationId(), o.getId());
        List<Long> touched = new ArrayList<>();
        for (LpnService.ContentView c : pallet.contents()) {
            BigDecimal left = c.qty();
            for (WarehouseTask x : open) {
                if (left.signum() == 0) {
                    break;
                }
                BigDecimal take = left.min(x.getQty().subtract(x.getDoneQty()));
                if (!covers(x, c) || take.signum() <= 0) {
                    continue;
                }
                pick(o, x, reservations.findById(x.getReservationId()).orElseThrow(), take, List.of());
                if (!touched.contains(x.getId())) {
                    touched.add(x.getId());
                }
                left = left.subtract(take);
            }
        }
        return new LpnPickResult(pallet.id(), pallet.lpnNo(), pallet.totalQty(), touched);
    }

    private static boolean covers(WarehouseTask x, LpnService.ContentView c) {
        return x.getProductId().equals(c.productId()) && java.util.Objects.equals(x.getLotId(), c.lotId());
    }

    // ---------- batch picks (design doc 8.24)

    /**
     * A batch pick is confirmed like one task: same bin, product and lot checks (no lot substitution, the lot is
     * shared by several orders). The quantity is shared out over the orders, most urgent first, each through its
     * own child task, so every order gets exactly what is moved for it.
     */
    private WarehouseTask confirmBatch(WarehouseTask t, ConfirmRequest req) {
        Location from = locations.findById(t.getFromLocationId()).orElseThrow();
        String code = req.scannedLocation().trim().toUpperCase();
        if (!code.equals(from.getCode())) {
            throw new ApiException(ErrorCode.WRONG_LOCATION, code, from.getCode());
        }
        String lotNo = Specs.trimToNull(req.lotNo());
        if (Specs.trimToNull(req.scannedBarcode()) != null) {
            UomConversionService.ScanMatch m = conversion.resolveScan(req.scannedBarcode().trim(), p -> p.getId().equals(t.getProductId()));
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
                throw new ApiException(ErrorCode.WRONG_LOT, lotNo, reserved.getLotNo());
            }
        }
        BigDecimal remaining = t.getQty().subtract(t.getDoneQty());
        if (req.qty().compareTo(remaining) > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskQtyExceeded", remaining, req.qty()));
        }
        pickBatch(t, req.qty(), serialsFor(t, req.serials(), req.qty()));
        return t;
    }

    /**
     * Shares qty out over the open children, most urgent order first; the parent counts it as done. Serials scanned
     * go to the children in scan order (sorting may swap them between orders; packing settles that, design doc 8.25).
     */
    private void pickBatch(WarehouseTask parent, BigDecimal qty, List<SerialService.Serial> sx) {
        int used = 0;
        List<WarehouseTask> open = openChildren(parent);
        Map<Long, OutboundOrder> locked = locked(open);
        BigDecimal left = qty;
        for (WarehouseTask c : open) {
            if (left.signum() == 0) {
                break;
            }
            BigDecimal take = left.min(c.getQty().subtract(c.getDoneQty()));
            if (take.signum() > 0) {
                int n = sx.isEmpty() ? 0 : take.intValue();
                pick(locked.get(c.getRefId()), c, reservations.findById(c.getReservationId()).orElseThrow(), take,
                        sx.subList(used, used + n));
                used += n;
                left = left.subtract(take);
            }
        }
        taskService.markDone(parent, qty, null);
    }

    /**
     * Short on a batch pick: what was found goes to the most urgent orders; each order still missing goods gets
     * the normal short handling (release, hold for a count, re-allocate elsewhere). Totals are summed.
     */
    private ShortResult shortBatch(WarehouseTask parent, BigDecimal found, List<String> scanned) {
        BigDecimal remaining = parent.getQty().subtract(parent.getDoneQty());
        if (found.compareTo(remaining) > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskQtyExceeded", remaining, found));
        }
        if (found.signum() > 0) {
            pickBatch(parent, found, serialsFor(parent, scanned, found));
        }
        BigDecimal missing = BigDecimal.ZERO;
        BigDecimal held = BigDecimal.ZERO;
        BigDecimal again = BigDecimal.ZERO;
        BigDecimal shortQty = BigDecimal.ZERO;
        List<Long> newTasks = new ArrayList<>();
        for (WarehouseTask c : openChildren(parent)) {
            ShortResult r = shortOne(c, BigDecimal.ZERO, List.of());
            missing = missing.add(r.missingQty());
            held = held.add(r.heldQty());
            again = again.add(r.reallocatedQty());
            shortQty = shortQty.add(r.shortQty());
            newTasks.addAll(r.newTaskIds());
        }
        if (parent.getStatus() != WarehouseTaskStatus.DONE) {
            taskService.finish(parent);
        }
        return new ShortResult(parent.getId(), found, missing, held, again, shortQty, newTasks);
    }

    private List<WarehouseTask> openChildren(WarehouseTask parent) {
        return taskService.children(parent.getId()).stream()
                .filter(c -> c.getStatus() == WarehouseTaskStatus.PENDING || c.getStatus() == WarehouseTaskStatus.ASSIGNED
                        || c.getStatus() == WarehouseTaskStatus.IN_PROGRESS)
                .toList();
    }

    /** Locks the orders of a batch in id order, so two batch picks sharing orders cannot deadlock. */
    private Map<Long, OutboundOrder> locked(List<WarehouseTask> children) {
        Map<Long, OutboundOrder> out = new HashMap<>();
        children.stream().map(WarehouseTask::getRefId).distinct().sorted().forEach(id -> out.put(id, orders.lock(id)));
        return out;
    }

    /**
     * Serials scanned for qty units of the task's product, checked (design doc 8.25); none when the product is not
     * serial-tracked or the warehouse does not capture serials at picking (outbound.serialAtPick).
     */
    private List<SerialService.Serial> serialsFor(WarehouseTask t, List<String> scanned, BigDecimal qty) {
        Product p = products.findById(t.getProductId()).orElseThrow();
        if (!Boolean.TRUE.equals(p.getTrackSerial()) || qty.signum() == 0
                || !settings.flag(SettingsService.OUT_SERIAL_AT_PICK, t.getWarehouseId(), true)) {
            return List.of();
        }
        return serials.forPicking(p, t.getWarehouseId(), t.getLotId(), SerialService.parse(p, scanned, qty));
    }

    /**
     * Moves qty from the bin to the packing location; the reservation follows the goods (split on partial picks).
     * Scanned serials become PICKED on the order line.
     */
    private void pick(OutboundOrder o, WarehouseTask t, Reservation r, BigDecimal qty, List<SerialService.Serial> sx) {
        for (SerialService.Serial x : sx) {
            serials.pick(x, t.getWarehouseId(), r.getOutboundOrderLineId(), t.getLotId(), t.getId(), t.getTaskNo());
        }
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
        boolean allowed = settings.flag(SettingsService.OUT_ALLOW_LOT_SUBSTITUTION, o.getWarehouseId(), o.getOwnerId(), true);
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

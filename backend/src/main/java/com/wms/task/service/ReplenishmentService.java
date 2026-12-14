package com.wms.task.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.data.Specs;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.repository.InventoryBalanceLocks;
import com.wms.inventory.service.DocRef;
import com.wms.inventory.service.InventoryService;
import com.wms.inventory.service.StockKey;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.Lot;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.LotRepository;
import com.wms.masterdata.service.UomConversionService;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.system.service.SettingsService;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.domain.WarehouseTaskStatus;
import com.wms.task.repository.WarehouseTaskRepository;
import com.wms.task.web.TaskDtos.ConfirmRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Replenishment of pick faces (TSK-04, design doc 8.11). A pick face whose available stock plus stock already on
 * its way falls below its minimum gets REPLENISH tasks from storage, up to its maximum. The source stock is
 * reserved when the task is created, so outbound allocation cannot take it meanwhile; confirming moves it to the
 * face, cancelling releases it.
 */
@Service
public class ReplenishmentService implements TaskConfirmHandler {

    private static final Logger log = LoggerFactory.getLogger(ReplenishmentService.class);
    public static final String REF_TYPE = "PICK_FACE";

    public record Created(Long taskId, String taskNo, Long productId, String sku, Long fromLocationId, String fromCode,
                          Long toLocationId, String toCode, Long lotId, BigDecimal qty, int priority) {
    }

    /** Pick faces that need stock but found none in storage are reported so the manager can act. */
    public record Shortfall(Long productId, String sku, String toCode, BigDecimal needed) {
    }

    public record Result(int checked, List<Created> created, List<Shortfall> shortfalls) {
    }

    private record Face(long id, long productId, String sku, long locationId, String code, BigDecimal min, BigDecimal max,
                        BigDecimal available, BigDecimal inbound, BigDecimal caseFactor) {
    }

    private record Source(long balanceId, long locationId, String code, Long lotId, BigDecimal available) {
    }

    private final JdbcTemplate jdbc;
    private final WarehouseTaskRepository tasks;
    private final TaskService taskService;
    private final InventoryService inventory;
    private final InventoryBalanceLocks locks;
    private final LocationRepository locations;
    private final LotRepository lots;
    private final UomConversionService conversion;
    private final DocumentNumberService numbers;
    private final SettingsService settings;
    private final Messages messages;
    private final TransactionTemplate tx;
    private final Map<Long, Instant> lastRun = new ConcurrentHashMap<>();

    public ReplenishmentService(JdbcTemplate jdbc, WarehouseTaskRepository tasks, TaskService taskService,
                                InventoryService inventory, InventoryBalanceLocks locks, LocationRepository locations,
                                LotRepository lots, UomConversionService conversion, DocumentNumberService numbers,
                                SettingsService settings, Messages messages,
                                org.springframework.transaction.PlatformTransactionManager txManager) {
        this.tx = new TransactionTemplate(txManager);
        this.jdbc = jdbc;
        this.tasks = tasks;
        this.taskService = taskService;
        this.inventory = inventory;
        this.locks = locks;
        this.locations = locations;
        this.lots = lots;
        this.conversion = conversion;
        this.numbers = numbers;
        this.settings = settings;
        this.messages = messages;
    }

    // ---------- triggers

    /** Every minute, runs each warehouse whose replenish.intervalMinutes has elapsed (0 switches the job off). */
    @Scheduled(fixedDelayString = "${wms.replenish.check-ms:60000}", initialDelayString = "${wms.replenish.check-ms:60000}")
    public void scheduled() {
        Instant now = Instant.now();
        for (Long wh : jdbc.queryForList("select id from warehouses where is_active", Long.class)) {
            int minutes = settings.number(SettingsService.REPLENISH_INTERVAL_MINUTES, wh, new BigDecimal("30")).intValue();
            Instant last = lastRun.get(wh);
            if (minutes <= 0 || (last != null && last.plusSeconds(minutes * 60L).isAfter(now))) {
                continue;
            }
            lastRun.put(wh, now);
            try {
                Result r = tx.execute(status -> generateAt(wh, null));
                if (!r.created().isEmpty() || !r.shortfalls().isEmpty()) {
                    log.info("Replenishment for warehouse {}: {} tasks, {} pick faces short of storage stock",
                            wh, r.created().size(), r.shortfalls().size());
                }
            } catch (RuntimeException e) {
                log.error("Replenishment failed for warehouse {}", wh, e);
            }
        }
    }

    /** After a wave or order release: the allocations behind it drew pick faces down. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onDemand(ReplenishmentDemandEvent e) {
        try {
            generate(e.warehouseId(), null);
        } catch (RuntimeException ex) {
            // Never fail the user's action for this: the periodic job will try again
            log.error("Replenishment after release failed for warehouse {}", e.warehouseId(), ex);
        }
    }

    /** After a pick from a pick face: check that face only. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onTaskDone(TaskDoneEvent e) {
        if (e.taskType() != TaskType.PICK) {
            return;
        }
        try {
            WarehouseTask t = tasks.findById(e.taskId()).orElse(null);
            if (t != null && t.getFromLocationId() != null) {
                generateAt(t.getWarehouseId(), t.getFromLocationId());
            }
        } catch (RuntimeException ex) {
            log.error("Replenishment after pick {} failed", e.taskId(), ex);
        }
    }

    // ---------- overview

    /** Pick face levels for the manager screen: below minimum first, then by product. */
    public record FaceStatus(Long pickFaceId, Long productId, String sku, Long locationId, String locationCode,
                             BigDecimal minQty, BigDecimal maxQty, BigDecimal available, BigDecimal inbound, boolean belowMin) {
    }

    @Transactional(readOnly = true)
    public List<FaceStatus> status(Long warehouseId) {
        CurrentUser.requireWarehouse(warehouseId);
        return faces(warehouseId, null).stream()
                .map(f -> new FaceStatus(f.id(), f.productId(), f.sku(), f.locationId(), f.code(), f.min(), f.max(), f.available(),
                        f.inbound(), f.available().add(f.inbound()).compareTo(f.min()) < 0))
                .sorted(java.util.Comparator.comparing((FaceStatus x) -> !x.belowMin()).thenComparing(FaceStatus::sku))
                .toList();
    }

    // ---------- generation

    @Transactional
    public Result generate(Long warehouseId, Long locationId) {
        if (CurrentUser.getOrNull() != null) {
            CurrentUser.requireWarehouse(warehouseId);
        }
        return generateAt(warehouseId, locationId);
    }

    private Result generateAt(Long warehouseId, Long locationId) {
        // One run per warehouse at a time, so the job and an event cannot both fill the same face
        jdbc.queryForList("select pg_advisory_xact_lock(4711, ?::int)", warehouseId);
        boolean roundToCase = settings.flag(SettingsService.REPLENISH_ROUND_TO_CASE, warehouseId, true);
        List<Face> faces = faces(warehouseId, locationId);
        List<Created> created = new ArrayList<>();
        List<Shortfall> shortfalls = new ArrayList<>();
        for (Face f : faces) {
            BigDecimal level = f.available().add(f.inbound());
            if (level.compareTo(f.min()) >= 0) {
                continue;
            }
            BigDecimal need = f.max().subtract(level);
            if (need.signum() <= 0) {
                continue;
            }
            // Whole cases when the room allows it, so the worker does not break cases; never above the maximum
            if (roundToCase && f.caseFactor() != null && need.compareTo(f.caseFactor()) >= 0) {
                need = need.divide(f.caseFactor(), 0, RoundingMode.DOWN).multiply(f.caseFactor());
            }
            // An empty face is urgent: the next pick from it will fail
            int priority = f.available().signum() <= 0 ? 2 : 4;
            BigDecimal left = need;
            for (Source s : sources(warehouseId, f)) {
                if (left.signum() <= 0) {
                    break;
                }
                BigDecimal qty = left.min(s.available());
                jdbc.update("update inventory_balances set qty_reserved = qty_reserved + ?, version = version + 1, updated_at = now() where id = ?",
                        qty, s.balanceId());
                inventory.noteChanged(warehouseId, f.productId());
                WarehouseTask t = new WarehouseTask();
                t.setTaskNo(numbers.next("TS"));
                t.setWarehouseId(warehouseId);
                t.setTaskType(TaskType.REPLENISH);
                t.setStatus(WarehouseTaskStatus.PENDING);
                t.setPriority((short) priority);
                t.setProductId(f.productId());
                t.setLotId(s.lotId());
                t.setStockStatus(StockStatus.AVAILABLE);
                t.setFromLocationId(s.locationId());
                t.setToLocationId(f.locationId());
                t.setQty(qty);
                t.setDoneQty(BigDecimal.ZERO);
                t.setRefType(REF_TYPE);
                t.setRefId(f.id());
                tasks.save(t);
                created.add(new Created(t.getId(), t.getTaskNo(), f.productId(), f.sku(), s.locationId(), s.code(),
                        f.locationId(), f.code(), s.lotId(), qty, priority));
                left = left.subtract(qty);
            }
            if (left.signum() > 0) {
                shortfalls.add(new Shortfall(f.productId(), f.sku(), f.code(), left));
            }
        }
        tasks.flush();
        return new Result(faces.size(), created, shortfalls);
    }

    /**
     * Pick faces with their limits: the face's own min / max, or the product's min / max stock when the face has
     * none. Faces without both limits, of inactive products or on blocked locations are skipped.
     */
    private List<Face> faces(Long warehouseId, Long locationId) {
        String sql = """
                select f.id, f.product_id, p.sku, f.location_id, l.code,
                       coalesce(f.min_qty, p.min_stock) as min_q, coalesce(f.max_qty, p.max_stock) as max_q,
                       coalesce((select sum(b.qty_on_hand - b.qty_reserved) from inventory_balances b
                                 where b.location_id = f.location_id and b.product_id = f.product_id and b.status = 'AVAILABLE'), 0) as avail,
                       coalesce((select sum(t.qty - t.done_qty) from tasks t
                                 where t.task_type = 'REPLENISH' and t.status in ('PENDING', 'ASSIGNED', 'IN_PROGRESS')
                                   and t.to_location_id = f.location_id and t.product_id = f.product_id), 0) as inbound,
                       (select max(u.conversion_factor) from product_uoms u where u.product_id = f.product_id and u.conversion_factor > 1) as case_factor
                from pick_faces f
                join products p on p.id = f.product_id
                join locations l on l.id = f.location_id
                where f.warehouse_id = ? and p.is_active and l.status = 'AVAILABLE'
                  and coalesce(f.min_qty, p.min_stock) is not null and coalesce(f.max_qty, p.max_stock) is not null
                """ + (locationId == null ? "" : " and f.location_id = ?") + " order by f.priority, l.pick_sequence nulls last, f.id";
        Object[] args = locationId == null ? new Object[]{warehouseId} : new Object[]{warehouseId, locationId};
        return jdbc.query(sql, (rs, i) -> new Face(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getBigDecimal(10)), args);
    }

    /**
     * Available stock of the product in storage zones, earliest expiry first, then oldest lot, then walking order.
     * Expired or held lots and other pick faces are never used. Rows are locked until the reservation is written.
     */
    private List<Source> sources(Long warehouseId, Face f) {
        return jdbc.query("""
                select b.id, b.location_id, l.code, b.lot_id, b.qty_on_hand - b.qty_reserved
                from inventory_balances b
                join locations l on l.id = b.location_id
                join zones z on z.id = l.zone_id
                left join lots t on t.id = b.lot_id
                where b.warehouse_id = ? and b.product_id = ? and b.status = 'AVAILABLE'
                  and z.zone_type = 'STORAGE' and l.status = 'AVAILABLE' and b.location_id <> ?
                  and b.qty_on_hand - b.qty_reserved > 0
                  and (b.lot_id is null or (t.status = 'ACTIVE' and (t.expiry_date is null or t.expiry_date >= current_date)))
                  and not exists (select 1 from pick_faces pf where pf.location_id = b.location_id and pf.product_id = b.product_id)
                order by t.expiry_date nulls last, b.lot_id nulls last, l.pick_sequence nulls last, b.id
                for update of b""",
                (rs, i) -> new Source(rs.getLong(1), rs.getLong(2), rs.getString(3), (Long) rs.getObject(4), rs.getBigDecimal(5)),
                warehouseId, f.productId(), f.locationId());
    }

    // ---------- confirm and cancel (TaskConfirmHandler)

    @Override
    public boolean supports(TaskType type) {
        return type == TaskType.REPLENISH;
    }

    /**
     * The worker took the stock at the source and scans the pick face: the scanned location must be the task's face
     * (WRONG_LOCATION), a scanned barcode must be the product (WRONG_PRODUCT) and a lot, if given, the task's lot
     * (WRONG_LOT). The reservation is released and the stock moved in one step; part quantities are allowed.
     */
    @Override
    public WarehouseTask confirm(WarehouseTask t, ConfirmRequest req) {
        Location to = locations.findById(t.getToLocationId()).orElseThrow();
        String code = req.scannedLocation().trim().toUpperCase();
        if (!code.equals(to.getCode())) {
            throw new ApiException(ErrorCode.WRONG_LOCATION, code, to.getCode());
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
            Lot lot = lots.findById(t.getLotId()).orElseThrow();
            if (!lot.getLotNo().equalsIgnoreCase(lotNo)) {
                throw new ApiException(ErrorCode.WRONG_LOT, lotNo, lot.getLotNo());
            }
        }
        BigDecimal remaining = t.getQty().subtract(t.getDoneQty());
        if (req.qty().compareTo(remaining) > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskQtyExceeded", remaining, req.qty()));
        }
        StockKey from = new StockKey(t.getWarehouseId(), t.getFromLocationId(), t.getProductId(), t.getLotId(), StockStatus.AVAILABLE);
        releaseSource(from, req.qty());
        inventory.move(from, from.withLocation(to.getId()), req.qty(), false, TxnType.MOVE, new DocRef("TASK", t.getId(), null, null));
        taskService.markDone(t, req.qty(), to.getId());
        return t;
    }

    @Override
    public void cancelled(WarehouseTask t) {
        StockKey from = new StockKey(t.getWarehouseId(), t.getFromLocationId(), t.getProductId(), t.getLotId(), StockStatus.AVAILABLE);
        releaseSource(from, t.getQty().subtract(t.getDoneQty()));
    }

    /** Gives back the reservation held for this task; tolerates a source that was counted down meanwhile. */
    private void releaseSource(StockKey from, BigDecimal qty) {
        Long id = locks.findRowId(from);
        if (id == null || qty.signum() <= 0) {
            return;
        }
        BigDecimal reserved = locks.lockInOrder(id).get(id).getQtyReserved();
        BigDecimal release = qty.min(reserved);
        if (release.signum() > 0) {
            inventory.release(id, release);
        }
    }
}

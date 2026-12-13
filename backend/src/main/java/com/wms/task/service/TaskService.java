package com.wms.task.service;

import com.wms.realtime.NotificationService;
import com.wms.auth.service.AuthenticatedUser;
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
import com.wms.inventory.service.PutawayService;
import com.wms.inventory.service.StockKey;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.Zone;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.ZoneRepository;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.domain.WarehouseTaskStatus;
import com.wms.task.repository.WarehouseTaskRepository;
import com.wms.task.web.TaskDtos.ConfirmRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Warehouse task queue (design doc 3.8 task states). Stock moves of PUTAWAY and MOVE tasks go through
 * InventoryService here; PICK (outbound), COUNT and REPLENISH are confirmed by a TaskConfirmHandler.
 */
@Service
@Transactional
public class TaskService {

    private final NotificationService notifications;

    private static final EnumSet<WarehouseTaskStatus> OPEN =
            EnumSet.of(WarehouseTaskStatus.PENDING, WarehouseTaskStatus.ASSIGNED, WarehouseTaskStatus.IN_PROGRESS);

    private final WarehouseTaskRepository tasks;
    private final LocationRepository locations;
    private final ZoneRepository zones;
    private final InventoryService inventory;
    private final PutawayService putaway;
    private final DocumentNumberService numbers;
    private final ApplicationEventPublisher events;
    private final JdbcTemplate jdbc;
    private final Messages messages;
    private final org.springframework.beans.factory.ObjectProvider<TaskConfirmHandler> handlers;

    public TaskService(WarehouseTaskRepository tasks, LocationRepository locations, ZoneRepository zones,
                       InventoryService inventory, PutawayService putaway, DocumentNumberService numbers,
                       ApplicationEventPublisher events, JdbcTemplate jdbc, Messages messages,
                       org.springframework.beans.factory.ObjectProvider<TaskConfirmHandler> handlers,
            NotificationService notifications) {
        this.notifications = notifications;
        this.handlers = handlers;
        this.tasks = tasks;
        this.locations = locations;
        this.zones = zones;
        this.inventory = inventory;
        this.putaway = putaway;
        this.numbers = numbers;
        this.events = events;
        this.jdbc = jdbc;
        this.messages = messages;
    }

    /** Creates a PUTAWAY task from the dock; the destination is the best suggestion, or open when none fits. */
    public WarehouseTask createPutaway(Long warehouseId, Long productId, Long lotId, StockStatus status,
                                       Long fromLocationId, BigDecimal qty, String refType, Long refId) {
        WarehouseTask t = new WarehouseTask();
        t.setTaskNo(numbers.next("TS"));
        t.setWarehouseId(warehouseId);
        t.setTaskType(TaskType.PUTAWAY);
        t.setStatus(WarehouseTaskStatus.PENDING);
        // Goods waiting at the dock block receiving space, so QC-free stock goes first
        t.setPriority((short) (status == StockStatus.AVAILABLE ? 5 : 6));
        t.setProductId(productId);
        t.setLotId(lotId);
        t.setStockStatus(status);
        t.setFromLocationId(fromLocationId);
        t.setToLocationId(putaway.suggest(warehouseId, productId, lotId, status, qty, 1).stream()
                .findFirst().map(PutawayService.Suggestion::locationId).orElse(null));
        t.setQty(qty);
        t.setDoneQty(BigDecimal.ZERO);
        t.setRefType(refType);
        t.setRefId(refId);
        return tasks.save(t);
    }

    @Transactional(readOnly = true)
    public Page<WarehouseTask> search(Long warehouseId, TaskType type, WarehouseTaskStatus status, Long assignedTo,
                                      String refType, Long refId, Pageable pageable) {
        Specification<WarehouseTask> spec = Specs.<WarehouseTask>eq("taskType", type).and(Specs.eq("status", status))
                .and(Specs.eq("assignedTo", assignedTo)).and(Specs.eq("refType", refType)).and(Specs.eq("refId", refId));
        if (refId == null) {
            // The task board lists a batch pick once, as its parent; a document's own tasks include its batch children
            spec = spec.and((r, q, cb) -> cb.isNull(r.get("parentTaskId")));
        }
        if (warehouseId != null) {
            CurrentUser.requireWarehouse(warehouseId);
            spec = spec.and(Specs.eq("warehouseId", warehouseId));
        } else if (!CurrentUser.require().allWarehouses()) {
            List<Long> whs = List.copyOf(CurrentUser.require().warehouseIds());
            spec = spec.and((r, q, cb) -> whs.isEmpty() ? cb.disjunction() : r.get("warehouseId").in(whs));
        }
        return tasks.findAll(spec, pageable);
    }

    @Transactional(readOnly = true)
    public List<WarehouseTask> mine() {
        Long me = CurrentUser.require().id();
        return tasks.findAll(Specs.<WarehouseTask>eq("assignedTo", me)
                        .and((r, q, cb) -> r.get("status").in(WarehouseTaskStatus.ASSIGNED, WarehouseTaskStatus.IN_PROGRESS)),
                Sort.by("priority", "id"));
    }

    @Transactional(readOnly = true)
    public WarehouseTask get(Long id) {
        WarehouseTask t = tasks.findById(id).orElseThrow(() -> ApiException.notFound("task", id));
        CurrentUser.requireWarehouse(t.getWarehouseId());
        return t;
    }

    /**
     * Hands the caller the most urgent pending task in their warehouses. FOR UPDATE SKIP LOCKED lets many
     * PDAs ask at once without two of them getting the same task.
     */
    public Optional<WarehouseTask> next(Long warehouseId, TaskType type) {
        AuthenticatedUser me = CurrentUser.require();
        if (warehouseId != null) {
            CurrentUser.requireWarehouse(warehouseId);
        }
        // A cart already taken (cluster picking) is worked to the end first, in walk order
        if (type == null || type == TaskType.PICK) {
            List<Object> mineArgs = new java.util.ArrayList<>(List.of(me.id()));
            String inWh = "";
            if (warehouseId != null) {
                inWh = " and t.warehouse_id = ?";
                mineArgs.add(warehouseId);
            }
            List<Long> cart = jdbc.queryForList("select t.id from tasks t where t.status = 'ASSIGNED' and t.assigned_to = ? and "
                    + "t.task_type = 'PICK' and t.parent_task_id is null" + inWh + " and " + TaskCarts.WAVE_OF
                    + " is not null order by t.id limit 1", Long.class, mineArgs.toArray());
            if (!cart.isEmpty()) {
                return Optional.of(tasks.findById(cart.get(0)).orElseThrow());
            }
        }
        // Tasks inside a batch pick are worked through their parent, never handed out alone
        StringBuilder sql = new StringBuilder("select t.id from tasks t where t.status = 'PENDING' and parent_task_id is null");
        List<Object> args = new java.util.ArrayList<>();
        if (warehouseId != null) {
            sql.append(" and warehouse_id = ?");
            args.add(warehouseId);
        } else if (!me.allWarehouses()) {
            if (me.warehouseIds().isEmpty()) {
                return Optional.empty();
            }
            sql.append(" and warehouse_id in (").append(String.join(",", me.warehouseIds().stream().map(id -> "?").toList())).append(")");
            args.addAll(me.warehouseIds());
        }
        if (type != null) {
            sql.append(" and task_type = ?");
            args.add(type.name());
        }
        // Never a task of a cart someone else is working (cluster picking)
        sql.append(TaskCarts.notOthersCart("?"));
        args.add(me.id());
        sql.append(" order by priority, id limit 1 for update skip locked");
        List<Long> ids = jdbc.queryForList(sql.toString(), Long.class, args.toArray());
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        WarehouseTask t = tasks.findById(ids.get(0)).orElseThrow();
        t.setAssignedTo(me.id());
        t.setStatus(WarehouseTaskStatus.ASSIGNED);
        TaskCarts.follow(jdbc, t, me.id(), false);
        return Optional.of(t);
    }

    public WarehouseTask claim(Long id, Long version) {
        WarehouseTask t = open(id, version, EnumSet.of(WarehouseTaskStatus.PENDING));
        t.setAssignedTo(CurrentUser.require().id());
        t.setStatus(WarehouseTaskStatus.ASSIGNED);
        TaskCarts.follow(jdbc, t, t.getAssignedTo(), false);
        return t;
    }

    public WarehouseTask assign(Long id, Long userId, Long version) {
        WarehouseTask t = open(id, version, EnumSet.of(WarehouseTaskStatus.PENDING, WarehouseTaskStatus.ASSIGNED));
        Integer ok = jdbc.queryForObject("select count(*) from users u where u.id = ? and u.status = 'ACTIVE'", Integer.class, userId);
        if (ok == null || ok == 0) {
            throw ApiException.notFound("user", userId);
        }
        t.setAssignedTo(userId);
        t.setStatus(WarehouseTaskStatus.ASSIGNED);
        TaskCarts.follow(jdbc, t, userId, true);
        if (!userId.equals(CurrentUser.idOrNull())) {
            notifications.notify(userId, t.getWarehouseId(), NotificationService.TASK_ASSIGNED,
                    java.util.Map.of("taskNo", t.getTaskNo(), "taskType", t.getTaskType().name()), "/pda/tasks/" + t.getId());
        }
        return t;
    }

    public WarehouseTask start(Long id, Long version) {
        WarehouseTask t = open(id, version, EnumSet.of(WarehouseTaskStatus.PENDING, WarehouseTaskStatus.ASSIGNED));
        mustBeMine(t);
        t.setAssignedTo(CurrentUser.require().id());
        t.setStatus(WarehouseTaskStatus.IN_PROGRESS);
        t.setStartedAt(Instant.now());
        return t;
    }

    public WarehouseTask release(Long id, Long version) {
        WarehouseTask t = open(id, version, EnumSet.of(WarehouseTaskStatus.ASSIGNED, WarehouseTaskStatus.IN_PROGRESS));
        mustBeMine(t);
        // Partly done work stays done; the rest goes back to the queue
        t.setAssignedTo(null);
        t.setStatus(WarehouseTaskStatus.PENDING);
        TaskCarts.follow(jdbc, t, null, false);
        return t;
    }

    public WarehouseTask cancel(Long id, Long version) {
        WarehouseTask t = open(id, version, EnumSet.of(WarehouseTaskStatus.PENDING, WarehouseTaskStatus.ASSIGNED));
        List<WarehouseTask> children = children(t.getId());
        if (!children.isEmpty()) {
            return split(t, children);
        }
        if (t.getDoneQty().signum() > 0) {
            throw invalid(t);
        }
        t.setStatus(WarehouseTaskStatus.CANCELLED);
        t.setCompletedAt(Instant.now());
        handlers.orderedStream().filter(x -> x.supports(t.getTaskType())).findFirst().ifPresent(h -> h.cancelled(t));
        return t;
    }

    /**
     * Confirms all or part of a task. PUTAWAY / MOVE are handled here (stock goes to the scanned destination);
     * other types go to the module that owns them through TaskConfirmHandler.
     */
    public WarehouseTask confirm(Long id, ConfirmRequest req) {
        WarehouseTask t = open(id, req.version(), OPEN);
        mustBeMine(t);
        if (t.getTaskType() != TaskType.PUTAWAY && t.getTaskType() != TaskType.MOVE) {
            TaskConfirmHandler h = handlers.orderedStream().filter(x -> x.supports(t.getTaskType())).findFirst()
                    .orElseThrow(() -> invalid(t));
            return h.confirm(t, req);
        }
        BigDecimal remaining = t.getQty().subtract(t.getDoneQty());
        if (req.qty().compareTo(remaining) > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskQtyExceeded", remaining, req.qty()));
        }
        String code = req.scannedLocation().trim().toUpperCase();
        Location to = locations.findOne(Specs.<Location>eq("warehouseId", t.getWarehouseId()).and(Specs.eq("code", code)))
                .orElseThrow(() -> new ApiException(ErrorCode.BARCODE_NOT_FOUND, code));
        StockStatus status = t.getStockStatus() == null ? StockStatus.AVAILABLE : t.getStockStatus();
        Zone zone = zones.findById(to.getZoneId()).orElseThrow();
        if (!PutawayService.zonesFor(status).contains(zone.getZoneType())) {
            throw new ApiException(ErrorCode.INVALID_STATE,
                    messages.get("state.wrongZoneForStatus", status, to.getCode(), zone.getZoneType()));
        }
        if (!putaway.fits(to, t.getProductId(), req.qty())) {
            // Managers may override the capacity check (design doc 8.4)
            if (!(req.force() && hasAuthority("TASK_ASSIGN"))) {
                throw new ApiException(ErrorCode.LOCATION_FULL, to.getCode());
            }
        }
        StockKey from = new StockKey(t.getWarehouseId(), t.getFromLocationId(), t.getProductId(), t.getLotId(), status);
        TxnType txnType = t.getTaskType() == TaskType.PUTAWAY ? TxnType.PUTAWAY : TxnType.MOVE;
        inventory.move(from, from.withLocation(to.getId()), req.qty(), false, txnType, new DocRef("TASK", t.getId(), null, null));

        Instant now = Instant.now();
        t.setAssignedTo(CurrentUser.require().id());
        t.setToLocationId(to.getId());
        t.setDoneQty(t.getDoneQty().add(req.qty()));
        if (t.getStartedAt() == null) {
            t.setStartedAt(now);
        }
        if (t.getDoneQty().compareTo(t.getQty()) == 0) {
            t.setStatus(WarehouseTaskStatus.DONE);
            t.setCompletedAt(now);
            tasks.flush();
            events.publishEvent(new TaskDoneEvent(t.getId(), t.getTaskType(), t.getRefType(), t.getRefId()));
        } else {
            t.setStatus(WarehouseTaskStatus.IN_PROGRESS);
        }
        return t;
    }

    /** Marks quantity done on a task and finishes it when nothing is left (shared by every task type). */
    public void markDone(WarehouseTask t, BigDecimal qty, Long toLocationId) {
        Instant now = Instant.now();
        t.setAssignedTo(CurrentUser.require().id());
        if (toLocationId != null) {
            t.setToLocationId(toLocationId);
        }
        t.setDoneQty(t.getDoneQty().add(qty));
        if (t.getStartedAt() == null) {
            t.setStartedAt(now);
        }
        if (t.getDoneQty().compareTo(t.getQty()) >= 0) {
            finish(t);
        } else {
            t.setStatus(WarehouseTaskStatus.IN_PROGRESS);
        }
    }

    /** Closes a task as DONE (also with doneQty below qty, after a short pick) and tells the owning module. */
    public void finish(WarehouseTask t) {
        t.setStatus(WarehouseTaskStatus.DONE);
        t.setCompletedAt(Instant.now());
        if (t.getAssignedTo() == null) {
            t.setAssignedTo(CurrentUser.require().id());
        }
        tasks.flush();
        events.publishEvent(new TaskDoneEvent(t.getId(), t.getTaskType(), t.getRefType(), t.getRefId()));
    }

    /**
     * Cancelling a batch pick splits it (design doc 8.24): its open children go back to the queue as ordinary
     * tasks; what was already picked stays done on the parent, which closes.
     */
    private WarehouseTask split(WarehouseTask parent, List<WarehouseTask> children) {
        for (WarehouseTask c : children) {
            if (OPEN.contains(c.getStatus())) {
                c.setParentTaskId(null);
                c.setAssignedTo(null);
                c.setStatus(WarehouseTaskStatus.PENDING);
            }
        }
        parent.setQty(parent.getDoneQty());
        parent.setStatus(parent.getDoneQty().signum() > 0 ? WarehouseTaskStatus.DONE : WarehouseTaskStatus.CANCELLED);
        parent.setCompletedAt(Instant.now());
        return parent;
    }

    /** The tasks a batch pick is made of, most urgent order first. */
    public List<WarehouseTask> children(Long parentId) {
        return tasks.findAll(Specs.eq("parentTaskId", parentId), Sort.by("priority", "refId", "id"));
    }

    /**
     * Brings a batch pick in line with its children after one of them changed outside it (an order was cancelled or
     * deallocated): the parent still asks for what is done plus what its open children need, and closes with them.
     */
    public void syncParent(Long parentId) {
        WarehouseTask p = tasks.findById(parentId).orElse(null);
        if (p == null || !OPEN.contains(p.getStatus())) {
            return;
        }
        BigDecimal open = BigDecimal.ZERO;
        for (WarehouseTask c : children(parentId)) {
            if (OPEN.contains(c.getStatus())) {
                open = open.add(c.getQty().subtract(c.getDoneQty()));
            }
        }
        p.setQty(p.getDoneQty().add(open));
        if (open.signum() == 0) {
            p.setStatus(p.getDoneQty().signum() > 0 ? WarehouseTaskStatus.DONE : WarehouseTaskStatus.CANCELLED);
            p.setCompletedAt(Instant.now());
        }
    }

    /** Loads an open task for a module-specific action (short pick), checking version and assignee. */
    public WarehouseTask openForAction(Long id, Long version) {
        WarehouseTask t = open(id, version, OPEN);
        mustBeMine(t);
        return t;
    }

    /** Whether tasks of this document are still open (used by the owning module before closing it). */
    @Transactional(readOnly = true)
    public boolean hasOpenTasks(String refType, List<Long> refIds) {
        if (refIds.isEmpty()) {
            return false;
        }
        return tasks.exists(Specs.<WarehouseTask>eq("refType", refType)
                .and((r, q, cb) -> r.get("refId").in(refIds)).and((r, q, cb) -> r.get("status").in(OPEN)));
    }

    private WarehouseTask open(Long id, Long version, EnumSet<WarehouseTaskStatus> allowed) {
        WarehouseTask t = get(id);
        Versions.check(version, t.getVersion());
        if (t.getParentTaskId() != null) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskInBatch", t.getTaskNo(),
                    tasks.findById(t.getParentTaskId()).map(WarehouseTask::getTaskNo).orElse("?")));
        }
        if (!allowed.contains(t.getStatus())) {
            throw invalid(t);
        }
        return t;
    }

    /** A task assigned to someone else can only be worked by that person (managers reassign instead). */
    private void mustBeMine(WarehouseTask t) {
        Long me = CurrentUser.require().id();
        if (t.getAssignedTo() != null && !t.getAssignedTo().equals(me)) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskOtherUser", t.getTaskNo()));
        }
    }

    private ApiException invalid(WarehouseTask t) {
        return new ApiException(ErrorCode.INVALID_STATE, messages.get("state.taskStatus", t.getTaskNo(), t.getStatus()));
    }

    private static boolean hasAuthority(String authority) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().contains(new SimpleGrantedAuthority(authority));
    }
}

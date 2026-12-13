package com.wms.outbound.service;

import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.inventory.service.InventoryService;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.outbound.domain.AllocationRule;
import com.wms.outbound.domain.AllocationStrategy;
import com.wms.outbound.domain.OutboundOrderType;
import com.wms.outbound.service.AllocationPolicyService.Policy;
import com.wms.outbound.web.OutboundDtos.AllocationPreview;
import com.wms.outbound.web.OutboundDtos.PreviewRow;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderLine;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.Reservation;
import com.wms.outbound.domain.ReservationStatus;
import com.wms.outbound.repository.ReservationRepository;
import com.wms.outbound.web.OutboundDtos.AllocateRequest;
import com.wms.outbound.web.OutboundDtos.AllocationLine;
import com.wms.outbound.web.OutboundDtos.AllocationResult;
import com.wms.outbound.web.OutboundDtos.ReservationView;
import com.wms.system.service.SettingsService;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.domain.WarehouseTaskStatus;
import com.wms.task.repository.WarehouseTaskRepository;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Allocation: picks balance rows for each order line by strategy and reserves them (design doc 8.5).
 * Candidate rows are locked with FOR UPDATE SKIP LOCKED so parallel allocations of different orders do not
 * queue behind each other; a second pass waits (lock_timeout 3 s) for rows the first pass skipped.
 */
@Service
@Transactional
public class AllocationService {

    private final OutboundOrderService orders;
    private final ReservationRepository reservations;
    private final WarehouseTaskRepository tasks;
    private final ProductRepository products;
    private final InventoryService inventory;
    private final SettingsService settings;
    private final JdbcTemplate jdbc;
    private final jakarta.persistence.EntityManager em;
    private final AllocationPolicyService policies;
    private final com.wms.task.service.TaskService taskService;

    public AllocationService(jakarta.persistence.EntityManager em, AllocationPolicyService policies, OutboundOrderService orders, ReservationRepository reservations, WarehouseTaskRepository tasks,
                             ProductRepository products, InventoryService inventory, SettingsService settings,
                             JdbcTemplate jdbc, com.wms.task.service.TaskService taskService) {
        this.taskService = taskService;
        this.orders = orders;
        this.reservations = reservations;
        this.tasks = tasks;
        this.products = products;
        this.inventory = inventory;
        this.settings = settings;
        this.jdbc = jdbc;
        this.em = em;
        this.policies = policies;
    }

    /**
     * Allocates what is still open on every line. With allowPartial=false a shortage on any line rolls the whole
     * allocation back (INSUFFICIENT_STOCK); with allowPartial=true whatever was found stays reserved.
     */
    public AllocationResult allocate(Long orderId, AllocateRequest req) {
        OutboundOrder o = orders.lockChecked(orderId, req.version(), OutboundOrderStatus.CONFIRMED, OutboundOrderStatus.ALLOCATED);
        boolean anything = false;
        boolean full = true;
        for (OutboundOrderLine l : orders.lines(o.getId())) {
            BigDecimal open = open(l);
            if (open.signum() > 0) {
                List<Reservation> made = allocateLine(o, l, open, req.strategy());
                BigDecimal got = made.stream().map(Reservation::getQty).reduce(BigDecimal.ZERO, BigDecimal::add);
                if (got.compareTo(open) < 0) {
                    full = false;
                    if (!req.allowPartial()) {
                        Product p = products.findById(l.getProductId()).orElseThrow();
                        throw new ApiException(ErrorCode.INSUFFICIENT_STOCK, p.getSku(), open, got);
                    }
                }
            }
            anything |= l.getAllocatedQty().signum() > 0;
        }
        if (!anything) {
            // Nothing at all could be reserved: the order stays CONFIRMED and the caller learns why
            OutboundOrderLine first = orders.lines(o.getId()).get(0);
            Product p = products.findById(first.getProductId()).orElseThrow();
            throw new ApiException(ErrorCode.INSUFFICIENT_STOCK, p.getSku(), open(first), BigDecimal.ZERO);
        }
        o.setStatus(OutboundOrderStatus.ALLOCATED);
        return result(o, full);
    }

    /**
     * Reserves up to qty for one line and returns the reservations made (possibly fewer than asked).
     * Also used to re-allocate after a short pick.
     */
    public List<Reservation> allocateLine(OutboundOrder o, OutboundOrderLine line, BigDecimal qty, AllocationStrategy requested) {
        Product p = products.findById(line.getProductId()).orElseThrow();
        Policy policy = policies.policy(o.getWarehouseId(), p, o.getCustomerId(), o.getOrderType(), requested);
        // Single-lot lines stay on the lot they already hold (re-allocation after a short pick, top-up allocation)
        Long lot = policy.singleLot() ? heldLot(line) : null;
        List<Reservation> made = new ArrayList<>();
        List<Long> used = new ArrayList<>();
        BigDecimal remaining = qty;
        for (int pass = 1; pass <= 2 && remaining.signum() > 0; pass++) {
            if (pass == 2) {
                jdbc.execute("set local lock_timeout = '3s'");
            }
            List<Candidate> cs = candidates(o.getWarehouseId(), p.getId(), policy, remaining, used, pass == 1 ? Lock.SKIP_LOCKED : Lock.WAIT);
            if (policy.singleLot()) {
                if (lot == null) {
                    lot = chooseLot(cs, remaining);
                }
                Long only = lot;
                cs = cs.stream().filter(c -> java.util.Objects.equals(c.lotId(), only)).toList();
            }
            Map<Long, BigDecimal> taken = new HashMap<>();
            for (Object[] e : palletsFirst(o.getWarehouseId(), p.getId(), cs, remaining)) {
                Candidate c = (Candidate) e[0];
                BigDecimal cap = (BigDecimal) e[1];
                if (remaining.signum() == 0) {
                    break;
                }
                if (!used.contains(c.balanceId())) {
                    used.add(c.balanceId());
                }
                BigDecimal take = remaining.min(c.available().subtract(taken.getOrDefault(c.balanceId(), BigDecimal.ZERO)));
                if (cap != null) {
                    take = take.min(cap);
                }
                if (take.signum() <= 0) {
                    continue;
                }
                taken.merge(c.balanceId(), take, BigDecimal::add);
                inventory.reserve(c.balanceId(), take);
                Reservation r = new Reservation();
                r.setOutboundOrderLineId(line.getId());
                r.setInventoryBalanceId(c.balanceId());
                r.setProductId(p.getId());
                r.setLocationId(c.locationId());
                r.setLotId(c.lotId());
                r.setQty(take);
                r.setStatus(ReservationStatus.ACTIVE);
                made.add(reservations.save(r));
                remaining = remaining.subtract(take);
            }
            if (pass == 2) {
                jdbc.execute("set local lock_timeout = default");
            }
        }
        line.setAllocatedQty(line.getAllocatedQty().add(qty.subtract(remaining)));
        return made;
    }

    /** Lot of the line's existing reservations, if any (single-lot rule). */
    private Long heldLot(OutboundOrderLine line) {
        return reservations.findAll(Specs.<Reservation>eq("outboundOrderLineId", line.getId())
                        .and((r, q, cb) -> r.get("status").in(ReservationStatus.ACTIVE, ReservationStatus.PICKED, ReservationStatus.SHIPPED)))
                .stream().map(Reservation::getLotId).filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    /**
     * Single-lot choice: the first lot in rotation order that covers the whole need; when none does, the first lot
     * (the caller decides whether a partial allocation is acceptable).
     */
    private static Long chooseLot(List<Candidate> cs, BigDecimal need) {
        Map<Long, BigDecimal> byLot = new java.util.LinkedHashMap<>();
        for (Candidate c : cs) {
            if (c.lotId() != null) {
                byLot.merge(c.lotId(), c.available(), BigDecimal::add);
            }
        }
        return byLot.entrySet().stream().filter(e -> e.getValue().compareTo(need) >= 0).map(Map.Entry::getKey).findFirst()
                .orElse(byLot.keySet().stream().findFirst().orElse(null));
    }

    /** What an allocation would take right now, without reserving anything (strategy screen, "test a rule"). */
    @Transactional(readOnly = true)
    public AllocationPreview preview(Long warehouseId, Long productId, Long customerId, OutboundOrderType orderType,
                                     BigDecimal qty, AllocationStrategy requested) {
        Product p = products.findById(productId).orElseThrow();
        Policy policy = policies.policy(warehouseId, p, customerId, orderType, requested);
        List<Candidate> cs = candidates(warehouseId, productId, policy, qty, List.of(), Lock.NONE);
        if (policy.singleLot()) {
            Long only = chooseLot(cs, qty);
            cs = cs.stream().filter(c -> java.util.Objects.equals(c.lotId(), only)).toList();
        }
        List<PreviewRow> rows = new ArrayList<>();
        BigDecimal remaining = qty;
        for (Candidate c : cs) {
            BigDecimal take = remaining.min(c.available()).max(BigDecimal.ZERO);
            rows.add(new PreviewRow(c.balanceId(), c.locationId(), c.locationCode(), c.zoneType(), c.lotId(), c.lotNo(),
                    c.expiryDate(), c.available(), take));
            remaining = remaining.subtract(take);
        }
        return new AllocationPreview(policy.ruleId(), policy.ruleName(), policy.rotation(), policy.locationOrder(),
                policy.minExpiry(), policy.sourceZoneId(), policy.singleLot(), qty, qty.subtract(remaining.max(BigDecimal.ZERO)), rows);
    }

    /** Gives back every reservation that has not been released to picking yet; the order returns to CONFIRMED. */
    public OutboundOrder deallocate(Long orderId, Long version) {
        OutboundOrder o = orders.lockChecked(orderId, version, OutboundOrderStatus.ALLOCATED);
        List<OutboundOrderLine> ls = orders.lines(o.getId());
        List<Reservation> active = reservations(ls, ReservationStatus.ACTIVE);
        if (active.stream().anyMatch(r -> !openPickTasks(r.getId()).isEmpty())) {
            // Released to the floor: cancel the order or let picking finish instead
            throw orders.stateError(o);
        }
        releaseActive(ls, active);
        o.setStatus(OutboundOrderStatus.CONFIRMED);
        return o;
    }

    /** Releases ACTIVE reservations and cancels their open pick tasks (cancel and deallocate). */
    public void releaseActive(List<OutboundOrderLine> ls, List<Reservation> active) {
        Map<Long, OutboundOrderLine> byId = new HashMap<>();
        ls.forEach(l -> byId.put(l.getId(), l));
        for (Reservation r : active) {
            for (WarehouseTask t : openPickTasks(r.getId())) {
                t.setStatus(WarehouseTaskStatus.CANCELLED);
                t.setCompletedAt(Instant.now());
                if (t.getParentTaskId() != null) {
                    taskService.syncParent(t.getParentTaskId());
                }
            }
            inventory.release(r.getInventoryBalanceId(), r.getQty());
            r.setStatus(ReservationStatus.RELEASED);
            OutboundOrderLine l = byId.get(r.getOutboundOrderLineId());
            l.setAllocatedQty(l.getAllocatedQty().subtract(r.getQty()).max(BigDecimal.ZERO));
        }
    }

    public List<Reservation> reservations(List<OutboundOrderLine> ls, ReservationStatus status) {
        if (ls.isEmpty()) {
            return List.of();
        }
        List<Long> ids = ls.stream().map(OutboundOrderLine::getId).toList();
        return reservations.findAll(Specs.<Reservation>eq("status", status)
                .and((r, q, cb) -> r.get("outboundOrderLineId").in(ids)), Sort.by("id"));
    }

    public List<WarehouseTask> openPickTasks(Long reservationId) {
        return tasks.findAll(Specs.<WarehouseTask>eq("reservationId", reservationId).and(Specs.eq("taskType", TaskType.PICK))
                .and((r, q, cb) -> r.get("status").in(WarehouseTaskStatus.PENDING, WarehouseTaskStatus.ASSIGNED,
                        WarehouseTaskStatus.IN_PROGRESS)));
    }

    /** Base quantity a line still needs: ordered - allocated - short. */
    public BigDecimal open(OutboundOrderLine l) {
        return orders.orderedBase(l).subtract(l.getAllocatedQty()).subtract(l.getShortQty()).max(BigDecimal.ZERO);
    }

    public AllocationResult result(OutboundOrder o, boolean full) {
        List<OutboundOrderLine> ls = orders.lines(o.getId());
        Map<Long, List<ReservationView>> byLine = new HashMap<>();
        List<Reservation> rs = new ArrayList<>(reservations(ls, ReservationStatus.ACTIVE));
        rs.addAll(reservations(ls, ReservationStatus.PICKED));
        for (ReservationView v : views(rs, ls)) {
            byLine.computeIfAbsent(v.lineId(), k -> new ArrayList<>()).add(v);
        }
        List<AllocationLine> out = new ArrayList<>();
        for (OutboundOrderLine l : ls) {
            Product p = products.findById(l.getProductId()).orElseThrow();
            BigDecimal ordered = orders.orderedBase(l);
            AllocationRule rule = policies.matchingRule(o.getWarehouseId(), p, o.getCustomerId(), o.getOrderType());
            out.add(new AllocationLine(l.getId(), l.getLineNo(), p.getSku(), ordered, l.getAllocatedQty(),
                    ordered.subtract(l.getAllocatedQty()).max(BigDecimal.ZERO), byLine.getOrDefault(l.getId(), List.of()),
                    rule == null ? null : rule.getName()));
        }
        return new AllocationResult(o.getId(), o.getOrderNo(), o.getStatus(), o.getVersion(), full, out);
    }

    /** Reservations with location and lot details, for the order screen and the allocation result. */
    @Transactional(readOnly = true)
    public List<ReservationView> views(List<Reservation> rs, List<OutboundOrderLine> ls) {
        if (rs.isEmpty()) {
            return List.of();
        }
        Map<Long, OutboundOrderLine> lines = new HashMap<>();
        ls.forEach(l -> lines.put(l.getId(), l));
        Map<Long, String[]> loc = new HashMap<>();
        Map<Long, Object[]> lot = new HashMap<>();
        Map<Long, String> sku = new HashMap<>();
        em.flush();
        String ids = String.join(",", rs.stream().map(r -> String.valueOf(r.getId())).toList());
        jdbc.query("select r.id, l.code, t.lot_no, t.expiry_date, p.sku from reservations r join locations l on l.id = r.location_id "
                + "join products p on p.id = r.product_id left join lots t on t.id = r.lot_id where r.id in (" + ids + ")", rs2 -> {
                    long id = rs2.getLong(1);
                    loc.put(id, new String[] {rs2.getString(2)});
                    Date d = rs2.getDate(4);
                    lot.put(id, new Object[] {rs2.getString(3), d == null ? null : d.toLocalDate()});
                    sku.put(id, rs2.getString(5));
                });
        return rs.stream().map(r -> {
            OutboundOrderLine l = lines.get(r.getOutboundOrderLineId());
            return new ReservationView(r.getId(), r.getOutboundOrderLineId(), l == null ? null : l.getLineNo(), sku.get(r.getId()),
                    r.getLocationId(), loc.get(r.getId())[0], r.getLotId(), (String) lot.get(r.getId())[0],
                    (LocalDate) lot.get(r.getId())[1], r.getQty(), r.getStatus().name());
        }).toList();
    }

    /**
     * Whole pallets first (design doc 8.26, setting outbound.fullPalletFirst): among the lots the strategy would
     * use for this need anyway (so FIFO / FEFO is kept), a single-product pallet free to pick and holding no more
     * than what is still needed is reserved as a whole, largest first, so it can be picked and shipped as it is.
     * Returns the candidates to take in order, each with a cap (the pallets' total) or null (as much as needed).
     */
    private List<Object[]> palletsFirst(Long warehouseId, Long productId, List<Candidate> cs, BigDecimal need) {
        List<Object[]> plain = new ArrayList<>();
        cs.forEach(c -> plain.add(new Object[] {c, null}));
        if (!settings.flag(SettingsService.OUT_FULL_PALLET_FIRST, warehouseId, true)) {
            return plain;
        }
        java.util.Set<String> lots = new java.util.HashSet<>();
        BigDecimal acc = BigDecimal.ZERO;
        for (Candidate c : cs) {
            if (acc.compareTo(need) >= 0) {
                break;
            }
            lots.add(String.valueOf(c.lotId()));
            acc = acc.add(c.available());
        }
        List<Object[]> out = new ArrayList<>();
        BigDecimal left = need;
        for (Candidate c : cs) {
            if (left.signum() == 0 || !lots.contains(String.valueOf(c.lotId()))) {
                continue;
            }
            List<BigDecimal> pallets = jdbc.queryForList("""
                    select c.qty from lpns l join lpn_contents c on c.lpn_id = l.id
                    where l.location_id = ? and l.status = 'ACTIVE' and l.outbound_order_id is null
                      and c.product_id = ? and c.lot_id is not distinct from ?
                      and not exists (select 1 from lpn_contents x where x.lpn_id = l.id and x.id <> c.id)
                      and not exists (select 1 from tasks t where t.lpn_id = l.id and t.task_type = 'PUTAWAY'
                                      and t.status in ('PENDING', 'ASSIGNED', 'IN_PROGRESS'))
                    order by c.qty desc, l.id""", BigDecimal.class, c.locationId(), productId, c.lotId());
            BigDecimal cap = BigDecimal.ZERO;
            for (BigDecimal q : pallets) {
                if (cap.add(q).compareTo(left) <= 0 && cap.add(q).compareTo(c.available()) <= 0) {
                    cap = cap.add(q);
                }
            }
            if (cap.signum() > 0) {
                out.add(new Object[] {c, cap});
                left = left.subtract(cap);
            }
        }
        out.addAll(plain);
        return out;
    }

    record Candidate(long balanceId, long locationId, String locationCode, String zoneType, Long lotId, String lotNo,
                     LocalDate expiryDate, BigDecimal available) {
    }

    enum Lock { SKIP_LOCKED, WAIT, NONE }

    /**
     * Allocatable rows in priority order (design doc 8.5): rotation first (FEFO by expiry date, FIFO / LIFO by
     * receipt day, so rows received the same day tie), then the rule's location order.
     */
    private List<Candidate> candidates(Long warehouseId, Long productId, Policy policy, BigDecimal need, List<Long> exclude,
                                       Lock lock) {
        em.flush(); // reservations changed through JPA earlier in this transaction must be visible to plain SQL
        String received = "date_trunc('day', coalesce((select min(x.performed_at) from inventory_transactions x "
                + "where x.lot_id = b.lot_id and x.txn_type = 'RECEIPT'), b.created_at))";
        String rotation = switch (policy.rotation()) {
            case FEFO -> "t.expiry_date asc nulls last, " + received + " asc";
            case FIFO -> received + " asc";
            case LIFO -> received + " desc";
        };
        String avail = "(b.qty_on_hand - b.qty_reserved)";
        String covers = "case when " + avail + " >= ? then 0 else 1 end";
        String face = "case z.zone_type when 'PICKING' then 0 else 1 end";
        String walk = "l.pick_sequence nulls last, l.code";
        String locations = switch (policy.locationOrder()) {
            case PICK_FACE_FIRST -> face + ", " + covers + ", " + walk;
            case FEWEST_PICKS -> covers + ", " + avail + " desc, " + walk;
            case CLEAN_UP -> avail + " asc, " + walk;
            case WALK_PATH -> walk;
        };
        boolean usesNeed = locations.contains("?");
        // Bins being counted are skipped when the warehouse freezes them (design doc 8.10)
        boolean frozen = settings.flag(SettingsService.COUNT_FREEZE_LOCATIONS, warehouseId, false);
        String sql = """
                select b.id, b.location_id, l.code, z.zone_type, b.lot_id, t.lot_no, t.expiry_date, %s
                from inventory_balances b
                join locations l on l.id = b.location_id
                join zones z on z.id = l.zone_id
                left join lots t on t.id = b.lot_id
                where b.warehouse_id = ? and b.product_id = ? and b.status = 'AVAILABLE'
                  and %s > 0
                  and l.status = 'AVAILABLE' and z.zone_type in ('PICKING', 'STORAGE')
                  and (not ? or not exists (select 1 from tasks ct where ct.task_type = 'COUNT' and ct.from_location_id = l.id
                                            and ct.status in ('PENDING', 'ASSIGNED', 'IN_PROGRESS')))
                  and (b.lot_id is null or (t.status = 'ACTIVE' and (t.expiry_date is null or t.expiry_date >= ?)))
                  and b.id <> all(?)
                  and (?::bigint is null or z.id = ?::bigint)
                order by %s, %s
                %s""".formatted(avail, avail, rotation, locations, switch (lock) {
                    case SKIP_LOCKED -> "for update of b skip locked";
                    case WAIT -> "for update of b";
                    case NONE -> "";
                });
        return jdbc.query(con -> {
            var ps = con.prepareStatement(sql);
            int i = 1;
            ps.setLong(i++, warehouseId);
            ps.setLong(i++, productId);
            ps.setBoolean(i++, frozen);
            ps.setDate(i++, Date.valueOf(policy.minExpiry()));
            ps.setArray(i++, con.createArrayOf("bigint", exclude.toArray()));
            ps.setObject(i++, policy.sourceZoneId(), java.sql.Types.BIGINT);
            ps.setObject(i++, policy.sourceZoneId(), java.sql.Types.BIGINT);
            if (usesNeed) {
                ps.setBigDecimal(i, need);
            }
            return ps;
        }, (rs, n) -> {
            Date d = rs.getDate(7);
            return new Candidate(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), (Long) rs.getObject(5),
                    rs.getString(6), d == null ? null : d.toLocalDate(), rs.getBigDecimal(8));
        });
    }
}

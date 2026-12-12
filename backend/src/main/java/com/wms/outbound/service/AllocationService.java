package com.wms.outbound.service;

import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.inventory.service.InventoryService;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.outbound.domain.AllocationStrategy;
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

    public AllocationService(jakarta.persistence.EntityManager em, OutboundOrderService orders, ReservationRepository reservations, WarehouseTaskRepository tasks,
                             ProductRepository products, InventoryService inventory, SettingsService settings,
                             JdbcTemplate jdbc) {
        this.orders = orders;
        this.reservations = reservations;
        this.tasks = tasks;
        this.products = products;
        this.inventory = inventory;
        this.settings = settings;
        this.jdbc = jdbc;
        this.em = em;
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
        AllocationStrategy strategy = strategyFor(p, o.getWarehouseId(), requested);
        LocalDate minExpiry = LocalDate.now().plusDays(settings.number(SettingsService.OUT_MIN_REMAINING_SHELF_DAYS,
                o.getWarehouseId(), BigDecimal.valueOf(30)).longValue());
        List<Reservation> made = new ArrayList<>();
        List<Long> used = new ArrayList<>();
        BigDecimal remaining = qty;
        for (int pass = 1; pass <= 2 && remaining.signum() > 0; pass++) {
            if (pass == 2) {
                jdbc.execute("set local lock_timeout = '3s'");
            }
            for (Candidate c : candidates(o.getWarehouseId(), p.getId(), minExpiry, strategy, remaining, used, pass == 1)) {
                if (remaining.signum() == 0) {
                    break;
                }
                used.add(c.balanceId());
                BigDecimal take = remaining.min(c.available());
                if (take.signum() <= 0) {
                    continue;
                }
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
            out.add(new AllocationLine(l.getId(), l.getLineNo(), p.getSku(), ordered, l.getAllocatedQty(),
                    ordered.subtract(l.getAllocatedQty()).max(BigDecimal.ZERO), byLine.getOrDefault(l.getId(), List.of())));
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

    private AllocationStrategy strategyFor(Product p, Long warehouseId, AllocationStrategy requested) {
        if (requested != null) {
            return requested;
        }
        if (Boolean.TRUE.equals(p.getTrackExpiry())) {
            return AllocationStrategy.FEFO;
        }
        return AllocationStrategy.valueOf(settings.text(SettingsService.OUT_DEFAULT_STRATEGY, warehouseId, "FIFO"));
    }

    record Candidate(long balanceId, long locationId, Long lotId, BigDecimal available) {
    }

    /**
     * Allocatable rows in priority order (design doc 8.5): strategy first, then PICKING zone before STORAGE,
     * rows that cover the whole need before partial ones, then walk sequence.
     */
    private List<Candidate> candidates(Long warehouseId, Long productId, LocalDate minExpiry, AllocationStrategy strategy,
                                       BigDecimal need, List<Long> exclude, boolean skipLocked) {
        em.flush(); // reservations changed through JPA earlier in this transaction must be visible to plain SQL
        String received = "coalesce((select min(x.performed_at) from inventory_transactions x where x.lot_id = b.lot_id "
                + "and x.txn_type = 'RECEIPT'), b.created_at)";
        String order = switch (strategy) {
            case FEFO -> "t.expiry_date asc nulls last, " + received + " asc";
            case FIFO -> received + " asc";
            case LIFO -> received + " desc";
        };
        String sql = """
                select b.id, b.location_id, b.lot_id, b.qty_on_hand - b.qty_reserved
                from inventory_balances b
                join locations l on l.id = b.location_id
                join zones z on z.id = l.zone_id
                left join lots t on t.id = b.lot_id
                where b.warehouse_id = ? and b.product_id = ? and b.status = 'AVAILABLE'
                  and b.qty_on_hand - b.qty_reserved > 0
                  and l.status = 'AVAILABLE' and z.zone_type in ('PICKING', 'STORAGE')
                  and (b.lot_id is null or (t.status = 'ACTIVE' and (t.expiry_date is null or t.expiry_date >= ?)))
                  and b.id <> all(?)
                order by %s,
                  case z.zone_type when 'PICKING' then 0 else 1 end,
                  case when b.qty_on_hand - b.qty_reserved >= ? then 0 else 1 end,
                  l.pick_sequence nulls last, l.code
                for update of b %s""".formatted(order, skipLocked ? "skip locked" : "");
        return jdbc.query(con -> {
            var ps = con.prepareStatement(sql);
            ps.setLong(1, warehouseId);
            ps.setLong(2, productId);
            ps.setDate(3, Date.valueOf(minExpiry));
            ps.setArray(4, con.createArrayOf("bigint", exclude.toArray()));
            ps.setBigDecimal(5, need);
            return ps;
        }, (rs, i) -> new Candidate(rs.getLong(1), rs.getLong(2), (Long) rs.getObject(3), rs.getBigDecimal(4)));
    }
}

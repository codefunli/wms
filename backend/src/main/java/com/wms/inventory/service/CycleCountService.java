package com.wms.inventory.service;

import com.wms.auth.service.AuthenticatedUser;
import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.common.web.Versions;
import com.wms.inventory.domain.AdjustmentReason;
import com.wms.inventory.domain.CycleCount;
import com.wms.inventory.domain.CycleCountLine;
import com.wms.inventory.domain.CycleCountLineStatus;
import com.wms.inventory.domain.CycleCountStatus;
import com.wms.inventory.domain.CycleCountType;
import com.wms.inventory.domain.StockAdjustment;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.repository.CycleCountLineRepository;
import com.wms.inventory.repository.CycleCountRepository;
import com.wms.inventory.repository.StockAdjustmentRepository;
import com.wms.inventory.web.CountDtos.AdjustmentRef;
import com.wms.inventory.web.CountDtos.CountEntry;
import com.wms.inventory.web.CountDtos.CountLineView;
import com.wms.inventory.web.CountDtos.CountLocationView;
import com.wms.inventory.web.CountDtos.CountMode;
import com.wms.inventory.web.CountDtos.CountRequest;
import com.wms.inventory.web.CountDtos.CountSummary;
import com.wms.inventory.web.CountDtos.CountView;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.Zone;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.ZoneRepository;
import com.wms.system.service.SettingsService;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.domain.WarehouseTaskStatus;
import com.wms.task.repository.WarehouseTaskRepository;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stock counting (design doc 8.10): a count snapshots the books of its bins, workers count bin by bin (COUNT tasks,
 * blind by default), differences are measured against the books plus movements since the snapshot so the
 * warehouse keeps running, large differences are recounted, and completion turns differences into stock
 * adjustments.
 */
@Service
@Transactional
public class CycleCountService {

    public static final String REF_TYPE = "CYCLE_COUNT";
    private static final List<WarehouseTaskStatus> OPEN_TASK = List.of(WarehouseTaskStatus.PENDING, WarehouseTaskStatus.ASSIGNED,
            WarehouseTaskStatus.IN_PROGRESS);
    /** Losses are taken from suspect stock first (held after a short pick), then from sellable stock. */
    private static final List<StockStatus> LOSS_ORDER = List.of(StockStatus.HOLD, StockStatus.AVAILABLE, StockStatus.QUARANTINE,
            StockStatus.DAMAGED);

    private final CycleCountRepository counts;
    private final CycleCountLineRepository lines;
    private final StockAdjustmentRepository adjustments;
    private final StockAdjustmentService adjust;
    private final InventoryService inventory;
    private final WarehouseTaskRepository tasks;
    private final LocationRepository locations;
    private final ZoneRepository zones;
    private final ProductRepository products;
    private final SettingsService settings;
    private final DocumentNumberService numbers;
    private final Messages messages;
    private final JdbcTemplate jdbc;
    private final EntityManager em;

    public CycleCountService(CycleCountRepository counts, CycleCountLineRepository lines, StockAdjustmentRepository adjustments,
                             StockAdjustmentService adjust, InventoryService inventory, WarehouseTaskRepository tasks,
                             LocationRepository locations, ZoneRepository zones, ProductRepository products,
                             SettingsService settings, DocumentNumberService numbers, Messages messages, JdbcTemplate jdbc,
                             EntityManager em) {
        this.counts = counts;
        this.lines = lines;
        this.adjustments = adjustments;
        this.adjust = adjust;
        this.inventory = inventory;
        this.tasks = tasks;
        this.locations = locations;
        this.zones = zones;
        this.products = products;
        this.settings = settings;
        this.numbers = numbers;
        this.messages = messages;
        this.jdbc = jdbc;
        this.em = em;
    }

    // ---------- queries

    @Transactional(readOnly = true)
    public Page<CountSummary> search(Long warehouseId, CycleCountStatus status, CycleCountType type, String q, Pageable pageable) {
        Specification<CycleCount> spec = Specs.<CycleCount>eq("status", status).and(Specs.eq("countType", type))
                .and(Specs.search(q, "countNo", "note"));
        if (warehouseId != null) {
            CurrentUser.requireWarehouse(warehouseId);
            spec = spec.and(Specs.eq("warehouseId", warehouseId));
        } else {
            AuthenticatedUser me = CurrentUser.require();
            if (!me.allWarehouses()) {
                List<Long> whs = List.copyOf(me.warehouseIds());
                spec = spec.and((r, cq, cb) -> whs.isEmpty() ? cb.disjunction() : r.get("warehouseId").in(whs));
            }
        }
        return counts.findAll(spec, pageable).map(this::summary);
    }

    private CountSummary summary(CycleCount c) {
        Map<String, Object> n = jdbc.queryForMap("""
                select count(*) total, count(*) filter (where status = 'COUNTED') counted,
                       count(*) filter (where status = 'COUNTED' and diff_qty <> 0) diff
                from cycle_count_lines where cycle_count_id = ?""", c.getId());
        return new CountSummary(c.getId(), c.getCountNo(), c.getWarehouseId(), c.getCountType(), Boolean.TRUE.equals(c.getBlind()),
                c.getStatus(), scope(c), c.getScheduledDate(), c.getStartedAt(), c.getCompletedAt(),
                ((Number) n.get("total")).longValue(), ((Number) n.get("counted")).longValue(),
                ((Number) n.get("diff")).longValue(), c.getCreatedAt());
    }

    /** Short human-readable scope, built from codes (master data is not translated). */
    private String scope(CycleCount c) {
        List<String> parts = new ArrayList<>();
        if (c.getZoneId() != null) {
            zones.findById(c.getZoneId()).ifPresent(z -> parts.add(z.getCode()));
        }
        if (c.getLocationId() != null) {
            locations.findById(c.getLocationId()).ifPresent(l -> parts.add(l.getCode()));
        }
        if (c.getProductId() != null) {
            products.findById(c.getProductId()).ifPresent(p -> parts.add(p.getSku()));
        }
        if (c.getAbcClass() != null) {
            parts.add("ABC " + c.getAbcClass());
        }
        if (c.getMaxLocations() != null) {
            parts.add("≤ " + c.getMaxLocations());
        }
        return String.join(" · ", parts);
    }

    @Transactional(readOnly = true)
    public CountView view(Long id) {
        CycleCount c = get(id);
        boolean show = canSeeSystemQty(c);
        List<CountLocationView> locs = jdbc.query("""
                select t.from_location_id, l.code, t.id, t.status,
                       (select count(*) from cycle_count_lines x where x.cycle_count_id = ? and x.location_id = t.from_location_id),
                       (select count(*) from cycle_count_lines x where x.cycle_count_id = ? and x.location_id = t.from_location_id
                          and x.status = 'COUNTED')
                from tasks t join locations l on l.id = t.from_location_id
                where t.ref_type = ? and t.ref_id = ? and t.task_type = 'COUNT'
                  and t.id = (select max(t2.id) from tasks t2 where t2.ref_type = t.ref_type and t2.ref_id = t.ref_id
                              and t2.from_location_id = t.from_location_id and t2.task_type = 'COUNT')
                order by l.pick_sequence nulls last, l.code""",
                (rs, n) -> new CountLocationView(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getLong(5),
                        rs.getLong(6)), id, id, REF_TYPE, id);
        List<AdjustmentRef> adj = adjustments.findAll(Specs.<StockAdjustment>eq("cycleCountId", id), Sort.by("id")).stream()
                .map(a -> new AdjustmentRef(a.getId(), a.getAdjNo(), a.getStatus())).toList();
        return new CountView(c.getId(), c.getCountNo(), c.getWarehouseId(), c.getCountType(), Boolean.TRUE.equals(c.getBlind()),
                c.getStatus(), c.getZoneId(), c.getZoneId() == null ? null : zones.findById(c.getZoneId()).map(Zone::getCode).orElse(null),
                c.getLocationId(), c.getLocationId() == null ? null : locations.findById(c.getLocationId()).map(Location::getCode).orElse(null),
                c.getProductId(), c.getProductId() == null ? null : products.findById(c.getProductId()).map(Product::getSku).orElse(null),
                c.getAbcClass(), c.getMaxLocations(), c.getScheduledDate(), c.getStartedAt(), c.getCompletedAt(), c.getNote(), show,
                locs, lineViews(c, null, show), adj, c.getVersion());
    }

    /** Lines of one bin for the counting screen (PDA): a blind count never shows the books there. */
    @Transactional(readOnly = true)
    public List<CountLineView> locationLines(Long id, Long locationId) {
        CycleCount c = get(id);
        return lineViews(c, locationId, !Boolean.TRUE.equals(c.getBlind()));
    }

    private List<CountLineView> lineViews(CycleCount c, Long locationId, boolean show) {
        BigDecimal recountQty = settings.number(SettingsService.COUNT_RECOUNT_QTY, c.getWarehouseId(), BigDecimal.ZERO);
        BigDecimal recountPct = settings.number(SettingsService.COUNT_RECOUNT_PERCENT, c.getWarehouseId(), BigDecimal.valueOf(5));
        return jdbc.query("""
                select x.id, x.location_id, l.code, x.product_id, p.sku, p.name, x.lot_id, t.lot_no, t.expiry_date,
                       x.system_qty, x.counted_qty, x.diff_qty, x.status, x.recount_no, u.full_name, x.counted_at
                from cycle_count_lines x
                join locations l on l.id = x.location_id
                join products p on p.id = x.product_id
                left join lots t on t.id = x.lot_id
                left join users u on u.id = x.counted_by
                where x.cycle_count_id = ? and (?::bigint is null or x.location_id = ?::bigint)
                order by l.pick_sequence nulls last, l.code, p.sku, t.lot_no nulls first""", (rs, n) -> {
            BigDecimal system = rs.getBigDecimal(10);
            BigDecimal counted = rs.getBigDecimal(11);
            BigDecimal diff = rs.getBigDecimal(12);
            BigDecimal expected = counted == null || diff == null ? null : counted.subtract(diff);
            boolean recount = diff != null && needsRecount(diff, expected, recountQty, recountPct);
            Timestamp at = rs.getTimestamp(16);
            return new CountLineView(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                    rs.getString(6), (Long) rs.getObject(7), rs.getString(8),
                    rs.getDate(9) == null ? null : rs.getDate(9).toLocalDate(), show ? system : null, show ? expected : null,
                    counted, show ? diff : null, CycleCountLineStatus.valueOf(rs.getString(13)), rs.getInt(14), show && recount,
                    rs.getString(15), at == null ? null : at.toInstant());
        }, c.getId(), locationId, locationId);
    }

    /** Recount when abs(diff) > max(recountQty, expected × recountPercent / 100) (design doc 8.10). */
    static boolean needsRecount(BigDecimal diff, BigDecimal expected, BigDecimal recountQty, BigDecimal recountPct) {
        BigDecimal byPct = (expected == null ? BigDecimal.ZERO : expected.abs()).multiply(recountPct).movePointLeft(2);
        return diff.abs().compareTo(recountQty.max(byPct)) > 0;
    }

    /** Blind counts hide the books from counters; count managers always see them on the review screen. */
    private static boolean canSeeSystemQty(CycleCount c) {
        return !Boolean.TRUE.equals(c.getBlind()) || CurrentUser.require().permissions().contains("COUNT_MANAGE");
    }

    // ---------- lifecycle

    public CycleCount create(CountRequest req) {
        CurrentUser.requireWarehouse(req.warehouseId());
        if (req.zoneId() != null) {
            Zone z = zones.findById(req.zoneId()).orElseThrow(() -> ApiException.notFound("zone", req.zoneId()));
            if (!z.getWarehouseId().equals(req.warehouseId())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.zoneOtherWarehouse", z.getCode(), req.warehouseId()));
            }
        }
        if (req.locationId() != null) {
            Location l = locations.findById(req.locationId()).orElseThrow(() -> ApiException.notFound("location", req.locationId()));
            if (!l.getWarehouseId().equals(req.warehouseId())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.locationOtherWarehouse", l.getCode(), req.warehouseId()));
            }
        }
        if (req.productId() != null && !products.existsById(req.productId())) {
            throw ApiException.notFound("product", req.productId());
        }
        CycleCount c = new CycleCount();
        c.setCountNo(numbers.next("KK"));
        c.setWarehouseId(req.warehouseId());
        c.setCountType(req.countType());
        c.setBlind(req.blind() != null ? req.blind() : settings.flag(SettingsService.COUNT_BLIND_DEFAULT, req.warehouseId(), true));
        c.setStatus(CycleCountStatus.DRAFT);
        c.setZoneId(req.zoneId());
        c.setLocationId(req.locationId());
        c.setProductId(req.productId());
        c.setAbcClass(req.abcClass());
        c.setMaxLocations(req.maxLocations());
        c.setScheduledDate(req.scheduledDate());
        c.setNote(req.note());
        return counts.saveAndFlush(c);
    }

    /**
     * DRAFT → IN_PROGRESS: picks the bins in scope, snapshots their books into lines and creates one COUNT task
     * per bin. Bins already in another open count are skipped, so two counts never compete for one bin.
     */
    public CycleCount start(Long id, Long version) {
        CycleCount c = lockedOpen(id, version, CycleCountStatus.DRAFT);
        List<Long> bins = binsInScope(c);
        if (bins.isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.countNoLocations"));
        }
        Instant now = Instant.now();
        c.setStartedAt(now);
        c.setStatus(CycleCountStatus.IN_PROGRESS);
        for (Long bin : bins) {
            jdbc.query("""
                    select product_id, lot_id, sum(qty_on_hand) from inventory_balances
                    where location_id = ? and qty_on_hand > 0 and (?::bigint is null or product_id = ?::bigint)
                    group by product_id, lot_id""", rs -> {
                CycleCountLine l = new CycleCountLine();
                l.setCycleCountId(c.getId());
                l.setLocationId(bin);
                l.setProductId(rs.getLong(1));
                l.setLotId((Long) rs.getObject(2));
                l.setSystemQty(rs.getBigDecimal(3));
                l.setStatus(CycleCountLineStatus.PENDING);
                l.setRecountNo(0);
                lines.save(l);
            }, bin, c.getProductId(), c.getProductId());
            createTask(c, bin, c.getCountType() == CycleCountType.SPOT ? 3 : 6);
        }
        return c;
    }

    private List<Long> binsInScope(CycleCount c) {
        StringBuilder sql = new StringBuilder("""
                select l.id from locations l join zones z on z.id = l.zone_id
                where l.warehouse_id = ? and l.location_type <> 'DOCK'
                  and not exists (select 1 from tasks t join cycle_counts o on o.id = t.ref_id
                                  where t.ref_type = 'CYCLE_COUNT' and t.task_type = 'COUNT' and t.from_location_id = l.id
                                    and o.status in ('IN_PROGRESS', 'REVIEW') and o.id <> ?)
                """);
        List<Object> args = new ArrayList<>(List.of(c.getWarehouseId(), c.getId()));
        if (c.getLocationId() != null) {
            sql.append(" and l.id = ?");
            args.add(c.getLocationId());
        } else {
            // Without an explicit bin, transit areas (receiving, packing, shipping) are not counted
            sql.append(" and l.status = 'AVAILABLE' and z.zone_type not in ('RECEIVING', 'STAGING', 'SHIPPING')");
        }
        if (c.getZoneId() != null) {
            sql.append(" and z.id = ?");
            args.add(c.getZoneId());
        }
        if (c.getProductId() != null) {
            sql.append(" and exists (select 1 from inventory_balances b where b.location_id = l.id and b.product_id = ? and b.qty_on_hand > 0)");
            args.add(c.getProductId());
        }
        if (c.getAbcClass() != null) {
            sql.append("\n").append("""
                     and exists (select 1 from inventory_balances b join product_abc a on a.product_id = b.product_id
                                   and a.warehouse_id = b.warehouse_id
                                 where b.location_id = l.id and b.qty_on_hand > 0
                                   and coalesce(a.override_class, a.abc_class) = ?)""");
            args.add(c.getAbcClass().name());
        }
        // Cycle counting: bins counted longest ago (or never) first
        sql.append("\n").append("""
                 order by (select max(x.counted_at) from cycle_count_lines x join cycle_counts o on o.id = x.cycle_count_id
                           where x.location_id = l.id and o.status = 'COMPLETED') nulls first, l.pick_sequence nulls last, l.code""");
        if (c.getMaxLocations() != null) {
            sql.append(" limit ").append(c.getMaxLocations());
        }
        return jdbc.queryForList(sql.toString(), Long.class, args.toArray());
    }

    private void createTask(CycleCount c, Long bin, int priority) {
        WarehouseTask t = new WarehouseTask();
        t.setTaskNo(numbers.next("TS"));
        t.setWarehouseId(c.getWarehouseId());
        t.setTaskType(TaskType.COUNT);
        t.setStatus(WarehouseTaskStatus.PENDING);
        t.setPriority((short) priority);
        t.setProductId(c.getProductId());
        t.setFromLocationId(bin);
        t.setQty(BigDecimal.ONE);
        t.setDoneQty(BigDecimal.ZERO);
        t.setRefType(REF_TYPE);
        t.setRefId(c.getId());
        tasks.save(t);
    }

    /**
     * Records a count for one bin / product / lot. SET replaces the counted quantity, ADD adds to it (scanning
     * cases one by one). Goods found that the books did not expect get a new line with system quantity 0.
     */
    public CountLineView count(Long id, CountEntry e) {
        CycleCount c = lockedOpen(id, null, CycleCountStatus.IN_PROGRESS);
        WarehouseTask task = openTask(c, e.locationId());
        Product p = products.findById(e.productId()).orElseThrow(() -> ApiException.notFound("product", e.productId()));
        Long lotId = resolveLot(p, e.lotId(), e.lotNo());
        CycleCountLine line = lines.findOne(Specs.<CycleCountLine>eq("cycleCountId", c.getId())
                .and(Specs.eq("locationId", e.locationId())).and(Specs.eq("productId", p.getId()))
                .and((r, q, cb) -> lotId == null ? cb.isNull(r.get("lotId")) : cb.equal(r.get("lotId"), lotId))).orElse(null);
        if (line == null) {
            if (c.getProductId() != null && !c.getProductId().equals(p.getId())) {
                throw new ApiException(ErrorCode.WRONG_PRODUCT, p.getSku(), c.getCountNo());
            }
            line = new CycleCountLine();
            line.setCycleCountId(c.getId());
            line.setLocationId(e.locationId());
            line.setProductId(p.getId());
            line.setLotId(lotId);
            // The books at snapshot time: what is there now minus what moved in since
            line.setSystemQty(onHand(e.locationId(), p.getId(), lotId).subtract(movedSince(c, e.locationId(), p.getId(), lotId, Instant.now())));
            line.setStatus(CycleCountLineStatus.PENDING);
            line.setRecountNo(0);
        }
        BigDecimal base = e.mode() == CountMode.ADD && line.getStatus() == CycleCountLineStatus.COUNTED && line.getCountedQty() != null
                ? line.getCountedQty() : BigDecimal.ZERO;
        Instant now = Instant.now();
        line.setCountedQty(base.add(e.qty()));
        line.setCountedBy(CurrentUser.require().id());
        line.setCountedAt(now);
        line.setStatus(CycleCountLineStatus.COUNTED);
        line.setDiffQty(line.getCountedQty().subtract(expected(c, line, now)));
        lines.saveAndFlush(line);
        if (task.getStatus() == WarehouseTaskStatus.PENDING || task.getStatus() == WarehouseTaskStatus.ASSIGNED) {
            task.setStatus(WarehouseTaskStatus.IN_PROGRESS);
            task.setAssignedTo(CurrentUser.require().id());
            task.setStartedAt(now);
        }
        Long lineId = line.getId();
        return lineViews(c, e.locationId(), !Boolean.TRUE.equals(c.getBlind())).stream().filter(v -> v.id().equals(lineId)).findFirst().orElseThrow();
    }

    /**
     * Finishes a bin: lines nobody counted are recorded as 0 (the goods were not found), and the bin's COUNT task
     * is closed.
     */
    public CountView closeLocation(Long id, Long locationId) {
        CycleCount c = lockedOpen(id, null, CycleCountStatus.IN_PROGRESS);
        WarehouseTask task = openTask(c, locationId);
        Instant now = Instant.now();
        for (CycleCountLine l : lines.findAll(Specs.<CycleCountLine>eq("cycleCountId", c.getId()).and(Specs.eq("locationId", locationId)))) {
            if (l.getStatus() != CycleCountLineStatus.COUNTED) {
                l.setCountedQty(BigDecimal.ZERO);
                l.setCountedBy(CurrentUser.require().id());
                l.setCountedAt(now);
                l.setStatus(CycleCountLineStatus.COUNTED);
                l.setDiffQty(BigDecimal.ZERO.subtract(expected(c, l, now)));
            }
        }
        task.setStatus(WarehouseTaskStatus.DONE);
        task.setDoneQty(BigDecimal.ONE);
        task.setAssignedTo(task.getAssignedTo() == null ? CurrentUser.require().id() : task.getAssignedTo());
        task.setStartedAt(task.getStartedAt() == null ? now : task.getStartedAt());
        task.setCompletedAt(now);
        lines.flush();
        return view(id);
    }

    /** IN_PROGRESS → REVIEW once every bin is closed. */
    public CycleCount submit(Long id, Long version) {
        CycleCount c = lockedOpen(id, version, CycleCountStatus.IN_PROGRESS);
        long open = tasks.count(Specs.<WarehouseTask>eq("refType", REF_TYPE).and(Specs.eq("refId", c.getId()))
                .and((r, q, cb) -> r.get("status").in(OPEN_TASK)));
        if (open > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.countLocationsOpen", open));
        }
        c.setStatus(CycleCountStatus.REVIEW);
        return c;
    }

    /** Sends lines back for counting by someone else; the count returns to IN_PROGRESS with new COUNT tasks. */
    public CycleCount recount(Long id, List<Long> lineIds) {
        CycleCount c = get(id);
        lockedOpen(id, null, c.getStatus() == CycleCountStatus.REVIEW ? CycleCountStatus.REVIEW : CycleCountStatus.IN_PROGRESS);
        List<CycleCountLine> picked = lines.findAllById(lineIds);
        if (picked.isEmpty() || picked.stream().anyMatch(l -> !l.getCycleCountId().equals(c.getId()))) {
            throw ApiException.notFound("countLine", lineIds);
        }
        Map<Long, Boolean> bins = new LinkedHashMap<>();
        for (CycleCountLine l : picked) {
            l.setStatus(CycleCountLineStatus.RECOUNT);
            l.setRecountNo(l.getRecountNo() + 1);
            l.setCountedQty(null);
            l.setDiffQty(null);
            bins.put(l.getLocationId(), true);
        }
        for (Long bin : bins.keySet()) {
            boolean hasOpen = tasks.exists(Specs.<WarehouseTask>eq("refType", REF_TYPE).and(Specs.eq("refId", c.getId()))
                    .and(Specs.eq("fromLocationId", bin)).and((r, q, cb) -> r.get("status").in(OPEN_TASK)));
            if (!hasOpen) {
                createTask(c, bin, 3);
            }
        }
        c.setStatus(CycleCountStatus.IN_PROGRESS);
        return c;
    }

    /**
     * REVIEW → COMPLETED. Differences become a COUNT_DIFF adjustment: lines within {count.autoApproveQty} are
     * posted at once, the rest wait for approval. Stock put on HOLD after a short pick that the count found
     * again is released back to AVAILABLE.
     */
    public CycleCount complete(Long id, Long version) {
        CycleCount c = lockedOpen(id, version, CycleCountStatus.REVIEW);
        BigDecimal autoQty = settings.number(SettingsService.COUNT_AUTO_APPROVE_QTY, c.getWarehouseId(), BigDecimal.ZERO);
        List<StockAdjustmentService.Draft> auto = new ArrayList<>();
        List<StockAdjustmentService.Draft> review = new ArrayList<>();
        em.flush();
        List<CycleCountLine> all = lines.findAll(Specs.<CycleCountLine>eq("cycleCountId", c.getId()), Sort.by("id"));
        for (CycleCountLine l : all) {
            BigDecimal diff = l.getDiffQty() == null ? BigDecimal.ZERO : l.getDiffQty();
            BigDecimal loss = diff.signum() < 0 ? diff.negate() : BigDecimal.ZERO;
            List<StockAdjustmentService.Draft> target = diff.abs().compareTo(autoQty) <= 0 ? auto : review;
            if (diff.signum() > 0) {
                BigDecimal now = qty(l, StockStatus.AVAILABLE);
                target.add(new StockAdjustmentService.Draft(l.getLocationId(), l.getProductId(), l.getLotId(), StockStatus.AVAILABLE,
                        now, now.add(diff)));
            } else if (loss.signum() > 0) {
                BigDecimal left = loss;
                for (StockStatus s : LOSS_ORDER) {
                    if (left.signum() == 0) {
                        break;
                    }
                    BigDecimal free = s == StockStatus.AVAILABLE ? free(l) : qty(l, s);
                    BigDecimal take = left.min(free);
                    if (take.signum() > 0) {
                        BigDecimal before = qty(l, s);
                        target.add(new StockAdjustmentService.Draft(l.getLocationId(), l.getProductId(), l.getLotId(), s, before,
                                before.subtract(take)));
                        left = left.subtract(take);
                    }
                }
                if (left.signum() > 0) {
                    // Reserved stock cannot be written off: the manager releases the reservation, then adjusts by hand
                    throw new ApiException(ErrorCode.INSUFFICIENT_STOCK, products.findById(l.getProductId()).map(Product::getSku).orElse(""),
                            left, BigDecimal.ZERO);
                }
            }
            // The count saw the goods: held stock beyond the loss is sellable again
            BigDecimal held = qty(l, StockStatus.HOLD);
            BigDecimal release = held.subtract(loss.min(held));
            if (release.signum() > 0) {
                StockKey key = new StockKey(c.getWarehouseId(), l.getLocationId(), l.getProductId(), l.getLotId(), StockStatus.HOLD);
                inventory.move(key, key.withStatus(StockStatus.AVAILABLE), release, false, TxnType.STATUS_CHANGE,
                        new DocRef(REF_TYPE, c.getId(), l.getId(), "COUNT_CONFIRMED"));
            }
        }
        if (!auto.isEmpty()) {
            adjust.createFromCount(c.getWarehouseId(), c.getId(), c.getCountNo(), auto, true);
        }
        if (!review.isEmpty()) {
            adjust.createFromCount(c.getWarehouseId(), c.getId(), c.getCountNo(), review, false);
        }
        c.setStatus(CycleCountStatus.COMPLETED);
        c.setCompletedAt(Instant.now());
        return c;
    }

    public CycleCount cancel(Long id, Long version) {
        CycleCount c = get(id);
        if (c.getStatus() == CycleCountStatus.COMPLETED || c.getStatus() == CycleCountStatus.CANCELLED) {
            throw wrongStatus(c);
        }
        lockedOpen(id, version, c.getStatus());
        for (WarehouseTask t : tasks.findAll(Specs.<WarehouseTask>eq("refType", REF_TYPE).and(Specs.eq("refId", c.getId()))
                .and((r, q, cb) -> r.get("status").in(OPEN_TASK)))) {
            t.setStatus(WarehouseTaskStatus.CANCELLED);
        }
        c.setStatus(CycleCountStatus.CANCELLED);
        return c;
    }

    /**
     * Spot count of one bin and product right after a short pick (design doc 8.7). Started at once so the
     * COUNT task lands in the queue with high priority.
     */
    public CycleCount spotAfterShortPick(Long warehouseId, Long locationId, Long productId, String note) {
        CycleCount c = new CycleCount();
        c.setCountNo(numbers.next("KK"));
        c.setWarehouseId(warehouseId);
        c.setCountType(CycleCountType.SPOT);
        c.setBlind(true);
        c.setStatus(CycleCountStatus.DRAFT);
        c.setLocationId(locationId);
        c.setProductId(productId);
        c.setNote(note);
        counts.saveAndFlush(c);
        if (binsInScope(c).isEmpty()) {
            // The bin is already being counted by another open count, which will settle it
            c.setStatus(CycleCountStatus.CANCELLED);
            return c;
        }
        return start(c.getId(), null);
    }

    // ---------- helpers

    /** Book quantity expected at the bin when the line was counted: snapshot plus net movements since. */
    private BigDecimal expected(CycleCount c, CycleCountLine l, Instant at) {
        return l.getSystemQty().add(movedSince(c, l.getLocationId(), l.getProductId(), l.getLotId(), at));
    }

    private BigDecimal movedSince(CycleCount c, Long locationId, Long productId, Long lotId, Instant until) {
        em.flush();
        BigDecimal v = jdbc.queryForObject("""
                select coalesce(sum(case when to_location_id = ? then qty else 0 end)
                              - sum(case when from_location_id = ? then qty else 0 end), 0)
                from inventory_transactions
                where product_id = ? and lot_id is not distinct from ? and performed_at > ? and performed_at <= ?
                  and (from_location_id = ? or to_location_id = ?)""", BigDecimal.class, locationId, locationId, productId, lotId,
                Timestamp.from(c.getStartedAt()), Timestamp.from(until), locationId, locationId);
        return v == null ? BigDecimal.ZERO : v;
    }

    private BigDecimal onHand(Long locationId, Long productId, Long lotId) {
        em.flush();
        BigDecimal v = jdbc.queryForObject("""
                select coalesce(sum(qty_on_hand), 0) from inventory_balances
                where location_id = ? and product_id = ? and lot_id is not distinct from ?""", BigDecimal.class, locationId, productId, lotId);
        return v == null ? BigDecimal.ZERO : v;
    }

    private BigDecimal qty(CycleCountLine l, StockStatus s) {
        BigDecimal v = jdbc.queryForObject("""
                select coalesce(sum(qty_on_hand), 0) from inventory_balances
                where location_id = ? and product_id = ? and lot_id is not distinct from ? and status = ?""", BigDecimal.class,
                l.getLocationId(), l.getProductId(), l.getLotId(), s.name());
        return v == null ? BigDecimal.ZERO : v;
    }

    private BigDecimal free(CycleCountLine l) {
        BigDecimal v = jdbc.queryForObject("""
                select coalesce(sum(qty_on_hand - qty_reserved), 0) from inventory_balances
                where location_id = ? and product_id = ? and lot_id is not distinct from ? and status = 'AVAILABLE'""",
                BigDecimal.class, l.getLocationId(), l.getProductId(), l.getLotId());
        return v == null ? BigDecimal.ZERO : v;
    }

    private Long resolveLot(Product p, Long lotId, String lotNo) {
        if (lotId != null) {
            Long owner = jdbc.query("select product_id from lots where id = ?", rs -> rs.next() ? rs.getLong(1) : null, lotId);
            if (!p.getId().equals(owner)) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lotOtherProduct", lotId, p.getSku()));
            }
            return lotId;
        }
        if (lotNo != null && !lotNo.isBlank()) {
            Long found = jdbc.query("select id from lots where product_id = ? and lot_no = ?", rs -> rs.next() ? rs.getLong(1) : null,
                    p.getId(), lotNo.trim());
            if (found == null) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lotNotFound", lotNo.trim(), p.getSku()));
            }
            return found;
        }
        if (Boolean.TRUE.equals(p.getTrackLot())) {
            throw new ApiException(ErrorCode.LOT_REQUIRED, p.getSku());
        }
        return null;
    }

    private WarehouseTask openTask(CycleCount c, Long locationId) {
        return tasks.findAll(Specs.<WarehouseTask>eq("refType", REF_TYPE).and(Specs.eq("refId", c.getId()))
                        .and(Specs.eq("fromLocationId", locationId)).and((r, q, cb) -> r.get("status").in(OPEN_TASK)), Sort.by("id"))
                .stream().findFirst().orElseThrow(() -> new ApiException(ErrorCode.INVALID_STATE,
                        messages.get("state.countLocationNotOpen", locations.findById(locationId).map(Location::getCode).orElse("?"))));
    }

    private CycleCount get(Long id) {
        CycleCount c = counts.findById(id).orElseThrow(() -> ApiException.notFound("cycleCount", id));
        CurrentUser.requireWarehouse(c.getWarehouseId());
        return c;
    }

    /** Loads the count with a row lock (counting from several PDAs at once), checking version and status. */
    private CycleCount lockedOpen(Long id, Long version, CycleCountStatus expected) {
        CycleCount c = get(id);
        em.lock(c, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        em.refresh(c);
        Versions.check(version, c.getVersion());
        if (c.getStatus() != expected) {
            throw wrongStatus(c);
        }
        return c;
    }

    private ApiException wrongStatus(CycleCount c) {
        return new ApiException(ErrorCode.INVALID_STATE, messages.get("state.orderStatus", c.getCountNo(), c.getStatus()));
    }
}

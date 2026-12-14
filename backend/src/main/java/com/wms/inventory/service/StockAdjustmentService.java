package com.wms.inventory.service;

import com.wms.masterdata.service.OwnerService;
import com.wms.realtime.NotificationService;
import com.wms.auth.service.AuthenticatedUser;
import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.common.web.Versions;
import com.wms.inventory.domain.AdjustmentReason;
import com.wms.inventory.domain.StockAdjustment;
import com.wms.inventory.domain.StockAdjustmentLine;
import com.wms.inventory.domain.StockAdjustmentStatus;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.repository.StockAdjustmentLineRepository;
import com.wms.inventory.repository.StockAdjustmentRepository;
import com.wms.inventory.web.CountDtos.AdjustmentLineRequest;
import com.wms.inventory.web.CountDtos.AdjustmentLineView;
import com.wms.inventory.web.CountDtos.AdjustmentRequest;
import com.wms.inventory.web.CountDtos.AdjustmentSummary;
import com.wms.inventory.web.CountDtos.AdjustmentView;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.ProductRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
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
 * Stock adjustments (design doc 8.10): a document of corrected quantities per stock row that changes the books
 * only when someone other than its author approves it. Approval posts ADJUST_IN / ADJUST_OUT through
 * InventoryService, so the ledger explains every change.
 */
@Service
@Transactional
public class StockAdjustmentService {

    private final OwnerService owners;

    private final NotificationService notifications;

    public static final String REF_TYPE = "STOCK_ADJUSTMENT";

    /** A line computed by the count module: the row's quantity before and after. */
    public record Draft(Long locationId, Long productId, Long lotId, StockStatus status, BigDecimal before, BigDecimal after) {
    }

    private final StockAdjustmentRepository adjustments;
    private final StockAdjustmentLineRepository lines;
    private final InventoryService inventory;
    private final LocationRepository locations;
    private final ProductRepository products;
    private final DocumentNumberService numbers;
    private final Messages messages;
    private final JdbcTemplate jdbc;
    private final EntityManager em;

    public StockAdjustmentService(OwnerService owners, StockAdjustmentRepository adjustments, StockAdjustmentLineRepository lines,
                                  InventoryService inventory, LocationRepository locations, ProductRepository products,
                                  DocumentNumberService numbers, Messages messages, JdbcTemplate jdbc, EntityManager em,
            NotificationService notifications) {
        this.owners = owners;
        this.notifications = notifications;
        this.adjustments = adjustments;
        this.lines = lines;
        this.inventory = inventory;
        this.locations = locations;
        this.products = products;
        this.numbers = numbers;
        this.messages = messages;
        this.jdbc = jdbc;
        this.em = em;
    }

    // ---------- queries

    @Transactional(readOnly = true)
    public Page<AdjustmentSummary> search(Long warehouseId, Long ownerId, StockAdjustmentStatus status, AdjustmentReason reason, String q,
                                          Pageable pageable) {
        Specification<StockAdjustment> spec = Specs.<StockAdjustment>eq("status", status).and(Specs.eq("ownerId", ownerId)).and(Specs.eq("reasonCode", reason))
                .and(Specs.search(q, "adjNo", "note"));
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
        return adjustments.findAll(spec, pageable).map(a -> {
            Map<String, Object> m = jdbc.queryForMap("""
                    select count(*) n, coalesce(sum(qty_diff) filter (where qty_diff > 0), 0) qin,
                           coalesce(-sum(qty_diff) filter (where qty_diff < 0), 0) qout
                    from stock_adjustment_lines where adjustment_id = ?""", a.getId());
            return new AdjustmentSummary(a.getId(), a.getAdjNo(), a.getWarehouseId(), a.getReasonCode(), a.getStatus(),
                    a.getCycleCountId(), countNo(a.getCycleCountId()), ((Number) m.get("n")).longValue(), (BigDecimal) m.get("qin"),
                    (BigDecimal) m.get("qout"), userName(a.getCreatedBy()), a.getCreatedAt(), a.getOwnerId(), owners.code(a.getOwnerId()));
        });
    }

    @Transactional(readOnly = true)
    public AdjustmentView view(Long id) {
        StockAdjustment a = get(id);
        List<AdjustmentLineView> ls = jdbc.query("""
                select x.id, x.location_id, l.code, x.product_id, p.sku, p.name, x.lot_id, t.lot_no, x.status,
                       x.qty_before, x.qty_after, x.qty_diff
                from stock_adjustment_lines x
                join locations l on l.id = x.location_id
                join products p on p.id = x.product_id
                left join lots t on t.id = x.lot_id
                where x.adjustment_id = ? order by x.id""", (rs, n) -> new AdjustmentLineView(rs.getLong(1), rs.getLong(2),
                rs.getString(3), rs.getLong(4), rs.getString(5), rs.getString(6), (Long) rs.getObject(7), rs.getString(8),
                StockStatus.valueOf(rs.getString(9)), rs.getBigDecimal(10), rs.getBigDecimal(11), rs.getBigDecimal(12)), id);
        AuthenticatedUser me = CurrentUser.require();
        boolean canApprove = a.getStatus() == StockAdjustmentStatus.PENDING_APPROVAL && me.permissions().contains("ADJUST_APPROVE")
                && !me.id().equals(a.getCreatedBy());
        return new AdjustmentView(a.getId(), a.getAdjNo(), a.getWarehouseId(), a.getReasonCode(), a.getStatus(), a.getCycleCountId(),
                countNo(a.getCycleCountId()), a.getNote(), a.getRejectReason(), a.getCreatedBy(), userName(a.getCreatedBy()),
                a.getCreatedAt(), a.getApprovedBy(), userName(a.getApprovedBy()), a.getApprovedAt(), canApprove, ls, a.getVersion(), a.getOwnerId(), owners.code(a.getOwnerId()));
    }

    // ---------- manual adjustments

    public StockAdjustment save(Long id, AdjustmentRequest req) {
        CurrentUser.requireWarehouse(req.warehouseId());
        if (req.reasonCode() == AdjustmentReason.COUNT_DIFF) {
            // Count differences only come from a completed count, so the audit trail always leads to the count
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.countDiffManual"));
        }
        StockAdjustment a;
        if (id == null) {
            a = new StockAdjustment();
            a.setAdjNo(numbers.next("DC"));
            a.setStatus(StockAdjustmentStatus.DRAFT);
        } else {
            a = locked(id, req.version(), StockAdjustmentStatus.DRAFT);
            if (!a.getWarehouseId().equals(req.warehouseId())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.ruleOtherWarehouse"));
            }
            lines.deleteAll(lines.findAll(Specs.<StockAdjustmentLine>eq("adjustmentId", id)));
            lines.flush();
        }
        a.setOwnerId(owners.ownerOf(req.lines().stream().map(AdjustmentLineRequest::productId).toList(), req.ownerId()));
        a.setWarehouseId(req.warehouseId());
        a.setReasonCode(req.reasonCode());
        a.setNote(req.note());
        adjustments.saveAndFlush(a);
        int changed = 0;
        for (AdjustmentLineRequest r : req.lines()) {
            Location l = locations.findById(r.locationId()).orElseThrow(() -> ApiException.notFound("location", r.locationId()));
            if (!l.getWarehouseId().equals(req.warehouseId())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.locationOtherWarehouse", l.getCode(), req.warehouseId()));
            }
            var p = products.findById(r.productId()).orElseThrow(() -> ApiException.notFound("product", r.productId()));
            if (r.lotId() == null && Boolean.TRUE.equals(p.getTrackLot())) {
                throw new ApiException(ErrorCode.LOT_REQUIRED, p.getSku());
            }
            StockStatus s = r.status() == null ? StockStatus.AVAILABLE : r.status();
            BigDecimal before = onHand(r.locationId(), r.productId(), r.lotId(), s);
            if (before.compareTo(r.qtyAfter()) != 0) {
                addLine(a, new Draft(r.locationId(), r.productId(), r.lotId(), s, before, r.qtyAfter()));
                changed++;
            }
        }
        if (changed == 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.adjustmentNoChange"));
        }
        return a;
    }

    /** Count differences: one COUNT_DIFF document per count and approval path; small ones are posted at once. */
    public void createFromCount(Long warehouseId, Long countId, String countNo, List<Draft> drafts, boolean autoApprove) {
        // A count may cover bins holding several owners' goods: each owner gets its own adjustment document
        Map<Long, Long> ownerOf = owners.ownersOf(drafts.stream().map(Draft::productId).distinct().toList());
        Map<Long, List<Draft>> byOwner = new java.util.TreeMap<>();
        drafts.forEach(d -> byOwner.computeIfAbsent(ownerOf.get(d.productId()), k -> new ArrayList<>()).add(d));
        byOwner.forEach((owner, ds) -> createFromCount(warehouseId, owner, countId, countNo, ds, autoApprove));
    }

    private void createFromCount(Long warehouseId, Long ownerId, Long countId, String countNo, List<Draft> drafts, boolean autoApprove) {
        StockAdjustment a = new StockAdjustment();
        a.setOwnerId(ownerId);
        a.setAdjNo(numbers.next("DC"));
        a.setWarehouseId(warehouseId);
        a.setReasonCode(AdjustmentReason.COUNT_DIFF);
        a.setCycleCountId(countId);
        a.setStatus(StockAdjustmentStatus.PENDING_APPROVAL);
        a.setNote(messages.get(autoApprove ? "state.countAutoApproved" : "state.countAdjustment", countNo));
        adjustments.saveAndFlush(a);
        drafts.forEach(d -> addLine(a, d));
        if (autoApprove) {
            post(a);
        } else {
            askApproval(a);
        }
    }

    private void addLine(StockAdjustment a, Draft d) {
        StockAdjustmentLine l = new StockAdjustmentLine();
        l.setAdjustmentId(a.getId());
        l.setLocationId(d.locationId());
        l.setProductId(d.productId());
        l.setLotId(d.lotId());
        l.setStatus(d.status());
        l.setQtyBefore(d.before());
        l.setQtyAfter(d.after());
        l.setQtyDiff(d.after().subtract(d.before()));
        lines.save(l);
    }

    public StockAdjustment submit(Long id, Long version) {
        StockAdjustment a = locked(id, version, StockAdjustmentStatus.DRAFT);
        a.setStatus(StockAdjustmentStatus.PENDING_APPROVAL);
        askApproval(a);
        return a;
    }

    public void delete(Long id, Long version) {
        StockAdjustment a = locked(id, version, StockAdjustmentStatus.DRAFT);
        lines.deleteAll(lines.findAll(Specs.<StockAdjustmentLine>eq("adjustmentId", id)));
        adjustments.delete(a);
    }

    /** PENDING_APPROVAL → APPROVED: posts every line; the approver must not be the author. */
    public StockAdjustment approve(Long id, Long version) {
        StockAdjustment a = locked(id, version, StockAdjustmentStatus.PENDING_APPROVAL);
        if (CurrentUser.require().id().equals(a.getCreatedBy())) {
            throw new ApiException(ErrorCode.APPROVAL_SELF, a.getAdjNo());
        }
        post(a);
        notifications.notify(a.getCreatedBy(), a.getWarehouseId(), NotificationService.ADJUSTMENT_APPROVED,
                java.util.Map.of("adjNo", a.getAdjNo()), link(a));
        return a;
    }

    public StockAdjustment reject(Long id, Long version, String reason) {
        StockAdjustment a = locked(id, version, StockAdjustmentStatus.PENDING_APPROVAL);
        a.setStatus(StockAdjustmentStatus.REJECTED);
        a.setRejectReason(reason.trim());
        a.setApprovedBy(CurrentUser.require().id());
        a.setApprovedAt(Instant.now());
        notifications.notify(a.getCreatedBy(), a.getWarehouseId(), NotificationService.ADJUSTMENT_REJECTED,
                java.util.Map.of("adjNo", a.getAdjNo(), "reason", a.getRejectReason()), link(a));
        return a;
    }

    /** Everyone who may approve in the warehouse is told a document waits for them (design doc 8.22). */
    private void askApproval(StockAdjustment a) {
        notifications.notifyPermission(a.getWarehouseId(), "ADJUST_APPROVE", NotificationService.ADJUSTMENT_PENDING,
                java.util.Map.of("adjNo", a.getAdjNo()), link(a));
    }

    private static String link(StockAdjustment a) {
        return "/inventory/adjustments/" + a.getId();
    }

    /**
     * Posts the lines as stock movements. The difference is applied as approved (not re-derived from the books),
     * so stock that moved after the count is not written off by mistake; qty_before / qty_after are refreshed to
     * what the row really held at posting time.
     */
    private void post(StockAdjustment a) {
        DocRef base = new DocRef(REF_TYPE, a.getId(), null, a.getReasonCode().name());
        for (StockAdjustmentLine l : lines.findAll(Specs.<StockAdjustmentLine>eq("adjustmentId", a.getId()), Sort.by("id"))) {
            StockKey key = new StockKey(a.getWarehouseId(), l.getLocationId(), l.getProductId(), l.getLotId(), l.getStatus());
            DocRef ref = new DocRef(base.refType(), base.refId(), l.getId(), base.reasonCode());
            BigDecimal before = onHand(l.getLocationId(), l.getProductId(), l.getLotId(), l.getStatus());
            if (l.getQtyDiff().signum() > 0) {
                inventory.receive(key, l.getQtyDiff(), TxnType.ADJUST_IN, ref);
            } else if (l.getQtyDiff().signum() < 0) {
                inventory.issue(key, l.getQtyDiff().negate(), false, TxnType.ADJUST_OUT, ref);
            }
            l.setQtyBefore(before);
            l.setQtyAfter(before.add(l.getQtyDiff()));
        }
        a.setStatus(StockAdjustmentStatus.APPROVED);
        a.setApprovedBy(CurrentUser.require().id());
        a.setApprovedAt(Instant.now());
    }

    // ---------- helpers

    private BigDecimal onHand(Long locationId, Long productId, Long lotId, StockStatus s) {
        em.flush();
        BigDecimal v = jdbc.queryForObject("""
                select coalesce(sum(qty_on_hand), 0) from inventory_balances
                where location_id = ? and product_id = ? and lot_id is not distinct from ? and status = ?""",
                BigDecimal.class, locationId, productId, lotId, s.name());
        return v == null ? BigDecimal.ZERO : v;
    }

    private String countNo(Long countId) {
        return countId == null ? null
                : jdbc.query("select count_no from cycle_counts where id = ?", rs -> rs.next() ? rs.getString(1) : null, countId);
    }

    private String userName(Long userId) {
        return userId == null ? null
                : jdbc.query("select full_name from users where id = ?", rs -> rs.next() ? rs.getString(1) : null, userId);
    }

    private StockAdjustment get(Long id) {
        StockAdjustment a = adjustments.findById(id).orElseThrow(() -> ApiException.notFound("adjustment", id));
        CurrentUser.requireWarehouse(a.getWarehouseId());
        return a;
    }

    private StockAdjustment locked(Long id, Long version, StockAdjustmentStatus expected) {
        StockAdjustment a = get(id);
        em.lock(a, LockModeType.PESSIMISTIC_WRITE);
        em.refresh(a);
        Versions.check(version, a.getVersion());
        if (a.getStatus() != expected) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.orderStatus", a.getAdjNo(), a.getStatus()));
        }
        return a;
    }
}

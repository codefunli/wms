package com.wms.inventory.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.common.web.PageResponse;
import com.wms.inventory.domain.LpnStatus;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.masterdata.domain.ZoneType;
import com.wms.system.service.AuditService;
import com.wms.task.web.TaskDtos.ConfirmRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * License plates (design doc 8.26). An LPN is a pallet or case with a printed code; it records what it holds and
 * where it is, on top of the stock per location. Goods are received into an LPN, the LPN is put away or moved with
 * one scan of its code and one of the destination, and LpnTracker trims the contents whenever stock leaves the
 * location by any other flow.
 */
@Service
@Transactional
public class LpnService {

    public static final String REF_TYPE = "LPN";
    private static final int MAX_NEW = 200;

    public record ContentView(Long productId, String sku, String productName, String uomCode, Long lotId, String lotNo,
                              java.time.LocalDate expiryDate, BigDecimal qty) {
    }

    public record PutawayView(Long taskId, String taskNo, String status, BigDecimal qty, String suggestedLocationCode) {
    }

    public record LpnView(Long id, String lpnNo, Long warehouseId, String warehouseCode, Long locationId, String locationCode,
                          LpnStatus status, BigDecimal totalQty, List<ContentView> contents, List<PutawayView> putaway,
                          boolean receiving, Instant createdAt, Instant updatedAt, Long version) {
    }

    public record LpnRow(Long id, String lpnNo, String locationCode, LpnStatus status, long productCount, BigDecimal totalQty,
                         String firstSku, Instant updatedAt) {
    }

    private record Lpn(Long id, String lpnNo, Long warehouseId, Long locationId, LpnStatus status) {
    }

    private final JdbcTemplate jdbc;
    private final DocumentNumberService numbers;
    private final InventoryService inventory;
    private final com.wms.task.service.TaskService tasks;
    private final LpnTracker tracker;
    private final Messages messages;
    private final AuditService audit;

    /** Part of a pallet to take: one product / lot and its quantity. */
    public record TransferItem(Long productId, Long lotId, BigDecimal qty) {
    }

    public record TransferResult(LpnView from, LpnView to) {
    }

    public LpnService(JdbcTemplate jdbc, DocumentNumberService numbers, InventoryService inventory,
                      @Lazy com.wms.task.service.TaskService tasks, LpnTracker tracker, Messages messages,
                      AuditService audit) {
        this.audit = audit;
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.inventory = inventory;
        this.tasks = tasks;
        this.tracker = tracker;
        this.messages = messages;
    }

    /** New codes for labels printed ahead (or the "new pallet" button on the receiving screen). */
    public List<LpnView> create(Long warehouseId, int count) {
        CurrentUser.requireWarehouse(warehouseId);
        if (count < 1 || count > MAX_NEW) {
            throw new ApiException(ErrorCode.BULK_LIMIT_EXCEEDED, count, MAX_NEW);
        }
        List<LpnView> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Long id = jdbc.queryForObject("""
                    insert into lpns (lpn_no, warehouse_id, status, created_by) values (?, ?, 'NEW', ?) returning id""",
                    Long.class, numbers.next("LP"), warehouseId, CurrentUser.idOrNull());
            out.add(view(id));
        }
        return out;
    }

    // ---------- receiving

    /**
     * Books a received quantity into an LPN at the dock. The LPN must exist in the warehouse (printed ahead or made
     * with "new pallet"); an unused or empty one is placed at the dock, an active one must already be there.
     */
    public Long receiveInto(String code, Long warehouseId, Long locationId, Long productId, Long lotId, BigDecimal qty) {
        Lpn l = byNo(warehouseId, code, true);
        if (l.status() == LpnStatus.ACTIVE && !locationId.equals(l.locationId())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnElsewhere", l.lpnNo(), locationCode(l.locationId())));
        }
        if (l.status() != LpnStatus.ACTIVE) {
            jdbc.update("update lpns set status = 'ACTIVE', location_id = ?, version = version + 1, updated_at = now(), updated_by = ? where id = ?",
                    locationId, CurrentUser.idOrNull(), l.id());
        }
        add(l.id(), productId, lotId, qty);
        return l.id();
    }

    /** A receipt line deleted before completion: its quantity leaves the LPN again. */
    public void takeOut(Long lpnId, Long productId, Long lotId, BigDecimal qty) {
        int n = jdbc.update("""
                update lpn_contents set qty = qty - ?, updated_at = now()
                where lpn_id = ? and product_id = ? and lot_id is not distinct from ? and qty > ?""", qty, lpnId, productId, lotId, qty);
        if (n == 0) {
            jdbc.update("delete from lpn_contents where lpn_id = ? and product_id = ? and lot_id is not distinct from ?", lpnId, productId, lotId);
        }
        tracker.emptyIfNothingLeft(lpnId);
    }

    private void add(Long lpnId, Long productId, Long lotId, BigDecimal qty) {
        int n = jdbc.update("""
                update lpn_contents set qty = qty + ?, updated_at = now()
                where lpn_id = ? and product_id = ? and lot_id is not distinct from ?""", qty, lpnId, productId, lotId);
        if (n == 0) {
            jdbc.update("insert into lpn_contents (lpn_id, product_id, lot_id, qty, created_by) values (?, ?, ?, ?, ?)",
                    lpnId, productId, lotId, qty, CurrentUser.idOrNull());
        }
    }

    // ---------- moving

    /**
     * Moves a whole LPN with one scan of the destination. An LPN waiting for putaway completes its putaway tasks
     * (same checks as task by task: zone for the stock status, capacity unless forced by a manager); otherwise its
     * contents are moved as they are. Goods reserved for an order cannot travel with the pallet.
     */
    public LpnView move(Long id, String locationCode, boolean force) {
        Lpn l = locked(id);
        if (l.status() != LpnStatus.ACTIVE) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnEmpty", l.lpnNo()));
        }
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from receipt_lines rl join receipts r on r.id = rl.receipt_id
                where rl.lpn_id = ? and r.status = 'IN_PROGRESS')""", Boolean.class, l.id()))) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnReceiving", l.lpnNo()));
        }
        String code = locationCode.trim().toUpperCase(Locale.ROOT);
        List<Map<String, Object>> loc = jdbc.queryForList("""
                select l.id, z.zone_type from locations l join zones z on z.id = l.zone_id where l.warehouse_id = ? and l.code = ?""",
                l.warehouseId(), code);
        if (loc.isEmpty()) {
            throw new ApiException(ErrorCode.BARCODE_NOT_FOUND, code);
        }
        Long to = (Long) loc.get(0).get("id");
        if (to.equals(l.locationId())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.sameStockKey"));
        }
        List<Map<String, Object>> open = jdbc.queryForList("""
                select id, version, qty - done_qty as left_qty from tasks
                where lpn_id = ? and task_type = 'PUTAWAY' and status in ('PENDING', 'IN_PROGRESS') order by id""", l.id());
        if (!open.isEmpty()) {
            for (Map<String, Object> t : open) {
                tasks.confirm((Long) t.get("id"), new ConfirmRequest((Long) t.get("version"), code, (BigDecimal) t.get("left_qty"), force, null, null, null));
            }
        } else {
            ZoneType zone = ZoneType.valueOf((String) loc.get(0).get("zone_type"));
            for (Map<String, Object> c : jdbc.queryForList("select product_id, lot_id, qty from lpn_contents where lpn_id = ? order by id", l.id())) {
                moveContent(l, (Long) c.get("product_id"), (Long) c.get("lot_id"), (BigDecimal) c.get("qty"), to, code, zone);
            }
        }
        jdbc.update("update lpns set location_id = ?, version = version + 1, updated_at = now(), updated_by = ? where id = ?",
                to, CurrentUser.idOrNull(), l.id());
        return view(l.id());
    }

    // ---------- merging and splitting

    /**
     * Moves goods from one pallet onto another in the same bin (design doc 8.26): no items = everything (merge),
     * some items = split. Stock does not move, only which pallet holds it, so reservations are untouched. The target
     * may be an active pallet in the same bin or an unused / empty label, which is placed in the bin. A pallet still
     * being received or waiting for putaway cannot take part. A source left with nothing becomes EMPTY.
     */
    public TransferResult transfer(Long id, String toCode, List<TransferItem> items) {
        Lpn from = locked(id);
        Lpn to = byNo(from.warehouseId(), toCode, true);
        if (to.id().equals(from.id())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnSame", from.lpnNo()));
        }
        if (from.status() != LpnStatus.ACTIVE) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnEmpty", from.lpnNo()));
        }
        if (to.status() == LpnStatus.ACTIVE && !to.locationId().equals(from.locationId())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnOtherLocation", to.lpnNo(), locationCode(to.locationId()),
                    locationCode(from.locationId())));
        }
        for (Lpn l : List.of(from, to)) {
            busy(l);
        }
        List<Map<String, Object>> contents = jdbc.queryForList(
                "select id, product_id, lot_id, qty from lpn_contents where lpn_id = ? order by id for update", from.id());
        List<TransferItem> take = new ArrayList<>();
        if (items == null || items.isEmpty()) {
            contents.forEach(c -> take.add(new TransferItem((Long) c.get("product_id"), (Long) c.get("lot_id"), (BigDecimal) c.get("qty"))));
        } else {
            Map<String, BigDecimal> asked = new LinkedHashMap<>();
            for (TransferItem it : items) {
                if (it.qty() == null || it.qty().signum() <= 0) {
                    throw new ApiException(ErrorCode.INVALID_QUANTITY, it.qty());
                }
                asked.merge(it.productId() + "/" + it.lotId(), it.qty(), BigDecimal::add);
            }
            for (Map.Entry<String, BigDecimal> e : asked.entrySet()) {
                String[] k = e.getKey().split("/");
                Long productId = Long.valueOf(k[0]);
                Long lotId = "null".equals(k[1]) ? null : Long.valueOf(k[1]);
                BigDecimal have = contents.stream().filter(c -> productId.equals(c.get("product_id")) && Objects.equals(lotId, c.get("lot_id")))
                        .map(c -> (BigDecimal) c.get("qty")).findFirst().orElse(BigDecimal.ZERO);
                if (have.compareTo(e.getValue()) < 0) {
                    String sku = jdbc.queryForObject("select sku from products where id = ?", String.class, productId);
                    throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnContentShort", from.lpnNo(), sku,
                            have.stripTrailingZeros().toPlainString(), e.getValue().stripTrailingZeros().toPlainString()));
                }
                take.add(new TransferItem(productId, lotId, e.getValue()));
            }
        }
        if (to.status() != LpnStatus.ACTIVE) {
            jdbc.update("update lpns set status = 'ACTIVE', location_id = ?, version = version + 1, updated_at = now(), updated_by = ? where id = ?",
                    from.locationId(), CurrentUser.idOrNull(), to.id());
        } else {
            jdbc.update("update lpns set version = version + 1, updated_at = now(), updated_by = ? where id = ?", CurrentUser.idOrNull(), to.id());
        }
        for (TransferItem it : take) {
            takeOut(from.id(), it.productId(), it.lotId(), it.qty());
            add(to.id(), it.productId(), it.lotId(), it.qty());
        }
        jdbc.update("update lpns set version = version + 1, updated_at = now(), updated_by = ? where id = ? and status = 'ACTIVE'",
                CurrentUser.idOrNull(), from.id());
        Map<String, Object> what = new LinkedHashMap<>();
        what.put("to", to.lpnNo());
        what.put("merge", items == null || items.isEmpty());
        what.put("items", take);
        audit.log("LPN_TRANSFER", "LPN", from.id(), null, what);
        return new TransferResult(view(from.id()), view(to.id()));
    }

    /** A pallet still being received or with open putaway tasks is handled as a whole until it is put away. */
    private void busy(Lpn l) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from receipt_lines rl join receipts r on r.id = rl.receipt_id
                where rl.lpn_id = ? and r.status = 'IN_PROGRESS')""", Boolean.class, l.id()))) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnReceiving", l.lpnNo()));
        }
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from tasks where lpn_id = ? and task_type = 'PUTAWAY' and status in ('PENDING', 'ASSIGNED', 'IN_PROGRESS'))""",
                Boolean.class, l.id()))) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnPutawayOpen", l.lpnNo()));
        }
    }

    private void moveContent(Lpn l, Long productId, Long lotId, BigDecimal qty, Long to, String toCode, ZoneType zone) {
        BigDecimal left = qty;
        // Available stock first, then the other statuses; reserved quantities stay where they are
        for (Map<String, Object> b : jdbc.queryForList("""
                select status, qty_on_hand - qty_reserved as free from inventory_balances
                where location_id = ? and product_id = ? and lot_id is not distinct from ? and qty_on_hand - qty_reserved > 0
                order by case status when 'AVAILABLE' then 0 else 1 end, status""", l.locationId(), productId, lotId)) {
            if (left.signum() == 0) {
                break;
            }
            StockStatus status = StockStatus.valueOf((String) b.get("status"));
            if (!PutawayService.zonesFor(status).contains(zone)) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.wrongZoneForStatus", status, toCode, zone));
            }
            BigDecimal take = left.min((BigDecimal) b.get("free"));
            StockKey from = new StockKey(l.warehouseId(), l.locationId(), productId, lotId, status);
            inventory.move(from, from.withLocation(to), take, false, TxnType.MOVE, new DocRef(REF_TYPE, l.id(), null, null));
            left = left.subtract(take);
        }
        if (left.signum() > 0) {
            String sku = jdbc.queryForObject("select sku from products where id = ?", String.class, productId);
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lpnReserved", l.lpnNo(), sku, left.stripTrailingZeros().toPlainString()));
        }
    }

    // ---------- queries

    @Transactional(readOnly = true)
    public LpnView view(Long id) {
        List<Map<String, Object>> r = jdbc.queryForList("""
                select l.id, l.lpn_no, l.warehouse_id, w.code wh, l.location_id, loc.code loc, l.status, l.created_at, l.updated_at, l.version
                from lpns l join warehouses w on w.id = l.warehouse_id left join locations loc on loc.id = l.location_id where l.id = ?""", id);
        if (r.isEmpty()) {
            throw ApiException.notFound("lpn", id);
        }
        Map<String, Object> m = r.get(0);
        CurrentUser.requireWarehouse((Long) m.get("warehouse_id"));
        List<ContentView> contents = jdbc.query("""
                select c.product_id, p.sku, p.name, u.code, c.lot_id, t.lot_no, t.expiry_date, c.qty
                from lpn_contents c join products p on p.id = c.product_id left join uoms u on u.id = p.base_uom_id
                left join lots t on t.id = c.lot_id where c.lpn_id = ? order by p.sku, t.lot_no""",
                (rs, i) -> new ContentView(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), (Long) rs.getObject(5),
                        rs.getString(6), rs.getObject(7, java.time.LocalDate.class), rs.getBigDecimal(8)), id);
        List<PutawayView> putaway = jdbc.query("""
                select t.id, t.task_no, t.status, t.qty - t.done_qty, loc.code from tasks t left join locations loc on loc.id = t.to_location_id
                where t.lpn_id = ? and t.task_type = 'PUTAWAY' and t.status in ('PENDING', 'IN_PROGRESS') order by t.id""",
                (rs, i) -> new PutawayView(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getString(5)), id);
        boolean receiving = Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from receipt_lines rl join receipts x on x.id = rl.receipt_id where rl.lpn_id = ? and x.status = 'IN_PROGRESS')""",
                Boolean.class, id));
        BigDecimal total = contents.stream().map(ContentView::qty).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new LpnView(id, (String) m.get("lpn_no"), (Long) m.get("warehouse_id"), (String) m.get("wh"), (Long) m.get("location_id"),
                (String) m.get("loc"), LpnStatus.valueOf((String) m.get("status")), total, contents, putaway, receiving,
                ((java.sql.Timestamp) m.get("created_at")).toInstant(),
                m.get("updated_at") == null ? null : ((java.sql.Timestamp) m.get("updated_at")).toInstant(), (Long) m.get("version"));
    }

    @Transactional(readOnly = true)
    public LpnView byCode(Long warehouseId, String code) {
        return view(byNo(warehouseId, code, false).id());
    }

    @Transactional(readOnly = true)
    public PageResponse<LpnRow> search(Long warehouseId, String q, LpnStatus status, Long locationId, Long productId, int page, int size) {
        CurrentUser.requireWarehouse(warehouseId);
        StringBuilder where = new StringBuilder(" where l.warehouse_id = ?");
        List<Object> args = new ArrayList<>(List.of(warehouseId));
        if (q != null && !q.isBlank()) {
            String term = "%" + q.trim().toUpperCase(Locale.ROOT).replace("%", "") + "%";
            where.append(" and (l.lpn_no like ? or loc.code like ? or exists (select 1 from lpn_contents c join products p on p.id = c.product_id"
                    + " where c.lpn_id = l.id and upper(p.sku) like ?))");
            args.addAll(List.of(term, term, term));
        }
        if (status != null) {
            where.append(" and l.status = ?");
            args.add(status.name());
        } else {
            where.append(" and l.status <> 'EMPTY'");
        }
        if (locationId != null) {
            where.append(" and l.location_id = ?");
            args.add(locationId);
        }
        if (productId != null) {
            where.append(" and exists (select 1 from lpn_contents c where c.lpn_id = l.id and c.product_id = ?)");
            args.add(productId);
        }
        String from = " from lpns l left join locations loc on loc.id = l.location_id";
        long total = jdbc.queryForObject("select count(*)" + from + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<LpnRow> rows = jdbc.query("""
                select l.id, l.lpn_no, loc.code, l.status,
                       (select count(distinct product_id) from lpn_contents c where c.lpn_id = l.id),
                       (select coalesce(sum(qty), 0) from lpn_contents c where c.lpn_id = l.id),
                       (select min(p.sku) from lpn_contents c join products p on p.id = c.product_id where c.lpn_id = l.id),
                       coalesce(l.updated_at, l.created_at)""" + from + where + " order by coalesce(l.updated_at, l.created_at) desc, l.id desc limit ? offset ?",
                (rs, i) -> new LpnRow(rs.getLong(1), rs.getString(2), rs.getString(3), LpnStatus.valueOf(rs.getString(4)), rs.getLong(5),
                        rs.getBigDecimal(6), rs.getString(7), rs.getTimestamp(8).toInstant()), pageArgs.toArray());
        return new PageResponse<>(rows, page, size, total, (int) ((total + size - 1) / size));
    }

    /** Label text under the barcode: what the LPN holds (one product, or the number of products). */
    @Transactional(readOnly = true)
    public String labelSubtitle(LpnView v) {
        if (v.contents().isEmpty()) {
            return v.warehouseCode();
        }
        if (v.contents().size() == 1) {
            ContentView c = v.contents().get(0);
            return c.sku() + (c.lotNo() != null ? " · " + c.lotNo() : "") + " · " + c.qty().stripTrailingZeros().toPlainString()
                    + (c.uomCode() != null ? " " + c.uomCode() : "");
        }
        return messages.get("label.lpnProducts", v.contents().size(), v.totalQty().stripTrailingZeros().toPlainString());
    }

    // ---------- helpers

    private Lpn byNo(Long warehouseId, String code, boolean lock) {
        String no = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        List<Lpn> r = jdbc.query("select id, lpn_no, warehouse_id, location_id, status from lpns where lpn_no = ?" + (lock ? " for update" : ""),
                (rs, i) -> new Lpn(rs.getLong(1), rs.getString(2), rs.getLong(3), (Long) rs.getObject(4), LpnStatus.valueOf(rs.getString(5))), no);
        if (r.isEmpty() || !r.get(0).warehouseId().equals(warehouseId)) {
            String wh = jdbc.queryForList("select code from warehouses where id = ?", String.class, warehouseId).stream().findFirst().orElse("?");
            throw new ApiException(ErrorCode.LPN_NOT_FOUND, no, wh);
        }
        return r.get(0);
    }

    private Lpn locked(Long id) {
        List<Lpn> r = jdbc.query("select id, lpn_no, warehouse_id, location_id, status from lpns where id = ? for update",
                (rs, i) -> new Lpn(rs.getLong(1), rs.getString(2), rs.getLong(3), (Long) rs.getObject(4), LpnStatus.valueOf(rs.getString(5))), id);
        if (r.isEmpty()) {
            throw ApiException.notFound("lpn", id);
        }
        CurrentUser.requireWarehouse(r.get(0).warehouseId());
        return r.get(0);
    }

    private String locationCode(Long id) {
        return id == null ? "—" : jdbc.queryForList("select code from locations where id = ?", String.class, id).stream().findFirst().orElse("?");
    }
}

package com.wms.integration;

import com.wms.masterdata.service.OwnerService;
import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.inbound.domain.InboundOrder;
import com.wms.inbound.domain.InboundOrderType;
import com.wms.inbound.service.InboundOrderService;
import com.wms.inbound.web.InboundDtos;
import com.wms.integration.IntegrationDtos.DocumentStatus;
import com.wms.integration.IntegrationDtos.InboundOrderPush;
import com.wms.integration.IntegrationDtos.OutboundOrderPush;
import com.wms.integration.IntegrationDtos.PushResult;
import com.wms.integration.IntegrationDtos.StockPage;
import com.wms.integration.IntegrationDtos.StockRow;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderType;
import com.wms.outbound.service.OutboundCancelService;
import com.wms.outbound.service.OutboundOrderService;
import com.wms.outbound.web.OutboundDtos;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The integration API (design doc 7.4.9, 8.23). External systems speak in business codes (warehouse code, SKU, partner
 * code, unit code) and their own document number (externalRef); this service turns them into the usual documents and
 * runs them through the same services as the screens, so every rule applies unchanged.
 *
 * Pushing is idempotent per warehouse and externalRef: the first push creates a confirmed document; a later push
 * replaces it while it is still a draft, is accepted silently when it repeats the same content (a resend after a
 * timeout), and is refused with EXTERNAL_REF_LOCKED once the warehouse has started on a changed document.
 */
@Service
@Transactional
public class IntegrationOrderService {

    private final JdbcTemplate jdbc;
    private final InboundOrderService inbound;
    private final OutboundOrderService outbound;
    private final OutboundCancelService outboundCancel;
    private final EntityManager em;
    private final OwnerService owners;

    public IntegrationOrderService(JdbcTemplate jdbc, InboundOrderService inbound, OutboundOrderService outbound,
                                   OutboundCancelService outboundCancel, EntityManager em, OwnerService owners) {
        this.em = em;
        this.owners = owners;
        this.jdbc = jdbc;
        this.inbound = inbound;
        this.outbound = outbound;
        this.outboundCancel = outboundCancel;
    }

    // ---- inbound ----

    public PushResult pushInbound(InboundOrderPush req) {
        long wh = warehouse(req.warehouseCode());
        long owner = owner(req.ownerCode());
        String ref = req.externalRef().trim();
        lock("in", wh, ref);
        InboundOrderType type = req.orderType() == null || req.orderType().isBlank() ? InboundOrderType.PURCHASE
                : enumValue(InboundOrderType.class, req.orderType());
        if (type == InboundOrderType.TRANSFER) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, 1);
        }
        Long supplier = req.supplierCode() == null || req.supplierCode().isBlank() ? null : partner(req.supplierCode(), "SUPPLIER", owner);
        List<InboundDtos.OrderLineRequest> lines = req.lines().stream().map(l -> {
            long product = product(l.sku(), owner);
            return new InboundDtos.OrderLineRequest(product, uom(l.uomCode(), product), l.qty(), blank(l.lotNo()), l.expiryDate());
        }).toList();
        Long existing = find("inbound_orders", wh, ref);
        if (existing == null) {
            InboundOrder o = inbound.create(new InboundDtos.OrderRequest(wh, owner, supplier, type, ref, req.expectedDate(),
                    blank(req.note()), null, lines));
            o = inbound.confirm(o.getId(), o.getVersion());
            return new PushResult(o.getId(), o.getOrderNo(), ref, o.getStatus().name(), true, false);
        }
        InboundOrder o = inbound.get(existing);
        if (o.getStatus().name().equals("DRAFT")) {
            o = inbound.update(o.getId(), new InboundDtos.OrderRequest(wh, owner, supplier, type, ref, req.expectedDate(),
                    blank(req.note()), o.getVersion(), lines));
            o = inbound.confirm(o.getId(), o.getVersion());
            return new PushResult(o.getId(), o.getOrderNo(), ref, o.getStatus().name(), false, true);
        }
        List<List<Object>> sent = lines.stream().map(l -> List.<Object>of(l.productId(), l.uomId(), num(l.expectedQty()),
                Objects.toString(l.lotNo(), ""), Objects.toString(l.expiryDate(), ""))).toList();
        List<List<Object>> stored = jdbc.query("""
                select product_id, uom_id, expected_qty, coalesce(lot_no, ''), coalesce(expiry_date::text, '')
                from inbound_order_lines where inbound_order_id = ? order by line_no""",
                (rs, i) -> List.<Object>of(rs.getLong(1), rs.getLong(2), num(rs.getBigDecimal(3)), rs.getString(4), rs.getString(5)),
                o.getId());
        if (!sent.equals(stored) || !Objects.equals(supplier, o.getSupplierId())) {
            throw new ApiException(ErrorCode.EXTERNAL_REF_LOCKED, ref, o.getStatus().name());
        }
        return new PushResult(o.getId(), o.getOrderNo(), ref, o.getStatus().name(), false, false);
    }

    @Transactional(readOnly = true)
    public DocumentStatus inboundStatus(String warehouseCode, String ref) {
        long wh = warehouse(warehouseCode);
        return inboundStatus(required("inbound_orders", wh, ref));
    }

    public DocumentStatus cancelInbound(String warehouseCode, String ref) {
        long wh = warehouse(warehouseCode);
        lock("in", wh, ref);
        InboundOrder o = inbound.get(required("inbound_orders", wh, ref));
        inbound.cancel(o.getId(), o.getVersion());
        em.flush();
        return inboundStatus(o.getId());
    }

    /** Status, lines and the lots actually received (completed receipts only), quantities in base units. */
    @Transactional(readOnly = true)
    public DocumentStatus inboundStatus(Long orderId) {
        Map<String, Object> h = jdbc.queryForMap("""
                select o.external_ref, o.order_no, w.code wh, o.order_type, o.status, coalesce(o.updated_at, o.created_at) ts
                from inbound_orders o join warehouses w on w.id = o.warehouse_id where o.id = ?""", orderId);
        List<Map<String, Object>> lines = jdbc.queryForList("""
                select l.line_no "lineNo", p.sku, u.code "uomCode", l.expected_qty "qty", bu.code "baseUom",
                       l.received_qty "receivedBaseQty", l.lot_no "lotNo"
                from inbound_order_lines l join products p on p.id = l.product_id join uoms u on u.id = l.uom_id
                join uoms bu on bu.id = p.base_uom_id where l.inbound_order_id = ? order by l.line_no""", orderId);
        List<Map<String, Object>> lots = jdbc.queryForList("""
                select p.sku, lo.lot_no "lotNo", lo.expiry_date "expiryDate", rl.qc_status "qcStatus",
                       sum(rl.qty) "qty", sum(rl.damaged_qty) "damagedQty"
                from receipt_lines rl join receipts r on r.id = rl.receipt_id join products p on p.id = rl.product_id
                left join lots lo on lo.id = rl.lot_id
                where r.inbound_order_id = ? and r.status = 'COMPLETED'
                group by p.sku, lo.lot_no, lo.expiry_date, rl.qc_status order by p.sku, lo.lot_no""", orderId);
        return new DocumentStatus((String) h.get("external_ref"), (String) h.get("order_no"), (String) h.get("wh"),
                (String) h.get("order_type"), (String) h.get("status"), ((Timestamp) h.get("ts")).toInstant(), lines, lots, null, null);
    }

    // ---- outbound ----

    public PushResult pushOutbound(OutboundOrderPush req) {
        long wh = warehouse(req.warehouseCode());
        long owner = owner(req.ownerCode());
        String ref = req.externalRef().trim();
        lock("out", wh, ref);
        if (req.priority() != null && (req.priority() < 1 || req.priority() > 9)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, 1);
        }
        Long customer = req.customerCode() == null || req.customerCode().isBlank() ? null : partner(req.customerCode(), "CUSTOMER", owner);
        Long carrier = req.carrierCode() == null || req.carrierCode().isBlank() ? null : partner(req.carrierCode(), "CARRIER", owner);
        List<OutboundDtos.OrderLineRequest> lines = req.lines().stream().map(l -> {
            long product = product(l.sku(), owner);
            return new OutboundDtos.OrderLineRequest(product, uom(l.uomCode(), product), l.qty());
        }).toList();
        var shipTo = req.shipTo();
        Long existing = find("outbound_orders", wh, ref);
        OutboundDtos.OrderRequest body = new OutboundDtos.OrderRequest(wh, owner, customer, carrier, OutboundOrderType.SALES, ref,
                req.priority(), req.requiredDate(), shipTo == null ? null : blank(shipTo.name()),
                shipTo == null ? null : blank(shipTo.phone()), shipTo == null ? null : blank(shipTo.address()),
                blank(req.note()), null, lines);
        if (existing == null) {
            OutboundOrder o = outbound.create(body);
            o = outbound.confirm(o.getId(), o.getVersion());
            return new PushResult(o.getId(), o.getOrderNo(), ref, o.getStatus().name(), true, false);
        }
        OutboundOrder o = outbound.get(existing);
        if (o.getStatus().name().equals("DRAFT")) {
            o = outbound.update(o.getId(), new OutboundDtos.OrderRequest(wh, owner, customer, carrier, OutboundOrderType.SALES, ref,
                    body.priority(), body.requiredDate(), body.shipToName(), body.shipToPhone(), body.shipToAddress(),
                    body.note(), o.getVersion(), lines));
            o = outbound.confirm(o.getId(), o.getVersion());
            return new PushResult(o.getId(), o.getOrderNo(), ref, o.getStatus().name(), false, true);
        }
        List<List<Object>> sent = lines.stream().map(l -> List.<Object>of(l.productId(), l.uomId(), num(l.orderedQty()))).toList();
        List<List<Object>> stored = jdbc.query("""
                select product_id, uom_id, ordered_qty from outbound_order_lines where outbound_order_id = ? order by line_no""",
                (rs, i) -> List.<Object>of(rs.getLong(1), rs.getLong(2), num(rs.getBigDecimal(3))), o.getId());
        if (!sent.equals(stored) || !Objects.equals(customer, o.getCustomerId())) {
            throw new ApiException(ErrorCode.EXTERNAL_REF_LOCKED, ref, o.getStatus().name());
        }
        return new PushResult(o.getId(), o.getOrderNo(), ref, o.getStatus().name(), false, false);
    }

    @Transactional(readOnly = true)
    public DocumentStatus outboundStatus(String warehouseCode, String ref) {
        long wh = warehouse(warehouseCode);
        return outboundStatus(required("outbound_orders", wh, ref));
    }

    /** Cancels as the screen does: picked goods go back by MOVE tasks; a shipped order cannot be cancelled. */
    public DocumentStatus cancelOutbound(String warehouseCode, String ref) {
        long wh = warehouse(warehouseCode);
        lock("out", wh, ref);
        OutboundOrder o = outbound.get(required("outbound_orders", wh, ref));
        outboundCancel.cancel(o.getId(), o.getVersion());
        em.flush();
        return outboundStatus(o.getId());
    }

    /** Status, lines, shipped lots and shipments (carrier, tracking number); quantities shipped are in base units. */
    @Transactional(readOnly = true)
    public DocumentStatus outboundStatus(Long orderId) {
        Map<String, Object> h = jdbc.queryForMap("""
                select o.external_ref, o.order_no, w.code wh, o.order_type, o.status, coalesce(o.updated_at, o.created_at) ts
                from outbound_orders o join warehouses w on w.id = o.warehouse_id where o.id = ?""", orderId);
        List<Map<String, Object>> lines = jdbc.queryForList("""
                select l.line_no "lineNo", p.sku, u.code "uomCode", l.ordered_qty "qty", bu.code "baseUom",
                       l.shipped_qty "shippedBaseQty", l.short_qty "shortBaseQty"
                from outbound_order_lines l join products p on p.id = l.product_id join uoms u on u.id = l.uom_id
                join uoms bu on bu.id = p.base_uom_id where l.outbound_order_id = ? order by l.line_no""", orderId);
        List<Map<String, Object>> lots = jdbc.queryForList("""
                select p.sku, lo.lot_no "lotNo", lo.expiry_date "expiryDate", sum(r.qty) "qty"
                from reservations r join outbound_order_lines l on l.id = r.outbound_order_line_id
                join products p on p.id = r.product_id left join lots lo on lo.id = r.lot_id
                where l.outbound_order_id = ? and r.status = 'SHIPPED'
                group by p.sku, lo.lot_no, lo.expiry_date order by p.sku, lo.lot_no""", orderId);
        List<Map<String, Object>> shipments = jdbc.queryForList("""
                select distinct s.shipment_no "shipmentNo", s.status, c.code "carrierCode", s.tracking_no "trackingNo",
                       s.shipped_at "shippedAt"
                from packages pk join shipments s on s.id = pk.shipment_id left join partners c on c.id = s.carrier_id
                where pk.outbound_order_id = ? order by s.shipment_no""", orderId);
        // Every serialised unit packed for the order, so the receiving system knows which units went to the customer
        List<Map<String, Object>> serials = jdbc.queryForList("""
                select l.line_no "lineNo", p.sku, lo.lot_no "lotNo", sn.serial_no "serialNo", pk.package_no "packageNo"
                from serial_numbers sn join packages pk on pk.id = sn.package_id
                join outbound_order_lines l on l.id = sn.outbound_order_line_id join products p on p.id = sn.product_id
                left join lots lo on lo.id = sn.lot_id
                where pk.outbound_order_id = ? order by l.line_no, sn.serial_no""", orderId);
        return new DocumentStatus((String) h.get("external_ref"), (String) h.get("order_no"), (String) h.get("wh"),
                (String) h.get("order_type"), (String) h.get("status"), ((Timestamp) h.get("ts")).toInstant(), lines, lots, shipments,
                serials);
    }

    // ---- inventory ----

    @Transactional(readOnly = true)
    public StockPage inventory(String warehouseCode, String sku, Instant updatedSince, int page, int size) {
        long wh = warehouse(warehouseCode);
        int limit = Math.max(1, Math.min(size, 500));
        List<Object> args = new ArrayList<>(List.of(wh));
        String filter = "";
        if (sku != null && !sku.isBlank()) {
            filter += " and p.sku = ?";
            args.add(sku.trim());
        }
        Long bound = CurrentUser.require().ownerId();
        if (bound != null) {
            filter += " and p.owner_id = ?";
            args.add(bound);
        }
        String having = "";
        if (updatedSince != null) {
            having = " having max(coalesce(b.updated_at, b.created_at)) >= ?";
            args.add(Timestamp.from(updatedSince));
        }
        String base = """
                from inventory_balances b join products p on p.id = b.product_id join uoms u on u.id = p.base_uom_id
                where b.warehouse_id = ?""" + filter + " group by p.id, p.sku, p.name, u.code" + having;
        Instant asOf = Instant.now();
        Long total = jdbc.queryForObject("select count(*) from (select p.id " + base + ") x", Long.class, args.toArray());
        args.add(limit);
        args.add((long) page * limit);
        List<StockRow> items = jdbc.query("""
                select p.sku, p.name, u.code, sum(b.qty_on_hand), sum(b.qty_reserved),
                       sum(case when b.status = 'AVAILABLE' then b.qty_available else 0 end),
                       sum(case when b.status <> 'AVAILABLE' then b.qty_on_hand else 0 end),
                       max(coalesce(b.updated_at, b.created_at))\s""" + base + " order by p.sku limit ? offset ?",
                (rs, i) -> new StockRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4),
                        rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getTimestamp(8).toInstant()),
                args.toArray());
        return new StockPage(warehouseCode.trim().toUpperCase(Locale.ROOT), items, page, limit, total == null ? 0 : total, asOf);
    }

    /** Stock of some products of a warehouse, for the inventory.changed webhook. */
    @Transactional(readOnly = true)
    public List<StockRow> stockOf(Long warehouseId, Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                select p.sku, p.name, u.code, coalesce(sum(b.qty_on_hand), 0), coalesce(sum(b.qty_reserved), 0),
                       coalesce(sum(case when b.status = 'AVAILABLE' then b.qty_available else 0 end), 0),
                       coalesce(sum(case when b.status <> 'AVAILABLE' then b.qty_on_hand else 0 end), 0),
                       max(coalesce(b.updated_at, b.created_at))
                from products p join uoms u on u.id = p.base_uom_id
                left join inventory_balances b on b.product_id = p.id and b.warehouse_id = ?
                where p.id = any(?) group by p.id, p.sku, p.name, u.code order by p.sku""",
                (rs, i) -> new StockRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4),
                        rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
                        rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant()),
                warehouseId, productIds.toArray(Long[]::new));
    }

    // ---- code lookups ----

    private long warehouse(String code) {
        List<Long> ids = jdbc.queryForList("select id from warehouses where upper(code) = upper(?)", Long.class, code.trim());
        // An unknown warehouse and one the client may not use answer alike: the client learns nothing about others
        if (ids.isEmpty() || !CurrentUser.require().canAccessWarehouse(ids.get(0))) {
            throw ApiException.codeNotFound("warehouse", code);
        }
        return ids.get(0);
    }

    /**
     * The owner of a pushed document: a client bound to an owner always works for that owner; any other client names
     * one with ownerCode, which may be left out while the warehouse has a single owner.
     */
    private long owner(String ownerCode) {
        Long bound = CurrentUser.require().ownerId();
        String code = blank(ownerCode);
        if (code == null) {
            return bound != null ? bound : owners.resolve(null);
        }
        List<Long> ids = jdbc.queryForList("select id from owners where upper(code) = upper(?)", Long.class, code);
        // Another owner's code answers as unknown to a bound client: it learns nothing about other owners
        if (ids.isEmpty() || bound != null && !bound.equals(ids.get(0))) {
            throw ApiException.codeNotFound("owner", code);
        }
        return owners.resolve(ids.get(0));
    }

    private long product(String sku, long owner) {
        List<Long> ids = jdbc.queryForList("select id from products where sku = ? and owner_id = ? and is_active", Long.class,
                sku.trim(), owner);
        if (ids.isEmpty()) {
            throw ApiException.codeNotFound("product", sku);
        }
        return ids.get(0);
    }

    private long uom(String code, long productId) {
        if (code == null || code.isBlank()) {
            return jdbc.queryForObject("select base_uom_id from products where id = ?", Long.class, productId);
        }
        List<Long> ids = jdbc.queryForList("select id from uoms where upper(code) = upper(?)", Long.class, code.trim());
        if (ids.isEmpty()) {
            throw ApiException.codeNotFound("uom", code);
        }
        return ids.get(0);
    }

    /** The owner's own supplier or customer; carriers are shared. */
    private long partner(String code, String type, long owner) {
        List<Long> ids = jdbc.queryForList("""
                select id from partners where upper(code) = upper(?) and type = ? and is_active
                  and (owner_id = ? or owner_id is null) order by owner_id nulls last limit 1""",
                Long.class, code.trim(), type, owner);
        if (ids.isEmpty()) {
            throw ApiException.codeNotFound("partner", code);
        }
        return ids.get(0);
    }

    private Long find(String table, long wh, String ref) {
        Long bound = CurrentUser.require().ownerId();
        List<Long> ids = jdbc.queryForList("select id from " + table
                + " where warehouse_id = ? and external_ref = ? and status <> 'CANCELLED' and (?::bigint is null or owner_id = ?)"
                + " order by id desc limit 1", Long.class, wh, ref, bound, bound);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private long required(String table, long wh, String ref) {
        Long id = find(table, wh, ref);
        if (id == null) {
            // A cancelled document is still reported, so the caller sees its final state
            Long bound = CurrentUser.require().ownerId();
            List<Long> any = jdbc.queryForList("select id from " + table
                    + " where warehouse_id = ? and external_ref = ? and (?::bigint is null or owner_id = ?) order by id desc limit 1",
                    Long.class, wh, ref, bound, bound);
            if (any.isEmpty()) {
                throw ApiException.codeNotFound(table.startsWith("in") ? "inboundOrder" : "outboundOrder", ref);
            }
            return any.get(0);
        }
        return id;
    }

    /** Two pushes of one document at the same moment are serialised instead of creating it twice. */
    private void lock(String kind, long wh, String ref) {
        jdbc.queryForList("select pg_advisory_xact_lock(hashtext(?))", Object.class, kind + ":" + wh + ":" + ref);
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String value) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, 1);
        }
    }

    private static String num(BigDecimal d) {
        return d == null ? "" : d.stripTrailingZeros().toPlainString();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

}

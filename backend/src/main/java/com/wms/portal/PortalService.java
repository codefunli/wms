package com.wms.portal;

import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.web.PageResponse;
import com.wms.inbound.domain.InboundOrder;
import com.wms.inbound.domain.InboundOrderStatus;
import com.wms.inbound.domain.InboundOrderType;
import com.wms.inbound.service.InboundOrderService;
import com.wms.inbound.web.InboundDtos;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.OutboundOrderType;
import com.wms.outbound.service.OutboundCancelService;
import com.wms.outbound.service.OutboundOrderService;
import com.wms.outbound.web.OutboundDtos;
import com.wms.portal.PortalDtos.InboundRequest;
import com.wms.portal.PortalDtos.LotRow;
import com.wms.portal.PortalDtos.OutboundRequest;
import com.wms.portal.PortalDtos.PartnerRef;
import com.wms.portal.PortalDtos.ProductRef;
import com.wms.portal.PortalDtos.StockRow;
import com.wms.portal.PortalDtos.Summary;
import com.wms.portal.PortalDtos.UnitRef;
import com.wms.realtime.NotificationService;
import com.wms.report.ReportService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Client portal (design doc 8.33): people of a client (stock owner) see their stock, orders and reports and send
 * orders to the warehouse. Every query is bound to the signed-in user's owner and warehouses; nothing here takes
 * an owner from the request.
 */
@Service
public class PortalService {

    public static final String CLIENT_OUTBOUND = "CLIENT_OUTBOUND";
    public static final String CLIENT_INBOUND = "CLIENT_INBOUND";
    public static final String CLIENT_CANCELLED = "CLIENT_CANCELLED";

    /** Reports a client may run: those that can be limited to one owner's goods and orders. */
    public static final List<String> REPORTS = List.of("stock-movement", "expiring", "slow-moving", "on-time-shipping");

    private final JdbcTemplate jdbc;
    private final OutboundOrderService outbound;
    private final OutboundCancelService outboundCancel;
    private final InboundOrderService inbound;
    private final NotificationService notifications;

    public PortalService(JdbcTemplate jdbc, OutboundOrderService outbound, OutboundCancelService outboundCancel,
                         InboundOrderService inbound, NotificationService notifications) {
        this.jdbc = jdbc;
        this.outbound = outbound;
        this.outboundCancel = outboundCancel;
        this.inbound = inbound;
        this.notifications = notifications;
    }

    /** The signed-in client's owner; a user who is not a client gets FORBIDDEN. */
    public static Long owner() {
        Long owner = CurrentUser.require().ownerId();
        if (owner == null) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return owner;
    }

    /** The warehouse asked for, which must be one of the client's. */
    private static Long warehouse(Long warehouseId) {
        owner();
        if (warehouseId == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "warehouseId");
        }
        CurrentUser.requireWarehouse(warehouseId);
        return warehouseId;
    }

    // ---------- overview and stock

    @Transactional(readOnly = true)
    public Summary summary(Long warehouseId) {
        Long owner = owner();
        Long wh = warehouse(warehouseId);
        Long skus = jdbc.queryForObject("""
                select count(distinct b.product_id) from inventory_balances b join products p on p.id = b.product_id
                where b.warehouse_id = ? and p.owner_id = ? and b.qty_on_hand > 0""", Long.class, wh, owner);
        Long expiring = jdbc.queryForObject("""
                select count(distinct b.lot_id) from inventory_balances b join products p on p.id = b.product_id
                join lots l on l.id = b.lot_id
                where b.warehouse_id = ? and p.owner_id = ? and b.qty_on_hand > 0
                  and l.expiry_date < (now() at time zone 'Asia/Ho_Chi_Minh')::date + 30""", Long.class, wh, owner);
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.query("select status, count(*) from outbound_orders where warehouse_id = ? and owner_id = ? group by status",
                rs -> {
                    out.put(rs.getString(1), rs.getLong(2));
                }, wh, owner);
        Map<String, Long> in = new LinkedHashMap<>();
        jdbc.query("select status, count(*) from inbound_orders where warehouse_id = ? and owner_id = ? group by status",
                rs -> {
                    in.put(rs.getString(1), rs.getLong(2));
                }, wh, owner);
        return new Summary(skus == null ? 0 : skus, expiring == null ? 0 : expiring, out, in);
    }

    /** One row per product of the client, with stock or not (inStockOnly hides those without). */
    @Transactional(readOnly = true)
    public PageResponse<StockRow> stock(Long warehouseId, String q, boolean inStockOnly, int page, int size) {
        Long owner = owner();
        Long wh = warehouse(warehouseId);
        int sz = Math.max(1, Math.min(size, 200));
        int pg = Math.max(0, page);
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase() + "%";
        String from = """
                from products p join uoms u on u.id = p.base_uom_id
                left join (select product_id,
                                  sum(qty_on_hand) on_hand,
                                  sum(qty_reserved) reserved,
                                  sum(case when status = 'AVAILABLE' then qty_on_hand - qty_reserved else 0 end) available,
                                  sum(case when status <> 'AVAILABLE' then qty_on_hand else 0 end) held
                           from inventory_balances where warehouse_id = ? group by product_id) s on s.product_id = p.id
                where p.owner_id = ? and (p.is_active or coalesce(s.on_hand, 0) > 0)
                  and (cast(? as text) is null or lower(p.sku) like ? or lower(p.name) like ? or p.barcode = ?)
                  and (not ? or coalesce(s.on_hand, 0) > 0)""";
        Object[] args = {wh, owner, like, like, like, q == null ? null : q.trim(), inStockOnly};
        Long total = jdbc.queryForObject("select count(*) " + from, Long.class, args);
        List<Object> pageArgs = new ArrayList<>(List.of(args));
        pageArgs.add(sz);
        pageArgs.add(pg * sz);
        List<StockRow> rows = jdbc.query("""
                select p.id, p.sku, p.name, u.code, coalesce(s.on_hand, 0), coalesce(s.reserved, 0),
                       coalesce(s.available, 0), coalesce(s.held, 0) """ + from + " order by p.sku limit ? offset ?",
                (rs, i) -> new StockRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8)),
                pageArgs.toArray());
        long n = total == null ? 0 : total;
        return new PageResponse<>(rows, pg, sz, n, (int) ((n + sz - 1) / sz));
    }

    /** Stock of one product by lot, expiry and status (earliest expiry first). */
    @Transactional(readOnly = true)
    public List<LotRow> lots(Long warehouseId, Long productId) {
        Long wh = warehouse(warehouseId);
        ownProduct(productId);
        return jdbc.query("""
                select l.lot_no, l.expiry_date, b.status, sum(b.qty_on_hand), sum(b.qty_reserved)
                from inventory_balances b left join lots l on l.id = b.lot_id
                where b.warehouse_id = ? and b.product_id = ? and b.qty_on_hand > 0
                group by l.lot_no, l.expiry_date, b.status
                order by l.expiry_date nulls last, l.lot_no nulls first, b.status""",
                (rs, i) -> new LotRow(rs.getString(1), rs.getObject(2, java.time.LocalDate.class), rs.getString(3),
                        rs.getBigDecimal(4), rs.getBigDecimal(5)), wh, productId);
    }

    // ---------- choices for the order forms

    @Transactional(readOnly = true)
    public List<ProductRef> products(String q) {
        Long owner = owner();
        String like = q == null || q.isBlank() ? "%" : "%" + q.trim().toLowerCase() + "%";
        List<Object[]> ps = jdbc.query("""
                select p.id, p.sku, p.name, p.base_uom_id, u.code from products p join uoms u on u.id = p.base_uom_id
                where p.owner_id = ? and p.is_active
                  and (lower(p.sku) like ? or lower(p.name) like ? or p.barcode = ?)
                order by p.sku limit 20""",
                (rs, i) -> new Object[] {rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5)},
                owner, like, like, q == null ? "" : q.trim());
        List<ProductRef> out = new ArrayList<>();
        for (Object[] p : ps) {
            List<UnitRef> units = new ArrayList<>();
            units.add(new UnitRef((Long) p[3], (String) p[4], BigDecimal.ONE));
            units.addAll(jdbc.query("""
                    select pu.uom_id, u.code, pu.conversion_factor from product_uoms pu join uoms u on u.id = pu.uom_id
                    where pu.product_id = ? and pu.uom_id <> ? order by pu.conversion_factor""",
                    (rs, i) -> new UnitRef(rs.getLong(1), rs.getString(2), rs.getBigDecimal(3)), p[0], p[3]));
            out.add(new ProductRef((Long) p[0], (String) p[1], (String) p[2], (String) p[4], units));
        }
        return out;
    }

    /** The client's customers or suppliers; carriers are shared by every client. */
    @Transactional(readOnly = true)
    public List<PartnerRef> partners(String type) {
        Long owner = owner();
        if (!List.of("CUSTOMER", "SUPPLIER", "CARRIER").contains(type)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "type");
        }
        return jdbc.query("""
                select id, code, name from partners
                where type = ? and is_active and (owner_id = ? or (type = 'CARRIER' and owner_id is null))
                order by code""", (rs, i) -> new PartnerRef(rs.getLong(1), rs.getString(2), rs.getString(3)), type, owner);
    }

    // ---------- outbound orders

    @Transactional(readOnly = true)
    public PageResponse<OutboundDtos.OrderSummary> outboundOrders(Long warehouseId, OutboundOrderStatus status, String q,
                                                                  Pageable pageable) {
        Long owner = owner();
        return PageResponse.of(outbound.search(warehouse(warehouseId), owner, status, null, q, pageable), outbound::summary);
    }

    @Transactional(readOnly = true)
    public OutboundDtos.OrderView outboundOrder(Long id) {
        return outbound.view(ownOutbound(id));
    }

    /** Creates the order and sends it to the warehouse (confirmed); the people who allocate orders are notified. */
    @Transactional
    public OutboundDtos.OrderView createOutbound(OutboundRequest r) {
        Long owner = owner();
        warehouse(r.warehouseId());
        List<OutboundDtos.OrderLineRequest> lines = r.lines().stream()
                .map(l -> new OutboundDtos.OrderLineRequest(l.productId(), l.uomId(), l.qty())).toList();
        OutboundOrder o = outbound.create(new OutboundDtos.OrderRequest(r.warehouseId(), owner, r.customerId(), r.carrierId(),
                OutboundOrderType.SALES, blank(r.externalRef()), null, r.requiredDate(), blank(r.shipToName()),
                blank(r.shipToPhone()), blank(r.shipToAddress()), blank(r.note()), null, lines));
        o = outbound.confirm(o.getId(), o.getVersion());
        notifications.notifyPermission(o.getWarehouseId(), "OUTBOUND_ALLOCATE", CLIENT_OUTBOUND,
                Map.of("orderNo", o.getOrderNo(), "owner", ownerCode(owner)), "/outbound/orders/" + o.getId());
        return outbound.view(o);
    }

    /** Only while the warehouse has not started on it (no stock allocated yet). */
    @Transactional
    public OutboundDtos.OrderView cancelOutbound(Long id, Long version) {
        OutboundOrder o = ownOutbound(id);
        if (o.getStatus() != OutboundOrderStatus.DRAFT && o.getStatus() != OutboundOrderStatus.CONFIRMED) {
            throw outbound.stateError(o);
        }
        outboundCancel.cancel(id, version);
        notifications.notifyPermission(o.getWarehouseId(), "OUTBOUND_ALLOCATE", CLIENT_CANCELLED,
                Map.of("orderNo", o.getOrderNo(), "owner", ownerCode(o.getOwnerId())), "/outbound/orders/" + o.getId());
        return outbound.view(o);
    }

    // ---------- inbound notices

    @Transactional(readOnly = true)
    public PageResponse<InboundDtos.OrderSummary> inboundOrders(Long warehouseId, InboundOrderStatus status, String q,
                                                                Pageable pageable) {
        Long owner = owner();
        return PageResponse.of(inbound.search(warehouse(warehouseId), owner, status, q, pageable), inbound::summary);
    }

    @Transactional(readOnly = true)
    public InboundDtos.OrderView inboundOrder(Long id) {
        return inbound.view(ownInbound(id));
    }

    /** Creates the notice and sends it to the warehouse (confirmed); the receiving staff are notified. */
    @Transactional
    public InboundDtos.OrderView createInbound(InboundRequest r) {
        Long owner = owner();
        warehouse(r.warehouseId());
        List<InboundDtos.OrderLineRequest> lines = r.lines().stream()
                .map(l -> new InboundDtos.OrderLineRequest(l.productId(), l.uomId(), l.qty(), blank(l.lotNo()), l.expiryDate()))
                .toList();
        InboundOrder o = inbound.create(new InboundDtos.OrderRequest(r.warehouseId(), owner, r.supplierId(),
                InboundOrderType.PURCHASE, blank(r.externalRef()), r.expectedDate(), blank(r.note()), null, lines));
        o = inbound.confirm(o.getId(), o.getVersion());
        notifications.notifyPermission(o.getWarehouseId(), "INBOUND_RECEIVE", CLIENT_INBOUND,
                Map.of("orderNo", o.getOrderNo(), "owner", ownerCode(owner)), "/inbound/orders/" + o.getId());
        return inbound.view(o);
    }

    /** Only before anything was received. */
    @Transactional
    public InboundDtos.OrderView cancelInbound(Long id, Long version) {
        InboundOrder o = ownInbound(id);
        o = inbound.cancel(id, version);
        notifications.notifyPermission(o.getWarehouseId(), "INBOUND_RECEIVE", CLIENT_CANCELLED,
                Map.of("orderNo", o.getOrderNo(), "owner", ownerCode(o.getOwnerId())), "/inbound/orders/" + o.getId());
        return inbound.view(o);
    }

    // ---------- reports

    /** Report parameters for the client: always the client's own goods and orders. */
    public ReportService.Params reportParams(String code, Long warehouseId, java.time.LocalDate from, java.time.LocalDate to,
                                             String groupBy, Integer days) {
        if (!REPORTS.contains(code)) {
            throw ApiException.notFound("report", code);
        }
        return new ReportService.Params(warehouse(warehouseId), from, to, groupBy, days, owner());
    }

    // ---------- helpers

    /** Another owner's document answers as not found: a client cannot even learn that it exists. */
    private OutboundOrder ownOutbound(Long id) {
        Long owner = owner();
        OutboundOrder o = outbound.get(id);
        if (!Objects.equals(o.getOwnerId(), owner) || !CurrentUser.require().canAccessWarehouse(o.getWarehouseId())) {
            throw ApiException.notFound("outboundOrder", id);
        }
        return o;
    }

    private InboundOrder ownInbound(Long id) {
        Long owner = owner();
        InboundOrder o = inbound.get(id);
        if (!Objects.equals(o.getOwnerId(), owner) || !CurrentUser.require().canAccessWarehouse(o.getWarehouseId())) {
            throw ApiException.notFound("inboundOrder", id);
        }
        return o;
    }

    private void ownProduct(Long productId) {
        Boolean own = jdbc.queryForObject("select exists (select 1 from products where id = ? and owner_id = ?)",
                Boolean.class, productId, owner());
        if (!Boolean.TRUE.equals(own)) {
            throw ApiException.notFound("product", productId);
        }
    }

    private String ownerCode(Long owner) {
        return jdbc.queryForObject("select code from owners where id = ?", String.class, owner);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}

package com.wms.inbound.service;

import com.wms.masterdata.service.OwnerService;
import com.wms.auth.service.AuthenticatedUser;
import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.common.web.Versions;
import com.wms.inbound.domain.ReturnCondition;
import com.wms.inbound.domain.ReturnDisposition;
import com.wms.inbound.domain.ReturnLineResult;
import com.wms.inbound.domain.ReturnOrder;
import com.wms.inbound.domain.ReturnOrderLine;
import com.wms.inbound.domain.ReturnOrderStatus;
import com.wms.inbound.repository.ReturnLineResultRepository;
import com.wms.inbound.repository.ReturnOrderLineRepository;
import com.wms.inbound.repository.ReturnOrderRepository;
import com.wms.inbound.web.ReturnDtos.InspectRequest;
import com.wms.inbound.web.ReturnDtos.ReceiveRequest;
import com.wms.inbound.web.ReturnDtos.ReceiveResult;
import com.wms.inbound.web.ReturnDtos.ResultRequest;
import com.wms.inbound.web.ReturnDtos.ResultView;
import com.wms.inbound.web.ReturnDtos.ReturnLineRequest;
import com.wms.inbound.web.ReturnDtos.ReturnLineView;
import com.wms.inbound.web.ReturnDtos.ReturnRequest;
import com.wms.inbound.web.ReturnDtos.ReturnSummary;
import com.wms.inbound.web.ReturnDtos.ReturnView;
import com.wms.inbound.web.ReturnDtos.ReturnableLine;
import com.wms.inbound.web.ReturnDtos.ShippedOrder;
import com.wms.inventory.domain.SerialStatus;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.service.DocRef;
import com.wms.inventory.service.InventoryService;
import com.wms.inventory.service.SerialService;
import com.wms.inventory.service.StockKey;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.Lot;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.ZoneType;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.LotRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.ZoneRepository;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderLine;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.repository.OutboundOrderLineRepository;
import com.wms.outbound.repository.OutboundOrderRepository;
import com.wms.task.domain.WarehouseTaskStatus;
import com.wms.task.service.TaskService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Customer returns / RMA (design doc 8.17). REQUESTED → RECEIVING (first scan) → RECEIVED → INSPECTED → CLOSED.
 * Returned goods are booked into QUARANTINE at the return location as they are scanned, so nothing a customer sent
 * back can be allocated before someone has looked at it. Inspection splits each line by condition and disposition;
 * closing applies the dispositions: RESTOCK releases the stock (DAMAGED if the goods are damaged) and raises a
 * putaway task, SCRAP and RETURN_TO_VENDOR take it off the books.
 */
@Service
@Transactional
public class ReturnOrderService {

    private final OwnerService owners;

    public static final String REF_TYPE = "RETURN_ORDER";
    /** Putaway tasks of restocked goods point at the inspection result. */
    public static final String TASK_REF = "RETURN_RESULT";

    private static final Set<ReturnOrderStatus> RECEIVABLE = Set.of(ReturnOrderStatus.REQUESTED, ReturnOrderStatus.RECEIVING);

    private final ReturnOrderRepository returns;
    private final ReturnOrderLineRepository lines;
    private final ReturnLineResultRepository results;
    private final OutboundOrderRepository orders;
    private final OutboundOrderLineRepository orderLines;
    private final ProductRepository products;
    private final LotRepository lots;
    private final LocationRepository locations;
    private final ZoneRepository zones;
    private final ReceiptService receipts;
    private final InventoryService inventory;
    private final TaskService tasks;
    private final DocumentNumberService numbers;
    private final Messages messages;
    private final JdbcTemplate jdbc;
    private final EntityManager em;
    private final SerialService serials;

    public ReturnOrderService(OwnerService owners, ReturnOrderRepository returns, ReturnOrderLineRepository lines, ReturnLineResultRepository results,
                              OutboundOrderRepository orders, OutboundOrderLineRepository orderLines, ProductRepository products,
                              LotRepository lots, LocationRepository locations, ZoneRepository zones, ReceiptService receipts,
                              InventoryService inventory, TaskService tasks, DocumentNumberService numbers, Messages messages,
                              JdbcTemplate jdbc, EntityManager em, SerialService serials) {
        this.owners = owners;
        this.serials = serials;
        this.returns = returns;
        this.lines = lines;
        this.results = results;
        this.orders = orders;
        this.orderLines = orderLines;
        this.products = products;
        this.lots = lots;
        this.locations = locations;
        this.zones = zones;
        this.receipts = receipts;
        this.inventory = inventory;
        this.tasks = tasks;
        this.numbers = numbers;
        this.messages = messages;
        this.jdbc = jdbc;
        this.em = em;
    }

    // ---------- queries

    @Transactional(readOnly = true)
    public Page<ReturnSummary> search(Long warehouseId, Long ownerId, ReturnOrderStatus status, Long outboundOrderId, String q, Pageable pageable) {
        Specification<ReturnOrder> spec = Specs.<ReturnOrder>eq("status", status).and(Specs.eq("ownerId", ownerId)).and(Specs.eq("outboundOrderId", outboundOrderId))
                .and(Specs.search(q, "returnNo", "externalRef", "reason"));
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
        return returns.findAll(spec, pageable).map(r -> {
            Map<String, Object> m = jdbc.queryForMap("""
                    select count(*) n, coalesce(sum(qty), 0) req, coalesce(sum(received_qty), 0) rec
                    from return_order_lines where return_order_id = ?""", r.getId());
            return new ReturnSummary(r.getId(), r.getReturnNo(), r.getWarehouseId(), r.getStatus(), r.getOutboundOrderId(),
                    orderNo(r.getOutboundOrderId()), r.getCustomerId(), partnerName(r.getCustomerId()), r.getExternalRef(),
                    r.getReason(), ((Number) m.get("n")).longValue(), (BigDecimal) m.get("req"), (BigDecimal) m.get("rec"),
                    r.getCreatedAt(), r.getOwnerId(), owners.code(r.getOwnerId()));
        });
    }

    @Transactional(readOnly = true)
    public ReturnView view(Long id) {
        ReturnOrder r = get(id);
        Map<Long, List<String>> serialsByLine = new java.util.HashMap<>();
        Map<Long, List<String>> serialsByResult = new java.util.HashMap<>();
        jdbc.query("""
                select s.return_order_line_id, s.return_line_result_id, s.serial_no from serial_numbers s
                join return_order_lines l on l.id = s.return_order_line_id where l.return_order_id = ? order by s.serial_no""", rs -> {
            serialsByLine.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(3));
            if (rs.getObject(2) != null) {
                serialsByResult.computeIfAbsent(rs.getLong(2), k -> new ArrayList<>()).add(rs.getString(3));
            }
        }, id);
        Map<Long, List<ResultView>> byLine = jdbc.query("""
                select x.return_order_line_id, x.id, x.qty, x.condition, x.disposition, x.task_id, t.task_no, t.status
                from return_line_results x
                join return_order_lines l on l.id = x.return_order_line_id
                left join tasks t on t.id = x.task_id
                where l.return_order_id = ? order by x.id""", (rs, n) -> Map.entry(rs.getLong(1), new ResultView(rs.getLong(2),
                rs.getBigDecimal(3), ReturnCondition.valueOf(rs.getString(4)), ReturnDisposition.valueOf(rs.getString(5)),
                (Long) rs.getObject(6), rs.getString(7), rs.getString(8) == null ? null : WarehouseTaskStatus.valueOf(rs.getString(8)),
                serialsByResult.getOrDefault(rs.getLong(2), List.of()))), id)
                .stream().collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        List<ReturnLineView> ls = jdbc.query("""
                select x.id, x.outbound_order_line_id, x.product_id, p.sku, p.name, p.track_lot, p.track_serial, u.code, x.lot_id, t.lot_no,
                       t.expiry_date, x.qty, x.received_qty, x.location_id, l.code, us.full_name, x.inspected_at, x.note
                from return_order_lines x
                join products p on p.id = x.product_id
                left join uoms u on u.id = p.base_uom_id
                left join lots t on t.id = x.lot_id
                left join locations l on l.id = x.location_id
                left join users us on us.id = x.inspected_by
                where x.return_order_id = ? order by x.id""", (rs, n) -> new ReturnLineView(rs.getLong(1), (Long) rs.getObject(2),
                rs.getLong(3), rs.getString(4), rs.getString(5), rs.getBoolean(6), rs.getBoolean(7), rs.getString(8),
                (Long) rs.getObject(9), rs.getString(10), rs.getObject(11, java.time.LocalDate.class), rs.getBigDecimal(12),
                rs.getBigDecimal(13), (Long) rs.getObject(14), rs.getString(15), rs.getString(16),
                rs.getTimestamp(17) == null ? null : rs.getTimestamp(17).toInstant(), rs.getString(18),
                byLine.getOrDefault(rs.getLong(1), List.of()), serialsByLine.getOrDefault(rs.getLong(1), List.of())), id);
        String loc = r.getReceiveLocationId() == null ? null : locations.findById(r.getReceiveLocationId()).map(Location::getCode).orElse(null);
        return new ReturnView(r.getId(), r.getReturnNo(), r.getWarehouseId(), r.getStatus(), r.getOutboundOrderId(),
                orderNo(r.getOutboundOrderId()), r.getCustomerId(), partnerName(r.getCustomerId()), r.getExternalRef(), r.getReason(),
                r.getNote(), r.getReceiveLocationId(), loc, userName(r.getReceivedBy()), r.getReceivedAt(), r.getClosedAt(),
                userName(r.getCreatedBy()), r.getCreatedAt(), ls, r.getVersion(), r.getOwnerId(), owners.code(r.getOwnerId()));
    }

    /** Shipped orders of a warehouse a return can be raised against, newest first. */
    @Transactional(readOnly = true)
    public List<ShippedOrder> shippedOrders(Long warehouseId, String q) {
        CurrentUser.requireWarehouse(warehouseId);
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase() + "%";
        return jdbc.query("""
                select o.id, o.order_no, o.customer_id, c.name,
                       (select max(s.shipped_at) from packages k join shipments s on s.id = k.shipment_id where k.outbound_order_id = o.id)
                from outbound_orders o left join partners c on c.id = o.customer_id
                where o.warehouse_id = ? and o.status = 'SHIPPED'
                  and (?::text is null or lower(o.order_no) like ? or lower(coalesce(o.external_ref, '')) like ? or lower(coalesce(c.name, '')) like ?)
                order by o.id desc limit 30""", (rs, n) -> new ShippedOrder(rs.getLong(1), rs.getString(2), (Long) rs.getObject(3),
                rs.getString(4), rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant()), warehouseId, like, like, like, like);
    }

    /**
     * What can still be returned against an order: per shipped line and lot (from the packed cartons), the shipped
     * quantity less what other open or finished returns already claim. excludeReturnId leaves out the return being edited.
     */
    @Transactional(readOnly = true)
    public List<ReturnableLine> returnable(Long orderId, Long excludeReturnId) {
        OutboundOrder o = orders.findById(orderId).orElseThrow(() -> ApiException.notFound("outboundOrder", orderId));
        CurrentUser.requireWarehouse(o.getWarehouseId());
        List<ReturnableLine> out = new ArrayList<>();
        for (OutboundOrderLine ol : orderLines.findAll(Specs.<OutboundOrderLine>eq("outboundOrderId", orderId))
                .stream().sorted(Comparator.comparing(OutboundOrderLine::getLineNo)).toList()) {
            if (ol.getShippedQty().signum() <= 0) {
                continue;
            }
            Product p = products.findById(ol.getProductId()).orElseThrow();
            BigDecimal lineLeft = ol.getShippedQty().subtract(claimed(ol.getId(), null, false, excludeReturnId));
            List<Map<String, Object>> byLot = jdbc.queryForList("""
                    select i.lot_id, t.lot_no, sum(i.qty) qty from package_items i left join lots t on t.id = i.lot_id
                    where i.outbound_order_line_id = ? group by i.lot_id, t.lot_no order by t.lot_no""", ol.getId());
            if (byLot.isEmpty()) {
                out.add(new ReturnableLine(ol.getId(), ol.getLineNo(), p.getId(), p.getSku(), p.getName(), null, null,
                        ol.getShippedQty(), ol.getShippedQty().subtract(lineLeft), lineLeft.max(BigDecimal.ZERO)));
                continue;
            }
            for (Map<String, Object> row : byLot) {
                Long lotId = row.get("lot_id") == null ? null : ((Number) row.get("lot_id")).longValue();
                BigDecimal shipped = (BigDecimal) row.get("qty");
                BigDecimal claimed = claimed(ol.getId(), lotId, true, excludeReturnId);
                BigDecimal left = shipped.subtract(claimed).min(lineLeft).max(BigDecimal.ZERO);
                out.add(new ReturnableLine(ol.getId(), ol.getLineNo(), p.getId(), p.getSku(), p.getName(), lotId,
                        (String) row.get("lot_no"), shipped, claimed, left));
            }
        }
        return out;
    }

    // ---------- request

    public ReturnOrder save(Long id, ReturnRequest req) {
        CurrentUser.requireWarehouse(req.warehouseId());
        ReturnOrder r;
        if (id == null) {
            r = new ReturnOrder();
            r.setReturnNo(numbers.next("TR"));
            r.setStatus(ReturnOrderStatus.REQUESTED);
        } else {
            r = locked(id, req.version(), Set.of(ReturnOrderStatus.REQUESTED));
            lines.deleteAll(lines(r.getId()));
            lines.flush();
        }
        OutboundOrder o = null;
        if (req.outboundOrderId() != null) {
            o = orders.findById(req.outboundOrderId()).orElseThrow(() -> ApiException.notFound("outboundOrder", req.outboundOrderId()));
            if (!o.getWarehouseId().equals(req.warehouseId()) || o.getStatus() != OutboundOrderStatus.SHIPPED) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.returnOrderNotShipped"));
            }
        }
        Long ownerId = owners.ownerOf(req.lines().stream().map(ReturnLineRequest::productId).toList(),
                o != null ? o.getOwnerId() : req.ownerId());
        if (o == null) {
            owners.checkPartner(req.customerId(), ownerId);
        }
        r.setOwnerId(ownerId);
        r.setWarehouseId(req.warehouseId());
        r.setOutboundOrderId(o == null ? null : o.getId());
        r.setCustomerId(o != null ? o.getCustomerId() : req.customerId());
        r.setExternalRef(Specs.trimToNull(req.externalRef()));
        r.setReason(Specs.trimToNull(req.reason()));
        r.setNote(Specs.trimToNull(req.note()));
        returns.saveAndFlush(r);
        List<ReturnableLine> open = o == null ? List.of() : returnable(o.getId(), r.getId());
        for (ReturnLineRequest lr : req.lines()) {
            Product p = products.findById(lr.productId()).orElseThrow(() -> ApiException.notFound("product", lr.productId()));
            Lot lot = lr.lotId() == null ? null : lots.findById(lr.lotId())
                    .filter(l -> l.getProductId().equals(p.getId())).orElseThrow(() -> ApiException.notFound("lot", lr.lotId()));
            Long orderLineId = null;
            if (o != null) {
                // Same line and lot as shipped; without a lot, the line total
                List<ReturnableLine> match = open.stream().filter(x -> x.outboundOrderLineId().equals(lr.outboundOrderLineId())
                        && x.productId().equals(p.getId()) && (lot == null || lot.getId().equals(x.lotId()))).toList();
                if (match.isEmpty()) {
                    throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.returnLineNotInOrder"));
                }
                BigDecimal left = lot != null ? match.get(0).returnableQty()
                        : match.stream().map(ReturnableLine::returnableQty).reduce(BigDecimal.ZERO, BigDecimal::add);
                if (lr.qty().compareTo(left) > 0) {
                    throw new ApiException(ErrorCode.RETURN_EXCEEDS_SHIPPED, p.getSku(), plain(left));
                }
                orderLineId = lr.outboundOrderLineId();
            }
            ReturnOrderLine l = new ReturnOrderLine();
            l.setReturnOrderId(r.getId());
            l.setOutboundOrderLineId(orderLineId);
            l.setProductId(p.getId());
            l.setLotId(lot == null ? null : lot.getId());
            l.setQty(lr.qty());
            l.setReceivedQty(BigDecimal.ZERO);
            lines.saveAndFlush(l);
        }
        return r;
    }

    public ReturnOrder cancel(Long id, Long version) {
        ReturnOrder r = locked(id, version, Set.of(ReturnOrderStatus.REQUESTED));
        r.setStatus(ReturnOrderStatus.CANCELLED);
        return r;
    }

    // ---------- receiving

    /**
     * Books one scan into QUARANTINE at the return location. The scan goes to the line of the same product (and lot);
     * goods that are not on the request get a new line with requested quantity 0, so the variance stays visible.
     */
    public ReceiveResult receive(Long id, ReceiveRequest req) {
        ReturnOrder r = locked(id, null, RECEIVABLE);
        Location loc = locations.findById(req.locationId()).orElseThrow(() -> ApiException.notFound("location", req.locationId()));
        ZoneType zoneType = zones.findById(loc.getZoneId()).orElseThrow().getZoneType();
        if (!loc.getWarehouseId().equals(r.getWarehouseId()) || (zoneType != ZoneType.RECEIVING && zoneType != ZoneType.QUARANTINE)) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.returnNeedsLocation"));
        }
        if (r.getReceiveLocationId() != null && !r.getReceiveLocationId().equals(loc.getId())) {
            String at = locations.findById(r.getReceiveLocationId()).map(Location::getCode).orElse("?");
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.returnLocationFixed", r.getReturnNo(), at));
        }
        Product p = products.findById(req.productId()).orElseThrow(() -> ApiException.notFound("product", req.productId()));
        List<String> serialNos = Boolean.TRUE.equals(p.getTrackSerial()) ? SerialService.parse(p, req.serials(), req.qty()) : List.of();
        Lot lot = lot(p, Specs.trimToNull(req.lotNo()), req.expiryDate());
        Long lotId = lot == null ? null : lot.getId();
        List<String> warnings = new ArrayList<>();

        List<ReturnOrderLine> ls = lines(r.getId());
        ReturnOrderLine line = ls.stream().filter(l -> l.getProductId().equals(p.getId()) && Objects.equals(l.getLotId(), lotId))
                .findFirst()
                // A requested line without a lot takes the lot of its first scan
                .or(() -> ls.stream().filter(l -> l.getProductId().equals(p.getId()) && l.getLotId() == null
                        && l.getReceivedQty().signum() == 0).findFirst())
                .orElse(null);
        Long orderLineId = line != null ? line.getOutboundOrderLineId() : ls.stream()
                .filter(l -> l.getProductId().equals(p.getId())).map(ReturnOrderLine::getOutboundOrderLineId)
                .filter(Objects::nonNull).findFirst().orElse(null);
        if (r.getOutboundOrderId() != null && orderLineId == null) {
            orderLineId = orderLines.findAll(Specs.<OutboundOrderLine>eq("outboundOrderId", r.getOutboundOrderId())
                            .and(Specs.eq("productId", p.getId()))).stream()
                    .filter(ol -> ol.getShippedQty().signum() > 0).map(OutboundOrderLine::getId).findFirst()
                    .orElseThrow(() -> new ApiException(ErrorCode.WRONG_PRODUCT, p.getSku(), orderNo(r.getOutboundOrderId())));
        }
        if (orderLineId != null) {
            // Never take back more than was shipped on the original line, across all returns
            BigDecimal shipped = orderLines.findById(orderLineId).orElseThrow().getShippedQty();
            BigDecimal left = shipped.subtract(received(orderLineId));
            if (req.qty().compareTo(left) > 0) {
                throw new ApiException(ErrorCode.RETURN_EXCEEDS_SHIPPED, p.getSku(), plain(left.max(BigDecimal.ZERO)));
            }
        }
        if (line == null) {
            line = new ReturnOrderLine();
            line.setReturnOrderId(r.getId());
            line.setOutboundOrderLineId(orderLineId);
            line.setProductId(p.getId());
            line.setQty(BigDecimal.ZERO);
            line.setReceivedQty(BigDecimal.ZERO);
            warnings.add("UNPLANNED");
        }
        line.setLotId(lotId);
        line.setLocationId(loc.getId());
        line.setReceivedQty(line.getReceivedQty().add(req.qty()));
        if (line.getQty().signum() > 0 && line.getReceivedQty().compareTo(line.getQty()) > 0) {
            warnings.add("OVER_REQUESTED");
        }
        line = lines.saveAndFlush(line);
        warnings.addAll(serials.returned(p, r.getWarehouseId(), lotId, r.getId(), line.getId(), r.getReturnNo(), r.getOutboundOrderId(),
                orderNo(r.getOutboundOrderId()), serialNos));
        inventory.receive(new StockKey(r.getWarehouseId(), loc.getId(), p.getId(), lotId, StockStatus.QUARANTINE), req.qty(),
                TxnType.RETURN, new DocRef(REF_TYPE, r.getId(), line.getId(), null));
        r.setReceiveLocationId(loc.getId());
        r.setStatus(ReturnOrderStatus.RECEIVING);
        Long lineId = line.getId();
        ReturnLineView v = view(r.getId()).lines().stream().filter(x -> x.id().equals(lineId)).findFirst().orElseThrow();
        return new ReceiveResult(v, warnings);
    }

    /** Takes a mis-scanned line back off the books while receiving is still open. */
    public ReturnOrder resetLine(Long id, Long lineId) {
        ReturnOrder r = locked(id, null, Set.of(ReturnOrderStatus.RECEIVING));
        ReturnOrderLine l = line(r, lineId);
        serials.reverseReturn(r.getId(), l.getId(), r.getReturnNo());
        if (l.getReceivedQty().signum() > 0) {
            inventory.issue(new StockKey(r.getWarehouseId(), l.getLocationId(), l.getProductId(), l.getLotId(), StockStatus.QUARANTINE),
                    l.getReceivedQty(), false, TxnType.ADJUST_OUT, new DocRef(REF_TYPE, r.getId(), l.getId(), "RETURN_REVERSAL"));
        }
        if (l.getQty().signum() == 0) {
            lines.delete(l);
        } else {
            l.setReceivedQty(BigDecimal.ZERO);
            l.setLocationId(null);
        }
        lines.flush();
        if (lines(r.getId()).stream().allMatch(x -> x.getReceivedQty().signum() == 0)) {
            r.setStatus(ReturnOrderStatus.REQUESTED);
            r.setReceiveLocationId(null);
        }
        return r;
    }

    public ReturnOrder finishReceiving(Long id, Long version) {
        ReturnOrder r = locked(id, version, Set.of(ReturnOrderStatus.RECEIVING));
        if (lines(r.getId()).stream().allMatch(l -> l.getReceivedQty().signum() == 0)) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.returnNothingReceived"));
        }
        r.setStatus(ReturnOrderStatus.RECEIVED);
        r.setReceivedBy(CurrentUser.require().id());
        r.setReceivedAt(Instant.now());
        return r;
    }

    // ---------- inspection and disposition

    /** Records (or replaces) the inspection of a line; the parts must add up to what was received. */
    public ReturnOrder inspect(Long id, Long lineId, InspectRequest req) {
        ReturnOrder r = locked(id, null, Set.of(ReturnOrderStatus.RECEIVED, ReturnOrderStatus.INSPECTED));
        ReturnOrderLine l = line(r, lineId);
        BigDecimal sum = req.results().stream().map(ResultRequest::qty).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(l.getReceivedQty()) != 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.inspectQtyMismatch", plain(sum), plain(l.getReceivedQty())));
        }
        // Serial-tracked line split over several results: each result names its serials (design doc 8.25)
        List<String> lineSerials = serials.ofReturnLine(l.getId());
        boolean bySerial = !lineSerials.isEmpty() && req.results().size() > 1;
        if (bySerial) {
            Product p = products.findById(l.getProductId()).orElseThrow();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (ResultRequest x : req.results()) {
                for (String s : SerialService.parse(p, x.serials(), x.qty())) {
                    if (!lineSerials.contains(s)) {
                        throw new ApiException(ErrorCode.SERIAL_NOT_FOUND, s, p.getSku());
                    }
                    if (!seen.add(s)) {
                        throw new ApiException(ErrorCode.SERIAL_DUPLICATE, s);
                    }
                }
            }
        }
        serials.clearResults(l.getId());
        results.deleteAll(results(l.getId()));
        results.flush();
        for (ResultRequest x : req.results()) {
            ReturnLineResult res = new ReturnLineResult();
            res.setReturnOrderLineId(l.getId());
            res.setQty(x.qty());
            res.setCondition(x.condition());
            res.setDisposition(x.disposition());
            res = results.saveAndFlush(res);
            if (bySerial) {
                serials.assignResult(l.getId(), res.getId(), x.serials().stream().map(SerialService::normalize)
                        .filter(java.util.Objects::nonNull).toList(), l.getProductId());
            }
        }
        results.flush();
        l.setNote(Specs.trimToNull(req.note()));
        l.setInspectedBy(CurrentUser.require().id());
        l.setInspectedAt(Instant.now());
        lines.flush();
        boolean all = lines(r.getId()).stream().filter(x -> x.getReceivedQty().signum() > 0).allMatch(x -> x.getInspectedAt() != null);
        r.setStatus(all ? ReturnOrderStatus.INSPECTED : ReturnOrderStatus.RECEIVED);
        return r;
    }

    /** Applies every disposition and closes the return. */
    public ReturnOrder close(Long id, Long version) {
        ReturnOrder r = locked(id, version, Set.of(ReturnOrderStatus.INSPECTED));
        for (ReturnOrderLine l : lines(r.getId())) {
            StockKey held = new StockKey(r.getWarehouseId(), l.getLocationId(), l.getProductId(), l.getLotId(), StockStatus.QUARANTINE);
            List<ReturnLineResult> rs = results(l.getId());
            for (ReturnLineResult x : rs) {
                switch (x.getDisposition()) {
                    case RESTOCK -> serials.dispose(r.getId(), l.getId(), x.getId(), rs.size() == 1, SerialStatus.IN_STOCK, "RESTOCKED", r.getReturnNo());
                    case SCRAP -> serials.dispose(r.getId(), l.getId(), x.getId(), rs.size() == 1, SerialStatus.SCRAPPED, "SCRAPPED", r.getReturnNo());
                    case RETURN_TO_VENDOR -> serials.dispose(r.getId(), l.getId(), x.getId(), rs.size() == 1, SerialStatus.RETURNED_TO_VENDOR,
                            "RETURNED_TO_VENDOR", r.getReturnNo());
                }
                DocRef ref = new DocRef(REF_TYPE, r.getId(), l.getId(), x.getDisposition().name());
                switch (x.getDisposition()) {
                    case RESTOCK -> {
                        StockStatus to = x.getCondition() == ReturnCondition.GOOD ? StockStatus.AVAILABLE : StockStatus.DAMAGED;
                        inventory.move(held, held.withStatus(to), x.getQty(), false, TxnType.STATUS_CHANGE, ref);
                        x.setTaskId(tasks.createPutaway(r.getWarehouseId(), l.getProductId(), l.getLotId(), to, l.getLocationId(),
                                x.getQty(), TASK_REF, x.getId()).getId());
                    }
                    case SCRAP, RETURN_TO_VENDOR -> inventory.issue(held, x.getQty(), false, TxnType.ADJUST_OUT, ref);
                }
            }
        }
        r.setStatus(ReturnOrderStatus.CLOSED);
        r.setClosedAt(Instant.now());
        // The view right after is read with JDBC: write the task links first
        em.flush();
        return r;
    }

    // ---------- helpers

    private Lot lot(Product p, String lotNo, java.time.LocalDate expiry) {
        if (Boolean.TRUE.equals(p.getTrackLot())) {
            if (lotNo == null) {
                throw new ApiException(ErrorCode.LOT_REQUIRED, p.getSku());
            }
            // Returned goods carry a lot this warehouse shipped; an unknown lot is a labelling problem
            Lot lot = receipts.findLot(p.getId(), lotNo.toUpperCase());
            if (lot == null) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.lotNotFound", lotNo, p.getSku()));
            }
            return lot;
        }
        return Boolean.TRUE.equals(p.getTrackExpiry()) ? receipts.resolveLot(p, null, null, expiry, null) : null;
    }

    /** Quantity of an order line (or one of its lots) that returns other than excludeReturnId already claim. */
    private BigDecimal claimed(Long orderLineId, Long lotId, boolean byLot, Long excludeReturnId) {
        return jdbc.queryForObject("""
                select coalesce(sum(case when r.status in ('REQUESTED', 'RECEIVING') then greatest(l.qty, l.received_qty)
                                         else l.received_qty end), 0)
                from return_order_lines l join return_orders r on r.id = l.return_order_id
                where l.outbound_order_line_id = ? and r.status <> 'CANCELLED' and r.id <> coalesce(?, -1)
                  and (not ? or l.lot_id is not distinct from ?)""", BigDecimal.class, orderLineId, excludeReturnId, byLot, lotId);
    }

    /** Quantity of an order line physically received back so far, over all returns. */
    private BigDecimal received(Long orderLineId) {
        return jdbc.queryForObject("""
                select coalesce(sum(l.received_qty), 0) from return_order_lines l join return_orders r on r.id = l.return_order_id
                where l.outbound_order_line_id = ? and r.status <> 'CANCELLED'""", BigDecimal.class, orderLineId);
    }

    private List<ReturnOrderLine> lines(Long returnId) {
        return lines.findAll(Specs.<ReturnOrderLine>eq("returnOrderId", returnId)).stream()
                .sorted(Comparator.comparing(ReturnOrderLine::getId)).toList();
    }

    private List<ReturnLineResult> results(Long lineId) {
        return results.findAll(Specs.<ReturnLineResult>eq("returnOrderLineId", lineId)).stream()
                .sorted(Comparator.comparing(ReturnLineResult::getId)).toList();
    }

    private ReturnOrderLine line(ReturnOrder r, Long lineId) {
        return lines.findById(lineId).filter(l -> l.getReturnOrderId().equals(r.getId()))
                .orElseThrow(() -> ApiException.notFound("returnLine", lineId));
    }

    private ReturnOrder get(Long id) {
        ReturnOrder r = returns.findById(id).orElseThrow(() -> ApiException.notFound("returnOrder", id));
        CurrentUser.requireWarehouse(r.getWarehouseId());
        return r;
    }

    private ReturnOrder locked(Long id, Long version, Set<ReturnOrderStatus> expected) {
        ReturnOrder r = get(id);
        em.lock(r, LockModeType.PESSIMISTIC_WRITE);
        em.refresh(r);
        Versions.check(version, r.getVersion());
        if (!expected.contains(r.getStatus())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.orderStatus", r.getReturnNo(), r.getStatus()));
        }
        return r;
    }

    private String orderNo(Long orderId) {
        return orderId == null ? null : orders.findById(orderId).map(OutboundOrder::getOrderNo).orElse(null);
    }

    private String partnerName(Long partnerId) {
        if (partnerId == null) {
            return null;
        }
        List<String> r = jdbc.queryForList("select name from partners where id = ?", String.class, partnerId);
        return r.isEmpty() ? null : r.get(0);
    }

    private String userName(Long userId) {
        if (userId == null) {
            return null;
        }
        List<String> r = jdbc.queryForList("select full_name from users where id = ?", String.class, userId);
        return r.isEmpty() ? null : r.get(0);
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}

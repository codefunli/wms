package com.wms.inbound.service;

import com.wms.auth.service.AuthenticatedUser;
import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.inbound.domain.InboundOrder;
import com.wms.inbound.domain.InboundOrderLine;
import com.wms.inbound.domain.InboundOrderStatus;
import com.wms.inbound.domain.QcStatus;
import com.wms.inbound.domain.Receipt;
import com.wms.inbound.domain.ReceiptLine;
import com.wms.inbound.domain.ReceiptStatus;
import com.wms.inbound.repository.InboundOrderLineRepository;
import com.wms.inbound.repository.ReceiptLineRepository;
import com.wms.inbound.repository.ReceiptRepository;
import com.wms.inbound.web.InboundDtos.OrderLineProgress;
import com.wms.inbound.web.InboundDtos.QcRequest;
import com.wms.inbound.web.InboundDtos.ReceiptLineView;
import com.wms.inbound.web.InboundDtos.ReceiptView;
import com.wms.inbound.web.InboundDtos.ScanRequest;
import com.wms.inbound.web.InboundDtos.ScanResult;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.service.DocRef;
import com.wms.inventory.service.InventoryService;
import com.wms.inventory.service.LpnService;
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
import com.wms.masterdata.service.UomConversionService.Scanned;
import com.wms.masterdata.service.UomConversionService;
import com.wms.system.service.SettingsService;
import com.wms.task.domain.TaskType;
import com.wms.task.service.TaskDoneEvent;
import com.wms.task.service.TaskService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Receiving sessions (design doc 8.3): scan to receive, QC, completion with putaway tasks.
 * Every scan locks the inbound order row so concurrent scans of one order cannot over-receive.
 */
@Service
@Transactional
public class ReceiptService {

    private final ApplicationEventPublisher events;

    /** ref_type of the putaway tasks created by a receipt; ref_id is the receipt line. */
    public static final String TASK_REF = "RECEIPT_LINE";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final ReceiptRepository receipts;
    private final ReceiptLineRepository receiptLines;
    private final InboundOrderLineRepository orderLines;
    private final InboundOrderService orders;
    private final ProductRepository products;
    private final LocationRepository locations;
    private final ZoneRepository zones;
    private final LotRepository lots;
    private final UomConversionService conversion;
    private final InventoryService inventory;
    private final TaskService tasks;
    private final SettingsService settings;
    private final DocumentNumberService numbers;
    private final JdbcTemplate jdbc;
    private final Messages messages;
    private final SerialService serials;
    private final LpnService lpns;

    public ReceiptService(ReceiptRepository receipts, ReceiptLineRepository receiptLines,
                          InboundOrderLineRepository orderLines, InboundOrderService orders, ProductRepository products,
                          LocationRepository locations, ZoneRepository zones, LotRepository lots,
                          UomConversionService conversion, InventoryService inventory, TaskService tasks,
                          SettingsService settings, DocumentNumberService numbers, JdbcTemplate jdbc, Messages messages,
            ApplicationEventPublisher events, SerialService serials, LpnService lpns) {
        this.events = events;
        this.lpns = lpns;
        this.serials = serials;
        this.receipts = receipts;
        this.receiptLines = receiptLines;
        this.orderLines = orderLines;
        this.orders = orders;
        this.products = products;
        this.locations = locations;
        this.zones = zones;
        this.lots = lots;
        this.conversion = conversion;
        this.inventory = inventory;
        this.tasks = tasks;
        this.settings = settings;
        this.numbers = numbers;
        this.jdbc = jdbc;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public Page<Receipt> search(Long warehouseId, Long inboundOrderId, ReceiptStatus status, Pageable pageable) {
        Specification<Receipt> spec = Specs.<Receipt>eq("inboundOrderId", inboundOrderId).and(Specs.eq("status", status));
        if (warehouseId != null) {
            CurrentUser.requireWarehouse(warehouseId);
            spec = spec.and(Specs.eq("warehouseId", warehouseId));
        } else {
            AuthenticatedUser me = CurrentUser.require();
            if (!me.allWarehouses()) {
                List<Long> whs = List.copyOf(me.warehouseIds());
                spec = spec.and((r, q, cb) -> whs.isEmpty() ? cb.disjunction() : r.get("warehouseId").in(whs));
            }
        }
        return receipts.findAll(spec, pageable);
    }

    @Transactional(readOnly = true)
    public Receipt get(Long id) {
        Receipt r = receipts.findById(id).orElseThrow(() -> ApiException.notFound("receipt", id));
        CurrentUser.requireWarehouse(r.getWarehouseId());
        return r;
    }

    /** Opens a receiving session at a dock (a location in a RECEIVING zone of the order's warehouse). */
    public Receipt start(Long orderId, Long dockLocationId) {
        InboundOrder o = orders.lock(orderId);
        if (o.getStatus() != InboundOrderStatus.CONFIRMED && o.getStatus() != InboundOrderStatus.RECEIVING) {
            throw orders.stateError(o);
        }
        Location dock = locations.findById(dockLocationId).orElseThrow(() -> ApiException.notFound("location", dockLocationId));
        if (!dock.getWarehouseId().equals(o.getWarehouseId())
                || zones.findById(dock.getZoneId()).orElseThrow().getZoneType() != ZoneType.RECEIVING) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.receiptNeedsDock"));
        }
        Receipt r = new Receipt();
        r.setReceiptNo(numbers.next("NH"));
        r.setInboundOrderId(o.getId());
        r.setWarehouseId(o.getWarehouseId());
        r.setDockLocationId(dock.getId());
        r.setStatus(ReceiptStatus.IN_PROGRESS);
        r.setReceivedBy(CurrentUser.require().id());
        return receipts.save(r);
    }

    public ScanResult scan(Long receiptId, ScanRequest req) {
        Receipt r = open(receiptId);
        InboundOrder o = orders.lock(r.getInboundOrderId());
        if (o.getStatus() != InboundOrderStatus.CONFIRMED && o.getStatus() != InboundOrderStatus.RECEIVING) {
            throw orders.stateError(o);
        }
        UomConversionService.ScanMatch match = conversion.resolveScan(req.barcode(), p -> p.getOwnerId().equals(o.getOwnerId()));
        Scanned scanned = match.scanned();
        Product p = scanned.product();
        var gs1 = match.gs1();
        BigDecimal scannedQty = req.qty() != null ? req.qty()
                : gs1 != null && gs1.count() != null ? BigDecimal.valueOf(gs1.count()) : null;
        if (scannedQty == null) {
            throw new ApiException(ErrorCode.INVALID_QUANTITY, "—");
        }
        BigDecimal qty = conversion.toBase(scannedQty, scanned.factor());
        BigDecimal damaged = req.damagedQty() == null ? BigDecimal.ZERO : conversion.toBase(req.damagedQty(), scanned.factor());
        if (qty.signum() <= 0) {
            throw new ApiException(ErrorCode.INVALID_QUANTITY, scannedQty);
        }
        if (damaged.compareTo(qty) > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.damagedExceedsQty"));
        }

        List<InboundOrderLine> candidates = orders.lines(o.getId()).stream()
                .filter(l -> l.getProductId().equals(p.getId())).toList();
        if (candidates.isEmpty()) {
            throw new ApiException(ErrorCode.WRONG_PRODUCT, p.getSku(), o.getOrderNo());
        }
        String lotNo = Specs.trimToNull(req.lotNo() != null ? req.lotNo() : gs1 == null ? null : gs1.lot());
        LocalDate expiryIn = req.expiryDate() != null ? req.expiryDate() : gs1 == null ? null : gs1.expiry();
        // When the order announces exactly one lot for the product (transfers, ASN with lots), that lot is the default
        List<InboundOrderLine> announced = candidates.stream().filter(l -> l.getLotNo() != null).toList();
        if (lotNo == null && expiryIn == null && announced.size() == candidates.size()
                && announced.stream().map(InboundOrderLine::getLotNo).distinct().count() == 1) {
            lotNo = announced.get(0).getLotNo();
            expiryIn = announced.get(0).getExpiryDate();
        }
        LocalDate mfgIn = req.mfgDate() != null ? req.mfgDate() : gs1 == null ? null : gs1.productionDate();
        InboundOrderLine line = pickLine(candidates, p, lotNo);
        List<String> warnings = new ArrayList<>();
        // Serial-tracked products: one serial per unit, damaged ones included (design doc 8.25)
        List<String> serialNos = Boolean.TRUE.equals(p.getTrackSerial()) ? SerialService.parse(p, req.serials(), qty) : List.of();

        // Over-receipt tolerance (design doc 8.3)
        BigDecimal expected = orders.expectedBase(line, p);
        BigDecimal pct = settings.number(SettingsService.OVER_RECEIPT_PERCENT, o.getWarehouseId(), o.getOwnerId(), BigDecimal.ZERO);
        BigDecimal limit = expected.multiply(BigDecimal.ONE.add(pct.divide(HUNDRED, 6, RoundingMode.HALF_UP)))
                .setScale(3, RoundingMode.DOWN);
        BigDecimal canStill = limit.subtract(line.getReceivedQty()).max(BigDecimal.ZERO);
        if (qty.compareTo(canStill) > 0) {
            throw new ApiException(ErrorCode.OVER_RECEIPT, p.getSku(), canStill.stripTrailingZeros().toPlainString(),
                    qty.stripTrailingZeros().toPlainString());
        }
        if (line.getReceivedQty().add(qty).compareTo(expected) > 0) {
            warnings.add("OVER_EXPECTED");
        }

        Lot lot = resolveLot(p, lotNo, mfgIn, expiryIn, o.getSupplierId());
        LocalDate expiry = lot == null ? null : lot.getExpiryDate();
        boolean lowShelfLife = lowShelfLife(p, expiry, o.getWarehouseId());
        if (lowShelfLife) {
            warnings.add("LOW_SHELF_LIFE");
        }
        boolean needsQc = Boolean.TRUE.equals(p.getRequiresQc()) || lowShelfLife;

        ReceiptLine rl = new ReceiptLine();
        rl.setReceiptId(r.getId());
        rl.setInboundOrderLineId(line.getId());
        rl.setProductId(p.getId());
        rl.setLotId(lot == null ? null : lot.getId());
        rl.setLocationId(r.getDockLocationId());
        rl.setQty(qty);
        rl.setDamagedQty(damaged);
        rl.setQcStatus(needsQc ? QcStatus.PENDING : QcStatus.PASSED);
        if (Specs.trimToNull(req.lpnCode()) != null) {
            rl.setLpnId(lpns.receiveInto(req.lpnCode(), r.getWarehouseId(), r.getDockLocationId(), p.getId(), rl.getLotId(), qty));
        }
        rl = receiptLines.saveAndFlush(rl);
        serials.receive(p, r.getWarehouseId(), rl.getLotId(), r.getId(), rl.getId(), r.getReceiptNo(), serialNos);

        StockKey dock = new StockKey(r.getWarehouseId(), r.getDockLocationId(), p.getId(), rl.getLotId(), StockStatus.AVAILABLE);
        DocRef ref = new DocRef("RECEIPT", r.getId(), rl.getId(), null);
        BigDecimal good = qty.subtract(damaged);
        if (good.signum() > 0) {
            inventory.receive(dock.withStatus(goodStatus(rl.getQcStatus())), good, TxnType.RECEIPT, ref);
        }
        if (damaged.signum() > 0) {
            inventory.receive(dock.withStatus(StockStatus.DAMAGED), damaged, TxnType.RECEIPT, ref);
        }

        line.setReceivedQty(line.getReceivedQty().add(qty));
        if (o.getStatus() == InboundOrderStatus.CONFIRMED) {
            o.setStatus(InboundOrderStatus.RECEIVING);
        }
        return new ScanResult(lineView(rl, p, lot, locations.findById(rl.getLocationId()).orElseThrow(), userName(rl.getCreatedBy()), serialNos),
                new OrderLineProgress(line.getId(), expected, line.getReceivedQty(),
                        expected.subtract(line.getReceivedQty()).max(BigDecimal.ZERO)),
                warnings);
    }

    /** Removes a mis-scanned line: the stock goes back out of the dock and received_qty is reduced. */
    public void deleteLine(Long receiptId, Long lineId) {
        Receipt r = open(receiptId);
        InboundOrder o = orders.lock(r.getInboundOrderId());
        ReceiptLine rl = line(r, lineId);
        StockKey dock = new StockKey(r.getWarehouseId(), rl.getLocationId(), rl.getProductId(), rl.getLotId(), StockStatus.AVAILABLE);
        DocRef ref = new DocRef("RECEIPT", r.getId(), rl.getId(), "RECEIPT_REVERSAL");
        BigDecimal good = rl.getQty().subtract(rl.getDamagedQty());
        if (good.signum() > 0) {
            inventory.issue(dock.withStatus(goodStatus(rl.getQcStatus())), good, false, TxnType.ADJUST_OUT, ref);
        }
        if (rl.getDamagedQty().signum() > 0) {
            inventory.issue(dock.withStatus(StockStatus.DAMAGED), rl.getDamagedQty(), false, TxnType.ADJUST_OUT, ref);
        }
        InboundOrderLine line = orderLines.findById(rl.getInboundOrderLineId()).orElseThrow();
        line.setReceivedQty(line.getReceivedQty().subtract(rl.getQty()));
        serials.reverseReceipt(r.getId(), rl.getId(), r.getReceiptNo());
        if (rl.getLpnId() != null) {
            lpns.takeOut(rl.getLpnId(), rl.getProductId(), rl.getLotId(), rl.getQty());
        }
        receiptLines.delete(rl);
        receiptLines.flush();
        // Back to CONFIRMED when nothing at all is left received on the order
        if (o.getStatus() == InboundOrderStatus.RECEIVING
                && orders.lines(o.getId()).stream().allMatch(l -> l.getReceivedQty().signum() == 0)) {
            o.setStatus(InboundOrderStatus.CONFIRMED);
        }
    }

    /**
     * Records a QC decision. The stock changes status where it currently is: at the dock while the receipt is open,
     * or at locationId (for example the quarantine bin) after putaway. PASSED and FAILED are final.
     */
    public ReceiptLineView qc(Long receiptId, Long lineId, QcRequest req) {
        Receipt r = get(receiptId);
        ReceiptLine rl = line(r, lineId);
        if (rl.getQcStatus() != QcStatus.PENDING && rl.getQcStatus() != QcStatus.QUARANTINE) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.qcNotPending"));
        }
        if (tasks.hasOpenTasks(TASK_REF, List.of(rl.getId()))) {
            // The putaway task still carries the old status; finish or cancel it first
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.qcNotPending"));
        }
        StockStatus from = goodStatus(rl.getQcStatus());
        StockStatus to = goodStatus(req.result());
        BigDecimal good = rl.getQty().subtract(rl.getDamagedQty());
        Long at = req.locationId() != null ? req.locationId() : rl.getLocationId();
        if (from != to && good.signum() > 0) {
            StockKey key = new StockKey(r.getWarehouseId(), at, rl.getProductId(), rl.getLotId(), from);
            inventory.move(key, key.withStatus(to), good, false, TxnType.STATUS_CHANGE,
                    new DocRef("RECEIPT", r.getId(), rl.getId(), "QC_" + req.result()));
        }
        rl.setQcStatus(req.result());
        Product p = products.findById(rl.getProductId()).orElseThrow();
        Lot lot = rl.getLotId() == null ? null : lots.findById(rl.getLotId()).orElseThrow();
        return lineView(rl, p, lot, locations.findById(rl.getLocationId()).orElseThrow(), userName(rl.getCreatedBy()),
                serials.ofReceiptLines(List.of(rl.getId())).getOrDefault(rl.getId(), List.of()));
    }

    /** Closes the session and creates one putaway task per stock status of each line. */
    public List<Long> complete(Long receiptId) {
        Receipt r = open(receiptId);
        InboundOrder o = orders.lock(r.getInboundOrderId());
        List<Long> taskIds = new ArrayList<>();
        for (ReceiptLine rl : lines(r.getId())) {
            BigDecimal good = rl.getQty().subtract(rl.getDamagedQty());
            // Tasks of goods received into an LPN carry it: scanning the LPN puts them all away at once
            if (good.signum() > 0) {
                var t = tasks.createPutaway(r.getWarehouseId(), rl.getProductId(), rl.getLotId(),
                        goodStatus(rl.getQcStatus()), rl.getLocationId(), good, TASK_REF, rl.getId());
                t.setLpnId(rl.getLpnId());
                taskIds.add(t.getId());
            }
            if (rl.getDamagedQty().signum() > 0) {
                var t = tasks.createPutaway(r.getWarehouseId(), rl.getProductId(), rl.getLotId(),
                        StockStatus.DAMAGED, rl.getLocationId(), rl.getDamagedQty(), TASK_REF, rl.getId());
                t.setLpnId(rl.getLpnId());
                taskIds.add(t.getId());
            }
        }
        r.setStatus(ReceiptStatus.COMPLETED);
        r.setReceivedBy(CurrentUser.require().id());
        r.setReceivedAt(Instant.now());
        receipts.flush();
        if (o.getStatus() == InboundOrderStatus.RECEIVING && orders.fullyReceived(o.getId())) {
            o.setStatus(InboundOrderStatus.RECEIVED);
            events.publishEvent(new InboundReceivedEvent(o.getId()));
        }
        return taskIds;
    }

    /** RECEIVED → COMPLETED once the last putaway task of the order is done (design doc 3.8). */
    @EventListener
    public void onTaskDone(TaskDoneEvent e) {
        if (e.taskType() != TaskType.PUTAWAY || !TASK_REF.equals(e.refType())) {
            return;
        }
        ReceiptLine rl = receiptLines.findById(e.refId()).orElse(null);
        if (rl == null) {
            return;
        }
        Receipt r = receipts.findById(rl.getReceiptId()).orElseThrow();
        InboundOrder o = orders.lock(r.getInboundOrderId());
        if (o.getStatus() != InboundOrderStatus.RECEIVED) {
            return;
        }
        List<Long> lineIds = jdbc.queryForList("""
                select rl.id from receipt_lines rl join receipts r on r.id = rl.receipt_id
                where r.inbound_order_id = ?
                """, Long.class, o.getId());
        boolean openReceipt = receipts.exists(Specs.<Receipt>eq("inboundOrderId", o.getId())
                .and(Specs.eq("status", ReceiptStatus.IN_PROGRESS)));
        if (!openReceipt && !tasks.hasOpenTasks(TASK_REF, lineIds)) {
            o.setStatus(InboundOrderStatus.COMPLETED);
        }
    }

    @Transactional(readOnly = true)
    public ReceiptView view(Receipt r) {
        List<ReceiptLine> ls = lines(r.getId());
        Map<Long, Product> ps = products.findAllById(ls.stream().map(ReceiptLine::getProductId).toList()).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        Map<Long, Lot> lotMap = lots.findAllById(ls.stream().map(ReceiptLine::getLotId).filter(Objects::nonNull).toList())
                .stream().collect(Collectors.toMap(Lot::getId, Function.identity()));
        Map<Long, Location> locMap = locations.findAllById(ls.stream().map(ReceiptLine::getLocationId).toList()).stream()
                .collect(Collectors.toMap(Location::getId, Function.identity()));
        String orderNo = orders.get(r.getInboundOrderId()).getOrderNo();
        Map<Long, List<String>> sn = serials.ofReceiptLines(ls.stream().map(ReceiptLine::getId).toList());
        return new ReceiptView(r.getId(), r.getReceiptNo(), r.getInboundOrderId(), orderNo, r.getWarehouseId(),
                r.getDockLocationId(), r.getStatus(), r.getReceivedBy(), r.getReceivedAt(),
                ls.stream().map(l -> lineView(l, ps.get(l.getProductId()), lotMap.get(l.getLotId()),
                        locMap.get(l.getLocationId()), userName(l.getCreatedBy()), sn.getOrDefault(l.getId(), List.of()))).toList());
    }

    /** Stock status of the undamaged part of a line for each QC state. */
    static StockStatus goodStatus(QcStatus qc) {
        return switch (qc) {
            case PASSED -> StockStatus.AVAILABLE;
            case FAILED -> StockStatus.DAMAGED;
            case PENDING, QUARANTINE -> StockStatus.QUARANTINE;
        };
    }

    /** Prefers the line with the same lot number, then the one with the most left to receive. */
    private InboundOrderLine pickLine(List<InboundOrderLine> candidates, Product p, String lotNo) {
        Comparator<InboundOrderLine> byLot = Comparator.comparing(l -> lotNo != null && lotNo.equalsIgnoreCase(l.getLotNo()) ? 0 : 1);
        Comparator<InboundOrderLine> byRemaining = Comparator.comparing(
                (InboundOrderLine l) -> orders.expectedBase(l, p).subtract(l.getReceivedQty())).reversed();
        return candidates.stream().min(byLot.thenComparing(byRemaining).thenComparing(InboundOrderLine::getLineNo)).orElseThrow();
    }

    /**
     * Finds or creates the lot. A product that tracks expiry but not lots still gets a lot, named after the expiry
     * date, because stock carries expiry only through its lot.
     */
    Lot resolveLot(Product p, String lotNo, LocalDate mfg, LocalDate expiry, Long supplierId) {
        boolean trackLot = Boolean.TRUE.equals(p.getTrackLot());
        boolean trackExpiry = Boolean.TRUE.equals(p.getTrackExpiry());
        if (trackLot && lotNo == null) {
            throw new ApiException(ErrorCode.LOT_REQUIRED, p.getSku());
        }
        if (!trackLot && !trackExpiry) {
            return null;
        }
        if (!trackLot) {
            if (expiry == null) {
                throw new ApiException(ErrorCode.EXPIRY_REQUIRED, p.getSku());
            }
            lotNo = "EXP-" + expiry.format(DateTimeFormatter.BASIC_ISO_DATE);
        }
        String no = lotNo.toUpperCase();
        Lot existing = findLot(p.getId(), no);
        if (existing != null) {
            if (expiry != null && existing.getExpiryDate() != null && !expiry.equals(existing.getExpiryDate())) {
                throw new ApiException(ErrorCode.LOT_EXPIRY_MISMATCH, no, existing.getExpiryDate(), expiry);
            }
            if (trackExpiry && existing.getExpiryDate() == null && expiry == null) {
                throw new ApiException(ErrorCode.EXPIRY_REQUIRED, p.getSku());
            }
            return existing;
        }
        if (trackExpiry && expiry == null) {
            throw new ApiException(ErrorCode.EXPIRY_REQUIRED, p.getSku());
        }
        // Two docks may receive the same new lot at once: let the unique constraint decide, then read it back
        jdbc.update("""
                insert into lots (product_id, lot_no, mfg_date, expiry_date, supplier_id, status, created_by)
                values (?, ?, ?, ?, ?, 'ACTIVE', ?)
                on conflict on constraint uq_lots_product_lot_no do nothing
                """, p.getId(), no, mfg, expiry, supplierId, CurrentUser.idOrNull());
        Lot lot = findLot(p.getId(), no);
        if (expiry != null && lot.getExpiryDate() != null && !expiry.equals(lot.getExpiryDate())) {
            throw new ApiException(ErrorCode.LOT_EXPIRY_MISMATCH, no, lot.getExpiryDate(), expiry);
        }
        return lot;
    }

    Lot findLot(Long productId, String lotNo) {
        return lots.findOne(Specs.<Lot>eq("productId", productId).and(Specs.eq("lotNo", lotNo))).orElse(null);
    }

    private boolean lowShelfLife(Product p, LocalDate expiry, Long warehouseId) {
        if (expiry == null) {
            return false;
        }
        long left = ChronoUnit.DAYS.between(LocalDate.now(BUSINESS_ZONE), expiry);
        if (left <= 0) {
            return true;
        }
        if (p.getShelfLifeDays() == null || p.getShelfLifeDays() <= 0) {
            return false;
        }
        BigDecimal min = settings.number(SettingsService.MIN_SHELF_LIFE_PERCENT, warehouseId, p.getOwnerId(), new BigDecimal("70"));
        BigDecimal pct = BigDecimal.valueOf(left).multiply(HUNDRED).divide(BigDecimal.valueOf(p.getShelfLifeDays()), 2, RoundingMode.HALF_UP);
        return pct.compareTo(min) < 0;
    }

    private Receipt open(Long id) {
        Receipt r = get(id);
        if (r.getStatus() != ReceiptStatus.IN_PROGRESS) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.receiptClosed", r.getReceiptNo()));
        }
        return r;
    }

    private ReceiptLine line(Receipt r, Long lineId) {
        ReceiptLine rl = receiptLines.findById(lineId).orElseThrow(() -> ApiException.notFound("receiptLine", lineId));
        if (!rl.getReceiptId().equals(r.getId())) {
            throw ApiException.notFound("receiptLine", lineId);
        }
        return rl;
    }

    @Transactional(readOnly = true)
    public List<ReceiptLine> lineEntities(Long receiptId) {
        return lines(receiptId);
    }

    private List<ReceiptLine> lines(Long receiptId) {
        return receiptLines.findAll(Specs.<ReceiptLine>eq("receiptId", receiptId), Sort.by("id"));
    }

    private String userName(Long userId) {
        if (userId == null) {
            return null;
        }
        List<String> r = jdbc.queryForList("select coalesce(full_name, username) from users where id = ?", String.class, userId);
        return r.isEmpty() ? null : r.get(0);
    }

    /** Receiving docks of a warehouse: locations in its RECEIVING zones. */
    @Transactional(readOnly = true)
    public List<com.wms.inbound.web.InboundDtos.DockView> docks(Long warehouseId) {
        CurrentUser.requireWarehouse(warehouseId);
        return jdbc.query("""
                select l.id, l.code, z.code from locations l join zones z on z.id = l.zone_id
                where l.warehouse_id = ? and z.zone_type = 'RECEIVING' and l.status = 'AVAILABLE' order by l.code""",
                (rs, i) -> new com.wms.inbound.web.InboundDtos.DockView(rs.getLong(1), rs.getString(2), rs.getString(3)), warehouseId);
    }

    /** Ids of every receipt line of an order (their putaway tasks reference them). */
    @Transactional(readOnly = true)
    public List<Long> lineIdsOfOrder(Long orderId) {
        return jdbc.queryForList("""
                select rl.id from receipt_lines rl join receipts r on r.id = rl.receipt_id where r.inbound_order_id = ?""",
                Long.class, orderId);
    }

    private ReceiptLineView lineView(ReceiptLine l, Product p, Lot lot, Location loc, String scannedBy, List<String> serialNos) {
        String lpnNo = l.getLpnId() == null ? null
                : jdbc.queryForList("select lpn_no from lpns where id = ?", String.class, l.getLpnId()).stream().findFirst().orElse(null);
        return new ReceiptLineView(l.getId(), l.getInboundOrderLineId(), p.getId(), p.getSku(), p.getName(),
                l.getLotId(), lot == null ? null : lot.getLotNo(), lot == null ? null : lot.getExpiryDate(),
                loc.getId(), loc.getCode(), l.getQty(), l.getDamagedQty(), l.getQcStatus(), l.getCreatedAt(), scannedBy,
                serialNos, l.getLpnId(), lpnNo);
    }
}

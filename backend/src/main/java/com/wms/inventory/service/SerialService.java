package com.wms.inventory.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.web.PageResponse;
import com.wms.inventory.domain.SerialStatus;
import com.wms.masterdata.domain.Product;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Serial numbers of products with track_serial (design doc 8.25). Serials are captured where a unit enters or leaves
 * the warehouse: receipt, picking (setting outbound.serialAtPick), packing (and shipping), customer returns. Bin moves inside the warehouse are not tracked
 * per serial. Every change writes a serial_events row, which is also how a mistaken scan is undone exactly.
 */
@Service
@Transactional
public class SerialService {

    /** A serial row as the services need it. */
    public record Serial(Long id, Long productId, String serialNo, SerialStatus status, Long warehouseId, Long lotId,
                         Long outboundOrderLineId, Long packageId) {
    }

    public record SerialRow(Long id, String serialNo, Long productId, String sku, String productName, SerialStatus status,
                            Long warehouseId, String warehouseCode, String lotNo, String orderNo, String customerName,
                            Instant receivedAt, Instant shippedAt) {
    }

    public record SerialEvent(Long id, String event, String fromStatus, String toStatus, String warehouseCode,
                              String refType, Long refId, String refNo, Instant at, String by) {
    }

    public record SerialDetail(SerialRow serial, String packageNo, String receiptNo, String returnNo, List<SerialEvent> events) {
    }

    private final JdbcTemplate jdbc;

    public SerialService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------- input

    /** Upper-cased, trimmed serials; their count must be the (whole) quantity and none may repeat. */
    public static List<String> parse(Product p, List<String> raw, BigDecimal qty) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String r : raw == null ? List.<String>of() : raw) {
            String s = normalize(r);
            if (s == null) {
                continue;
            }
            if (!seen.add(s)) {
                throw new ApiException(ErrorCode.SERIAL_DUPLICATE, s);
            }
            out.add(s);
        }
        if (qty.stripTrailingZeros().scale() > 0 || qty.compareTo(BigDecimal.valueOf(out.size())) != 0) {
            throw new ApiException(ErrorCode.SERIAL_COUNT_MISMATCH, p.getSku(), qty.stripTrailingZeros().toPlainString(), out.size());
        }
        return out;
    }

    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toUpperCase(Locale.ROOT);
        if (s.isEmpty()) {
            return null;
        }
        if (s.length() > 64 || s.chars().anyMatch(c -> c < 33 || c == 127)) {
            throw new ApiException(ErrorCode.SERIAL_INVALID, s);
        }
        return s;
    }

    // ---------- counting

    /**
     * A serial scanned by a stock count (design doc 8.10): unknown or out of stock on the books is fine (the count
     * finds it), a unit packed in a carton or in an open return is refused. Returns null when unknown.
     */
    public Serial forCount(Product p, String serialNo) {
        Serial x = find(p.getId(), serialNo, false);
        if (x != null && (x.status() == SerialStatus.PACKED || x.status() == SerialStatus.IN_RETURN)) {
            throw notAvailable(p, x);
        }
        return x;
    }

    /** Count completion: a serial seen on the shelf is in stock in the counted warehouse, in the lot it was counted in. */
    public void foundByCount(Product p, String serialNo, Long warehouseId, Long lotId, Long countId, String countNo) {
        Serial x = find(p.getId(), serialNo, true);
        if (x == null) {
            Long id = jdbc.queryForObject("""
                    insert into serial_numbers (product_id, serial_no, status, warehouse_id, lot_id, received_at, created_by)
                    values (?, ?, 'IN_STOCK', ?, ?, now(), ?) returning id""", Long.class, p.getId(), serialNo, warehouseId, lotId,
                    CurrentUser.idOrNull());
            event(id, "COUNT_FOUND", null, SerialStatus.IN_STOCK, warehouseId, "CYCLE_COUNT", countId, countNo);
            return;
        }
        if (x.status() == SerialStatus.IN_STOCK && x.warehouseId().equals(warehouseId)) {
            return;
        }
        if (x.status() == SerialStatus.PACKED || x.status() == SerialStatus.IN_RETURN) {
            // Packed or returned since it was scanned: the later document wins
            throw notAvailable(p, x);
        }
        jdbc.update("""
                update serial_numbers set status = 'IN_STOCK', warehouse_id = ?, lot_id = ?, version = version + 1, updated_at = now(),
                  updated_by = ? where id = ?""", warehouseId, lotId, CurrentUser.idOrNull(), x.id());
        event(x.id(), "COUNT_FOUND", x.status(), SerialStatus.IN_STOCK, warehouseId, "CYCLE_COUNT", countId, countNo);
    }

    /** Count completion: a serial in stock on the books that the count did not find. */
    public void missingByCount(Long serialId, Long countId, String countNo) {
        for (Serial x : where("id = ? and status = 'IN_STOCK'", serialId)) {
            jdbc.update("update serial_numbers set status = 'MISSING', version = version + 1, updated_at = now(), updated_by = ? where id = ?",
                    CurrentUser.idOrNull(), x.id());
            event(x.id(), "COUNT_MISSING", SerialStatus.IN_STOCK, SerialStatus.MISSING, x.warehouseId(), "CYCLE_COUNT", countId, countNo);
        }
    }

    // ---------- receipt

    /**
     * Units arriving: a new serial is created; one that left before (shipped, returned to vendor) comes back in.
     * A serial already in a warehouse is a duplicate scan or a wrong label and is refused.
     */
    public void receive(Product p, Long warehouseId, Long lotId, Long receiptId, Long receiptLineId, String receiptNo, List<String> serials) {
        for (String s : serials) {
            Serial x = find(p.getId(), s, true);
            if (x == null) {
                Long id = jdbc.queryForObject("""
                        insert into serial_numbers (product_id, serial_no, status, warehouse_id, lot_id, receipt_line_id, received_at, created_by)
                        values (?, ?, 'IN_STOCK', ?, ?, ?, now(), ?) returning id""", Long.class,
                        p.getId(), s, warehouseId, lotId, receiptLineId, CurrentUser.idOrNull());
                event(id, "RECEIVED", null, SerialStatus.IN_STOCK, warehouseId, "RECEIPT", receiptId, receiptNo);
            } else if (x.status() == SerialStatus.SHIPPED || x.status() == SerialStatus.RETURNED_TO_VENDOR || x.status() == SerialStatus.MISSING) {
                jdbc.update("""
                        update serial_numbers set status = 'IN_STOCK', warehouse_id = ?, lot_id = ?, receipt_line_id = ?, received_at = now(),
                          version = version + 1, updated_at = now(), updated_by = ? where id = ?""",
                        warehouseId, lotId, receiptLineId, CurrentUser.idOrNull(), x.id());
                event(x.id(), "RECEIVED", x.status(), SerialStatus.IN_STOCK, warehouseId, "RECEIPT", receiptId, receiptNo);
            } else {
                throw notAvailable(p, x);
            }
        }
    }

    /** Undoes the serials of a deleted receipt line: new ones disappear, returning ones get their earlier status back. */
    public void reverseReceipt(Long receiptId, Long receiptLineId, String receiptNo) {
        for (Serial x : where("receipt_line_id = ? and status = 'IN_STOCK'", receiptLineId)) {
            undo(x, "RECEIVED", "RECEIPT_REVERSED", "RECEIPT", receiptId, receiptNo, "receipt_line_id = null");
        }
    }

    /** Serials received per receipt line, for the receipt view. */
    @Transactional(readOnly = true)
    public Map<Long, List<String>> ofReceiptLines(Collection<Long> lineIds) {
        Map<Long, List<String>> out = new java.util.HashMap<>();
        if (lineIds.isEmpty()) {
            return out;
        }
        jdbc.query("select receipt_line_id, serial_no from serial_numbers where receipt_line_id = any(?) order by id", rs -> {
            out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
        }, (Object) lineIds.toArray(new Long[0]));
        return out;
    }

    // ---------- picking

    /**
     * Checks serials scanned at picking. A known serial must be in stock in the warehouse (or MISSING: it turned up)
     * and, when its lot is known, be of the lot picked. An unknown one is accepted and captured, as at packing.
     */
    public List<Serial> forPicking(Product p, Long warehouseId, Long lotId, List<String> serials) {
        List<Serial> out = new ArrayList<>();
        for (String s : serials) {
            Serial x = find(p.getId(), s, true);
            if (x == null) {
                out.add(new Serial(null, p.getId(), s, null, warehouseId, lotId, null, null));
                continue;
            }
            if (x.status() != SerialStatus.MISSING && (x.status() != SerialStatus.IN_STOCK || !x.warehouseId().equals(warehouseId))) {
                throw notAvailable(p, x);
            }
            if (x.lotId() != null && lotId != null && !x.lotId().equals(lotId)) {
                throw new ApiException(ErrorCode.WRONG_LOT, lotNo(x.lotId()) + " (" + x.serialNo() + ")", lotNo(lotId));
            }
            out.add(x);
        }
        return out;
    }

    /** A unit taken from the bin for an order line: PICKED until it is packed, or released when the order is cancelled. */
    public void pick(Serial x, Long warehouseId, Long orderLineId, Long lotId, Long taskId, String taskNo) {
        Long id = x.id();
        if (id == null) {
            id = jdbc.queryForObject("""
                    insert into serial_numbers (product_id, serial_no, status, warehouse_id, lot_id, outbound_order_line_id, created_by)
                    values (?, ?, 'PICKED', ?, ?, ?, ?) returning id""", Long.class,
                    x.productId(), x.serialNo(), warehouseId, lotId, orderLineId, CurrentUser.idOrNull());
        } else {
            jdbc.update("""
                    update serial_numbers set status = 'PICKED', warehouse_id = ?, outbound_order_line_id = ?, lot_id = ?, package_id = null,
                      version = version + 1, updated_at = now(), updated_by = ? where id = ?""",
                    warehouseId, orderLineId, lotId, CurrentUser.idOrNull(), id);
        }
        event(id, "PICKED", x.status(), SerialStatus.PICKED, warehouseId, "TASK", taskId, taskNo);
    }

    /** Order cancelled: units picked for it and not packed are back in stock (the goods go back by MOVE task). */
    public void releasePicked(Collection<Long> orderLineIds, Long orderId, String orderNo) {
        if (orderLineIds.isEmpty()) {
            return;
        }
        for (Serial x : where("status = 'PICKED' and outbound_order_line_id in (" + ids(orderLineIds) + ")")) {
            jdbc.update("""
                    update serial_numbers set status = 'IN_STOCK', outbound_order_line_id = null, version = version + 1,
                      updated_at = now(), updated_by = ? where id = ?""", CurrentUser.idOrNull(), x.id());
            event(x.id(), "UNPICKED", SerialStatus.PICKED, SerialStatus.IN_STOCK, x.warehouseId(), "OUTBOUND_ORDER", orderId, orderNo);
        }
    }

    /** Serials picked and not packed yet, per order line, for the packing screen. */
    @Transactional(readOnly = true)
    public Map<Long, List<String>> pickedOf(Collection<Long> orderLineIds) {
        Map<Long, List<String>> out = new java.util.LinkedHashMap<>();
        if (!orderLineIds.isEmpty()) {
            jdbc.query("select outbound_order_line_id, serial_no from serial_numbers where status = 'PICKED' and outbound_order_line_id in ("
                    + ids(orderLineIds) + ") order by serial_no", rs -> {
                        out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                    });
        }
        return out;
    }

    // ---------- packing and shipping

    /**
     * Checks serials before packing. When serials of the product were scanned at picking for the order (PICKED on one
     * of orderLineIds), only those are packed: a unit picked for another order of the same wave (a batch pick shares
     * units out by quantity, sorting may put another unit in the slot) is swapped with a unit of this order of the
     * same lot; anything else is SERIAL_NOT_PICKED. Otherwise a known serial must be in stock in the order's
     * warehouse, and an unknown one is accepted: the unit came in without a serial (opening stock, adjustment, before
     * tracking was switched on) and is captured now. Returns the serials (id null when unknown) with the order line
     * a picked one belongs to.
     */
    public List<Serial> forPacking(Product p, Long warehouseId, Collection<Long> orderLineIds, Long waveId, List<String> serials) {
        List<Serial> waiting = where("status = 'PICKED' and outbound_order_line_id in (" + ids(orderLineIds) + ")");
        Set<String> scanned = new java.util.HashSet<>(serials);
        Set<Long> swapped = new java.util.HashSet<>();
        List<Serial> out = new ArrayList<>();
        for (String s : serials) {
            Serial x = find(p.getId(), s, true);
            if (!waiting.isEmpty()) {
                if (x != null && x.status() == SerialStatus.PICKED && orderLineIds.contains(x.outboundOrderLineId())) {
                    out.add(x);
                    continue;
                }
                if (x != null && x.status() == SerialStatus.PICKED && waveId != null && waveId.equals(waveOf(x.outboundOrderLineId()))) {
                    Serial y = waiting.stream().filter(w -> !scanned.contains(w.serialNo()) && !swapped.contains(w.id())
                            && java.util.Objects.equals(w.lotId(), x.lotId())).findFirst().orElse(null);
                    if (y != null) {
                        // The other order gets this order's unit: both stay PICKED, only the order lines change hands
                        swapped.add(y.id());
                        jdbc.update("update serial_numbers set outbound_order_line_id = ?, version = version + 1, updated_at = now(), "
                                + "updated_by = ? where id = ?", x.outboundOrderLineId(), CurrentUser.idOrNull(), y.id());
                        out.add(new Serial(x.id(), x.productId(), x.serialNo(), x.status(), x.warehouseId(), x.lotId(),
                                y.outboundOrderLineId(), x.packageId()));
                        continue;
                    }
                }
                if (x != null && x.status() == SerialStatus.IN_STOCK && x.warehouseId().equals(warehouseId) && waveId != null
                        && releasedInWave(x.id(), waveId)) {
                    // A unit of an order of the same wave cancelled after sorting, left in this order's slot: it takes
                    // the place of one of this order's picked units, which is in the cancelled order's slot and goes
                    // back to storage with that order's goods
                    Serial y = waiting.stream().filter(w -> !scanned.contains(w.serialNo()) && !swapped.contains(w.id())
                            && java.util.Objects.equals(w.lotId(), x.lotId())).findFirst().orElse(null);
                    if (y != null) {
                        swapped.add(y.id());
                        String[] ref = orderRef(y.outboundOrderLineId());
                        jdbc.update("""
                                update serial_numbers set status = 'IN_STOCK', outbound_order_line_id = null, version = version + 1,
                                  updated_at = now(), updated_by = ? where id = ?""", CurrentUser.idOrNull(), y.id());
                        event(y.id(), "UNPICKED", SerialStatus.PICKED, SerialStatus.IN_STOCK, y.warehouseId(), "OUTBOUND_ORDER",
                                Long.valueOf(ref[0]), ref[1]);
                        jdbc.update("""
                                update serial_numbers set status = 'PICKED', outbound_order_line_id = ?, version = version + 1,
                                  updated_at = now(), updated_by = ? where id = ?""", y.outboundOrderLineId(), CurrentUser.idOrNull(), x.id());
                        event(x.id(), "PICKED", SerialStatus.IN_STOCK, SerialStatus.PICKED, x.warehouseId(), "OUTBOUND_ORDER",
                                Long.valueOf(ref[0]), ref[1]);
                        out.add(new Serial(x.id(), x.productId(), x.serialNo(), SerialStatus.PICKED, x.warehouseId(), x.lotId(),
                                y.outboundOrderLineId(), x.packageId()));
                        continue;
                    }
                }
                List<String> expected = waiting.stream().map(Serial::serialNo).filter(w -> !scanned.contains(w)).limit(5).toList();
                throw new ApiException(ErrorCode.SERIAL_NOT_PICKED, s, p.getSku(), expected.isEmpty() ? "—" : String.join(", ", expected));
            }
            if (x == null) {
                out.add(new Serial(null, p.getId(), s, null, warehouseId, null, null, null));
                continue;
            }
            // A unit a count could not find is accepted again when it turns up at packing
            if (x.status() == SerialStatus.MISSING) {
                out.add(x);
                continue;
            }
            if (x.status() != SerialStatus.IN_STOCK || !x.warehouseId().equals(warehouseId)) {
                throw notAvailable(p, x);
            }
            out.add(x);
        }
        return out;
    }

    /** Puts a serial into a carton line; the lot becomes the lot packed (what the books say was picked). */
    public void pack(Serial x, Long packageId, String packageNo, Long orderLineId, Long lotId) {
        Long id = x.id();
        if (id == null) {
            id = jdbc.queryForObject("""
                    insert into serial_numbers (product_id, serial_no, status, warehouse_id, lot_id, package_id, outbound_order_line_id, created_by)
                    values (?, ?, 'PACKED', ?, ?, ?, ?, ?) returning id""", Long.class,
                    x.productId(), x.serialNo(), x.warehouseId(), lotId, packageId, orderLineId, CurrentUser.idOrNull());
        } else {
            jdbc.update("""
                    update serial_numbers set status = 'PACKED', package_id = ?, outbound_order_line_id = ?, lot_id = ?, version = version + 1,
                      updated_at = now(), updated_by = ? where id = ?""", packageId, orderLineId, lotId, CurrentUser.idOrNull(), id);
        }
        event(id, "PACKED", x.status(), SerialStatus.PACKED, x.warehouseId(), "PACKAGE", packageId, packageNo);
    }

    /**
     * A carton line taken out again: serials scanned at picking go back to PICKED on their order line (the units are
     * still at the packing table), the others back in stock.
     */
    public void unpack(Long packageId, String packageNo, Long orderLineId, Long lotId) {
        unpack(packageId, packageNo, where("package_id = ? and outbound_order_line_id = ? and lot_id is not distinct from ? and status = 'PACKED'",
                packageId, orderLineId, lotId), true);
    }

    /** A carton removed with its order (cancellation): every serial in it is back in stock. */
    public void unpackAll(Long packageId, String packageNo) {
        unpack(packageId, packageNo, where("package_id = ? and status = 'PACKED'", packageId), false);
    }

    private void unpack(Long packageId, String packageNo, List<Serial> xs, boolean keepPicked) {
        for (Serial x : xs) {
            boolean picked = keepPicked && "PICKED".equals(jdbc.queryForList("""
                    select from_status from serial_events where serial_id = ? and event = 'PACKED' order by id desc limit 1""",
                    String.class, x.id()).stream().findFirst().orElse(null));
            jdbc.update("update serial_numbers set status = ?, package_id = null"
                            + (picked ? "" : ", outbound_order_line_id = null")
                            + ", version = version + 1, updated_at = now(), updated_by = ? where id = ?",
                    picked ? "PICKED" : "IN_STOCK", CurrentUser.idOrNull(), x.id());
            event(x.id(), "UNPACKED", SerialStatus.PACKED, picked ? SerialStatus.PICKED : SerialStatus.IN_STOCK, x.warehouseId(),
                    "PACKAGE", packageId, packageNo);
        }
    }

    /** Serials per carton, keyed by order line and lot ("lineId:lotId"), for the packing view. */
    @Transactional(readOnly = true)
    public Map<String, List<String>> ofPackage(Long packageId) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        jdbc.query("select outbound_order_line_id, lot_id, serial_no from serial_numbers where package_id = ? and status in ('PACKED', 'SHIPPED') order by id",
                rs -> {
                    out.computeIfAbsent(rs.getLong(1) + ":" + rs.getObject(2), k -> new ArrayList<>()).add(rs.getString(3));
                }, packageId);
        return out;
    }

    /**
     * Every serial-tracked carton line must carry one serial per unit before it ships (it may not, if tracking was
     * switched on after packing): the carton is reopened and the line packed again.
     */
    @Transactional(readOnly = true)
    public void requireComplete(Collection<Long> packageIds) {
        for (Long pk : packageIds) {
            List<Map<String, Object>> bad = jdbc.queryForList("""
                    select p.sku, x.package_no, sum(i.qty) qty,
                           (select count(*) from serial_numbers s where s.package_id = i.package_id
                              and s.outbound_order_line_id = i.outbound_order_line_id and s.status = 'PACKED') serials
                    from package_items i join products p on p.id = i.product_id and p.track_serial
                    join packages x on x.id = i.package_id
                    where i.package_id = ?
                    group by p.sku, x.package_no, i.package_id, i.outbound_order_line_id
                    having sum(i.qty) <> (select count(*) from serial_numbers s where s.package_id = i.package_id
                              and s.outbound_order_line_id = i.outbound_order_line_id and s.status = 'PACKED')""", pk);
            if (!bad.isEmpty()) {
                Map<String, Object> b = bad.get(0);
                throw new ApiException(ErrorCode.SERIAL_COUNT_MISMATCH, b.get("sku") + " (" + b.get("package_no") + ")",
                        ((BigDecimal) b.get("qty")).stripTrailingZeros().toPlainString(), b.get("serials"));
            }
        }
    }

    public void ship(Collection<Long> packageIds, Long shipmentId, String shipmentNo) {
        for (Long pk : packageIds) {
            for (Serial x : where("package_id = ? and status = 'PACKED'", pk)) {
                jdbc.update("""
                        update serial_numbers set status = 'SHIPPED', shipped_at = now(), version = version + 1, updated_at = now(),
                          updated_by = ? where id = ?""", CurrentUser.idOrNull(), x.id());
                event(x.id(), "SHIPPED", SerialStatus.PACKED, SerialStatus.SHIPPED, x.warehouseId(), "SHIPMENT", shipmentId, shipmentNo);
            }
        }
    }

    // ---------- customer returns

    /**
     * Units coming back from a customer. With an original order, each serial must have been shipped on that order
     * line. Without one, an unknown serial is accepted (sold before the system, or by another channel) with a warning.
     */
    public List<String> returned(Product p, Long warehouseId, Long lotId, Long returnId, Long returnLineId, String returnNo,
                                 Long outboundOrderId, String orderNo, List<String> serials) {
        List<String> warnings = new ArrayList<>();
        for (String s : serials) {
            Serial x = find(p.getId(), s, true);
            if (x == null) {
                if (outboundOrderId != null) {
                    throw new ApiException(ErrorCode.SERIAL_NOT_ON_ORDER, s, orderNo);
                }
                Long id = jdbc.queryForObject("""
                        insert into serial_numbers (product_id, serial_no, status, warehouse_id, lot_id, return_order_line_id, created_by)
                        values (?, ?, 'IN_RETURN', ?, ?, ?, ?) returning id""", Long.class,
                        p.getId(), s, warehouseId, lotId, returnLineId, CurrentUser.idOrNull());
                event(id, "RETURNED", null, SerialStatus.IN_RETURN, warehouseId, "RETURN_ORDER", returnId, returnNo);
                if (!warnings.contains("SERIAL_UNKNOWN")) {
                    warnings.add("SERIAL_UNKNOWN");
                }
                continue;
            }
            if (x.status() != SerialStatus.SHIPPED) {
                throw notAvailable(p, x);
            }
            if (outboundOrderId != null && (x.outboundOrderLineId() == null || !outboundOrderId.equals(jdbc.queryForObject(
                    "select outbound_order_id from outbound_order_lines where id = ?", Long.class, x.outboundOrderLineId())))) {
                throw new ApiException(ErrorCode.SERIAL_NOT_ON_ORDER, s, orderNo);
            }
            jdbc.update("""
                    update serial_numbers set status = 'IN_RETURN', warehouse_id = ?, lot_id = coalesce(?, lot_id), return_order_line_id = ?,
                      return_line_result_id = null, version = version + 1, updated_at = now(), updated_by = ? where id = ?""",
                    warehouseId, lotId, returnLineId, CurrentUser.idOrNull(), x.id());
            event(x.id(), "RETURNED", SerialStatus.SHIPPED, SerialStatus.IN_RETURN, warehouseId, "RETURN_ORDER", returnId, returnNo);
        }
        return warnings;
    }

    public void reverseReturn(Long returnId, Long returnLineId, String returnNo) {
        for (Serial x : where("return_order_line_id = ? and status = 'IN_RETURN'", returnLineId)) {
            undo(x, "RETURNED", "RETURN_REVERSED", "RETURN_ORDER", returnId, returnNo,
                    "return_order_line_id = null, return_line_result_id = null");
        }
    }

    @Transactional(readOnly = true)
    public List<String> ofReturnLine(Long returnLineId) {
        return jdbc.queryForList("select serial_no from serial_numbers where return_order_line_id = ? and status = 'IN_RETURN' order by id",
                String.class, returnLineId);
    }

    /** Ties the inspected serials to their result row (only needed when a line's units get different dispositions). */
    public void assignResult(Long returnLineId, Long resultId, List<String> serials, Long productId) {
        for (String s : serials) {
            int n = jdbc.update("""
                    update serial_numbers set return_line_result_id = ? where product_id = ? and serial_no = ?
                      and return_order_line_id = ? and status = 'IN_RETURN'""", resultId, productId, s, returnLineId);
            if (n == 0) {
                throw new ApiException(ErrorCode.SERIAL_NOT_FOUND, s, "—");
            }
        }
    }

    public void clearResults(Long returnLineId) {
        jdbc.update("update serial_numbers set return_line_result_id = null where return_order_line_id = ?", returnLineId);
    }

    /** Applies a closed return's disposition: back in stock, scrapped or sent back to the vendor. */
    public void dispose(Long returnId, Long returnLineId, Long resultId, boolean wholeLine, SerialStatus to, String event, String returnNo) {
        List<Serial> xs = wholeLine ? where("return_order_line_id = ? and status = 'IN_RETURN'", returnLineId)
                : where("return_line_result_id = ? and status = 'IN_RETURN'", resultId);
        for (Serial x : xs) {
            jdbc.update("update serial_numbers set status = ?, version = version + 1, updated_at = now(), updated_by = ? where id = ?",
                    to.name(), CurrentUser.idOrNull(), x.id());
            event(x.id(), event, SerialStatus.IN_RETURN, to, x.warehouseId(), "RETURN_ORDER", returnId, returnNo);
        }
    }

    // ---------- lookup

    @Transactional(readOnly = true)
    public PageResponse<SerialRow> search(String q, Long productId, SerialStatus status, Long warehouseId, int page, int size) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        List<Object> args = new ArrayList<>();
        String term = q == null ? null : q.trim().toUpperCase(Locale.ROOT);
        if (term != null && !term.isEmpty()) {
            where.append(" and (s.serial_no like ? or upper(p.sku) like ?)");
            args.add("%" + term.replace("%", "") + "%");
            args.add("%" + term.replace("%", "") + "%");
        }
        if (productId != null) {
            where.append(" and s.product_id = ?");
            args.add(productId);
        }
        if (status != null) {
            where.append(" and s.status = ?");
            args.add(status.name());
        }
        if (warehouseId != null) {
            CurrentUser.requireWarehouse(warehouseId);
            where.append(" and s.warehouse_id = ?");
            args.add(warehouseId);
        } else if (!CurrentUser.require().allWarehouses()) {
            List<Long> whs = List.copyOf(CurrentUser.require().warehouseIds());
            if (whs.isEmpty()) {
                return new PageResponse<>(List.of(), page, size, 0, 0);
            }
            where.append(" and s.warehouse_id in (").append(String.join(",", whs.stream().map(x -> "?").toList())).append(")");
            args.addAll(whs);
        }
        long total = jdbc.queryForObject("select count(*) from serial_numbers s join products p on p.id = s.product_id" + where,
                Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<SerialRow> rows = jdbc.query(SELECT + where + " order by coalesce(s.updated_at, s.created_at) desc, s.id desc limit ? offset ?",
                (rs, i) -> row(rs), pageArgs.toArray());
        return new PageResponse<>(rows, page, size, total, (int) ((total + size - 1) / size));
    }

    @Transactional(readOnly = true)
    public SerialDetail get(Long id) {
        List<SerialRow> rows = jdbc.query(SELECT + " where s.id = ?", (rs, i) -> row(rs), id);
        if (rows.isEmpty()) {
            throw ApiException.notFound("serial", id);
        }
        SerialRow r = rows.get(0);
        CurrentUser.requireWarehouse(r.warehouseId());
        Map<String, Object> refs = jdbc.queryForMap("""
                select (select package_no from packages where id = s.package_id) package_no,
                       (select x.receipt_no from receipt_lines l join receipts x on x.id = l.receipt_id where l.id = s.receipt_line_id) receipt_no,
                       (select x.return_no from return_order_lines l join return_orders x on x.id = l.return_order_id
                         where l.id = s.return_order_line_id) return_no
                from serial_numbers s where s.id = ?""", id);
        List<SerialEvent> events = jdbc.query("""
                select e.id, e.event, e.from_status, e.to_status, w.code, e.ref_type, e.ref_id, e.ref_no, e.created_at,
                       coalesce(u.full_name, u.username)
                from serial_events e join warehouses w on w.id = e.warehouse_id left join users u on u.id = e.created_by
                where e.serial_id = ? order by e.id""", (rs, i) -> new SerialEvent(rs.getLong(1), rs.getString(2),
                rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), (Long) rs.getObject(7), rs.getString(8),
                rs.getTimestamp(9).toInstant(), rs.getString(10)), id);
        return new SerialDetail(r, (String) refs.get("package_no"), (String) refs.get("receipt_no"), (String) refs.get("return_no"), events);
    }

    private static final String SELECT = """
            select s.id, s.serial_no, s.product_id, p.sku, p.name, s.status, s.warehouse_id, w.code, l.lot_no,
                   o.order_no, c.name, s.received_at, s.shipped_at
            from serial_numbers s join products p on p.id = s.product_id join warehouses w on w.id = s.warehouse_id
            left join lots l on l.id = s.lot_id
            left join outbound_order_lines ol on ol.id = s.outbound_order_line_id
            left join outbound_orders o on o.id = ol.outbound_order_id
            left join partners c on c.id = o.customer_id""";

    private static SerialRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp rec = rs.getTimestamp(12);
        Timestamp shp = rs.getTimestamp(13);
        return new SerialRow(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                SerialStatus.valueOf(rs.getString(6)), rs.getLong(7), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getString(11), rec == null ? null : rec.toInstant(), shp == null ? null : shp.toInstant());
    }

    // ---------- helpers

    private static String ids(Collection<Long> ids) {
        return ids.isEmpty() ? "null" : ids.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
    }

    /** Whether the unit's last event released it from a (cancelled) order of this wave. */
    private boolean releasedInWave(Long serialId, Long waveId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select coalesce((select e.event = 'UNPICKED' and e.ref_type = 'OUTBOUND_ORDER'
                                   and exists (select 1 from outbound_orders o where o.id = e.ref_id and o.wave_id = ?
                                                 and o.status = 'CANCELLED')
                                 from serial_events e where e.serial_id = ? order by e.id desc limit 1), false)""",
                Boolean.class, waveId, serialId));
    }

    /** Id and number of the order of an order line. */
    private String[] orderRef(Long orderLineId) {
        return jdbc.queryForObject("""
                select o.id, o.order_no from outbound_order_lines l join outbound_orders o on o.id = l.outbound_order_id where l.id = ?""",
                (rs, i) -> new String[] {rs.getString(1), rs.getString(2)}, orderLineId);
    }

    private Long waveOf(Long orderLineId) {
        return jdbc.queryForList("""
                select o.wave_id from outbound_order_lines l join outbound_orders o on o.id = l.outbound_order_id where l.id = ?""",
                Long.class, orderLineId).stream().findFirst().orElse(null);
    }

    private String lotNo(Long lotId) {
        return jdbc.queryForList("select lot_no from lots where id = ?", String.class, lotId).stream().findFirst().orElse("—");
    }

    private Serial find(Long productId, String serialNo, boolean lock) {
        List<Serial> xs = jdbc.query("select id, product_id, serial_no, status, warehouse_id, lot_id, outbound_order_line_id, package_id "
                + "from serial_numbers where product_id = ? and serial_no = ?" + (lock ? " for update" : ""), (rs, i) -> serial(rs),
                productId, serialNo);
        return xs.isEmpty() ? null : xs.get(0);
    }

    private List<Serial> where(String condition, Object... args) {
        return jdbc.query("select id, product_id, serial_no, status, warehouse_id, lot_id, outbound_order_line_id, package_id "
                + "from serial_numbers where " + condition + " order by id for update", (rs, i) -> serial(rs), args);
    }

    private static Serial serial(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Serial(rs.getLong(1), rs.getLong(2), rs.getString(3), SerialStatus.valueOf(rs.getString(4)), rs.getLong(5),
                (Long) rs.getObject(6), (Long) rs.getObject(7), (Long) rs.getObject(8));
    }

    /**
     * Reverts the last `entered` event of a serial: a serial that did not exist before is deleted with its history,
     * otherwise it gets the status it had before and the reversal is logged.
     */
    private void undo(Serial x, String entered, String reversal, String refType, Long refId, String refNo, String clear) {
        List<Map<String, Object>> last = jdbc.queryForList("""
                select id, from_status from serial_events where serial_id = ? and event = ? order by id desc limit 1""", x.id(), entered);
        String prior = last.isEmpty() ? null : (String) last.get(0).get("from_status");
        if (prior == null) {
            jdbc.update("delete from serial_events where serial_id = ?", x.id());
            jdbc.update("delete from serial_numbers where id = ?", x.id());
            return;
        }
        // The serial goes back to where it was before: the warehouse of the event before the one undone
        Long priorWarehouse = jdbc.queryForList("""
                select warehouse_id from serial_events where serial_id = ? and id < ? order by id desc limit 1""", Long.class,
                x.id(), last.get(0).get("id")).stream().findFirst().orElse(x.warehouseId());
        jdbc.update("update serial_numbers set status = ?, warehouse_id = ?, " + clear
                        + ", version = version + 1, updated_at = now(), updated_by = ? where id = ?",
                prior, priorWarehouse, CurrentUser.idOrNull(), x.id());
        event(x.id(), reversal, x.status(), SerialStatus.valueOf(prior), x.warehouseId(), refType, refId, refNo);
    }

    private void event(Long serialId, String event, SerialStatus from, SerialStatus to, Long warehouseId, String refType, Long refId,
                       String refNo) {
        jdbc.update("""
                insert into serial_events (serial_id, event, from_status, to_status, warehouse_id, ref_type, ref_id, ref_no, created_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)""", serialId, event, from == null ? null : from.name(), to == null ? null : to.name(),
                warehouseId, refType, refId, refNo, CurrentUser.idOrNull());
    }

    private ApiException notAvailable(Product p, Serial x) {
        String wh = jdbc.queryForObject("select code from warehouses where id = ?", String.class, x.warehouseId());
        // The status is shown with its label in the request language
        return new ApiException(ErrorCode.SERIAL_NOT_AVAILABLE, x.serialNo(), p.getSku(),
                new org.springframework.context.support.DefaultMessageSourceResolvable(new String[] {"enum." + x.status().name()}, x.status().name()), wh);
    }

}

package com.wms.outbound.service;

import com.wms.common.data.Specs;
import com.wms.common.i18n.Messages;
import com.wms.common.label.LabelRenderer;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.label.LabelRenderer.DeliveryCaptions;
import com.wms.common.label.LabelRenderer.DeliveryLine;
import com.wms.common.label.LabelRenderer.DeliveryNote;
import com.wms.common.label.LabelRenderer.ShippingCaptions;
import com.wms.common.label.LabelRenderer.ShippingLabel;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.Lot;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.LotRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.UomRepository;
import com.wms.masterdata.repository.WarehouseRepository;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.Shipment;
import com.wms.outbound.domain.ShippingPackage;
import com.wms.outbound.domain.ShippingPackageItem;
import com.wms.outbound.domain.Wave;
import com.wms.outbound.repository.OutboundOrderRepository;
import com.wms.outbound.repository.ShipmentRepository;
import com.wms.outbound.repository.ShippingPackageItemRepository;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.domain.WarehouseTaskStatus;
import com.wms.task.repository.WarehouseTaskRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Printed outbound documents: carton shipping labels, the wave pick list and the delivery note (design doc 8.8, 8.16). */
@Service
@Transactional(readOnly = true)
public class OutboundDocumentService {

    private final com.wms.masterdata.service.OwnerService owners;

    private final LabelRenderer renderer;
    private final OutboundOrderService orders;
    private final OutboundOrderRepository orderRepo;
    private final PackingService packing;
    private final ShippingPackageItemRepository items;
    private final ShipmentRepository shipments;
    private final WarehouseTaskRepository tasks;
    private final WarehouseRepository warehouses;
    private final ProductRepository products;
    private final UomRepository uoms;
    private final LocationRepository locations;
    private final LotRepository lots;
    private final Messages messages;
    private final JdbcTemplate jdbc;

    public OutboundDocumentService(com.wms.masterdata.service.OwnerService owners, LabelRenderer renderer, OutboundOrderService orders, OutboundOrderRepository orderRepo,
                                   PackingService packing, ShippingPackageItemRepository items, ShipmentRepository shipments,
                                   WarehouseTaskRepository tasks, WarehouseRepository warehouses, ProductRepository products,
                                   UomRepository uoms, LocationRepository locations, LotRepository lots, Messages messages,
                                   JdbcTemplate jdbc) {
        this.owners = owners;
        this.jdbc = jdbc;
        this.renderer = renderer;
        this.orders = orders;
        this.orderRepo = orderRepo;
        this.packing = packing;
        this.items = items;
        this.shipments = shipments;
        this.tasks = tasks;
        this.warehouses = warehouses;
        this.products = products;
        this.uoms = uoms;
        this.locations = locations;
        this.lots = lots;
        this.messages = messages;
    }

    /** Labels of one carton, or of every carton of the order when packageId is null. */
    public List<ShippingLabel> shippingLabels(Long orderId, Long packageId) {
        OutboundOrder o = orders.get(orderId);
        List<ShippingPackage> all = packing.packagesOf(o.getId());
        String from = owners.sender(o.getOwnerId(), warehouses.findById(o.getWarehouseId()).map(w -> w.getName()).orElse(""));
        List<ShippingLabel> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            ShippingPackage p = all.get(i);
            if (packageId != null && !packageId.equals(p.getId())) {
                continue;
            }
            Shipment s = p.getShipmentId() == null ? null : shipments.findById(p.getShipmentId()).orElse(null);
            StringBuilder contents = new StringBuilder();
            for (ShippingPackageItem it : items.findAll(Specs.<ShippingPackageItem>eq("packageId", p.getId()), Sort.by("id"))) {
                Product pr = products.findById(it.getProductId()).orElseThrow();
                if (!contents.isEmpty()) {
                    contents.append(", ");
                }
                contents.append(pr.getSku()).append(" × ").append(it.getQty().stripTrailingZeros().toPlainString());
            }
            String carrier = orders.partnerName(s != null && s.getCarrierId() != null ? s.getCarrierId() : o.getCarrierId());
            out.add(new ShippingLabel(from, o.getShipToName() != null ? o.getShipToName() : orders.partnerName(o.getCustomerId()),
                    o.getShipToPhone(), o.getShipToAddress(), carrier == null ? "—" : carrier, s == null ? null : s.getTrackingNo(),
                    o.getOrderNo(), o.getExternalRef(), p.getPackageNo(), (i + 1) + "/" + all.size(),
                    p.getWeightKg() == null ? null : p.getWeightKg().stripTrailingZeros().toPlainString() + " kg",
                    contents.toString(), p.getPackageNo() + " · " + LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))));
        }
        return out;
    }

    public ShippingCaptions shippingCaptions() {
        return new ShippingCaptions(messages.get("label.from"), messages.get("label.to"), messages.get("label.carrier"),
                messages.get("label.order"), messages.get("label.carton"), messages.get("label.weight"));
    }

    public byte[] shippingPdf(Long orderId, Long packageId) {
        return renderer.shippingPdf(shippingLabels(orderId, packageId), shippingCaptions());
    }

    public String shippingZpl(Long orderId, Long packageId) {
        return renderer.shippingZpl(shippingLabels(orderId, packageId), shippingCaptions());
    }

    /**
     * Tote labels of the cart slots of a released batch or cluster wave, one per order in slot order (design doc
     * 8.29): the big slot number to find it on the cart, the order barcode to confirm a put and to open the order
     * at the packing station.
     */
    public byte[] cartLabelsPdf(Wave w) {
        List<OutboundOrder> os = orderRepo.findAll(Specs.<OutboundOrder>eq("waveId", w.getId())).stream()
                .filter(o -> o.getSortSlot() != null).sorted(java.util.Comparator.comparing(OutboundOrder::getSortSlot)).toList();
        if (os.isEmpty()) {
            throw new com.wms.common.error.ApiException(com.wms.common.error.ErrorCode.INVALID_STATE,
                    messages.get("state.waveNoSlots", w.getWaveNo()));
        }
        List<com.wms.common.label.LabelRenderer.CartSlotLabel> labels = new ArrayList<>();
        for (OutboundOrder o : os) {
            Map<String, Object> c = jdbc.queryForMap("""
                    select count(*) as lines, coalesce(sum(ordered_qty), 0) as qty from outbound_order_lines where outbound_order_id = ?""",
                    o.getId());
            labels.add(new com.wms.common.label.LabelRenderer.CartSlotLabel(o.getSortSlot(), o.getOrderNo(), o.getShipToName(),
                    messages.get("label.lines") + ": " + c.get("lines") + " · " + messages.get("label.units") + ": "
                            + new BigDecimal(c.get("qty").toString()).stripTrailingZeros().toPlainString(), w.getWaveNo()));
        }
        return renderer.cartSlotPdf(labels, messages.get("label.cartSlot"));
    }

    /** Pick list of a released wave in walk order (the order the tasks were created in), with a tick column. */
    public byte[] pickListPdf(Wave w) {
        List<OutboundOrder> os = orderRepo.findAll(Specs.<OutboundOrder>eq("waveId", w.getId()));
        Map<Long, String> orderNo = new HashMap<>();
        os.forEach(o -> orderNo.put(o.getId(), o.getOrderNo()));
        // Cluster waves: the picker puts into cart slots, so the list says which slot gets how much
        boolean cluster = w.getPickMethod() == com.wms.outbound.domain.PickMethod.CLUSTER;
        Map<Long, Integer> slotOf = new HashMap<>();
        os.forEach(o -> { if (o.getSortSlot() != null) slotOf.put(o.getId(), o.getSortSlot()); });
        // Batch waves: one row per batch pick (its children are not listed), plus the picks that were not grouped
        List<WarehouseTask> ts = os.isEmpty() ? List.of() : tasks.findAll(Specs.<WarehouseTask>eq("taskType", TaskType.PICK)
                .and((r, q, cb) -> cb.or(
                        cb.and(cb.equal(r.get("refType"), WaveService.REF_TYPE), r.get("refId").in(orderNo.keySet()),
                                cb.isNull(r.get("parentTaskId"))),
                        cb.and(cb.equal(r.get("refType"), WaveService.BATCH_REF_TYPE), cb.equal(r.get("refId"), w.getId()))))
                .and((r, q, cb) -> cb.notEqual(r.get("status"), WarehouseTaskStatus.CANCELLED)), Sort.by("id"));
        Map<Long, Long> batchOrders = new HashMap<>();
        for (WarehouseTask t : ts) {
            if (WaveService.BATCH_REF_TYPE.equals(t.getRefType())) {
                batchOrders.put(t.getId(), tasks.findAll(Specs.<WarehouseTask>eq("parentTaskId", t.getId())
                        .and((r, q, cb) -> cb.notEqual(r.get("status"), WarehouseTaskStatus.CANCELLED))).stream()
                        .map(WarehouseTask::getRefId).distinct().count());
            }
        }
        boolean vi = !"en".equals(LocaleContextHolder.getLocale().getLanguage());
        DateTimeFormatter df = DateTimeFormatter.ofPattern(vi ? "dd/MM/yyyy" : "dd MMM yyyy", LocaleContextHolder.getLocale());
        List<List<String>> rows = new ArrayList<>();
        int n = 1;
        BigDecimal total = BigDecimal.ZERO;
        for (WarehouseTask t : ts) {
            Product p = products.findById(t.getProductId()).orElseThrow();
            Location loc = locations.findById(t.getFromLocationId()).orElseThrow();
            Lot lot = t.getLotId() == null ? null : lots.findById(t.getLotId()).orElse(null);
            String uom = uoms.findById(p.getBaseUomId()).map(u -> u.getCode()).orElse("");
            BigDecimal left = t.getQty();
            total = total.add(left);
            rows.add(List.of(String.valueOf(n++), loc.getCode(), p.getSku(), p.getName(), lot == null ? "" : lot.getLotNo(),
                    lot == null || lot.getExpiryDate() == null ? "" : lot.getExpiryDate().format(df),
                    left.stripTrailingZeros().toPlainString() + " " + uom,
                    cluster ? slots(t, slotOf, orderNo) : batchOrders.containsKey(t.getId()) ? "× " + batchOrders.get(t.getId())
                            : orderNo.get(t.getRefId()), t.getTaskNo(), ""));
        }
        String subtitle = warehouses.findById(w.getWarehouseId()).map(x -> x.getCode()).orElse("") + " · "
                + messages.get("label.orders") + ": " + os.size() + " · " + messages.get("label.lines") + ": " + rows.size();
        List<String> header = List.of("#", messages.get("label.location"), "SKU", messages.get("label.product"),
                messages.get("label.lot"), messages.get("label.expiry"), messages.get("label.qty"), messages.get("label.order"),
                messages.get("label.task"), "OK");
        return renderer.tablePdf(messages.get("label.pickList") + " " + w.getWaveNo(), subtitle, w.getWaveNo(), header,
                new float[] {3, 9, 9, 22, 9, 9, 9, 12, 12, 3}, rows);
    }

    /** Cluster pick list cell: "#slot order" for one order, "#slot ×qty, …" for a pick shared by several orders. */
    private String slots(WarehouseTask t, Map<Long, Integer> slotOf, Map<Long, String> orderNo) {
        if (!WaveService.BATCH_REF_TYPE.equals(t.getRefType())) {
            return "#" + slotOf.get(t.getRefId()) + " " + orderNo.get(t.getRefId());
        }
        return tasks.findAll(Specs.<WarehouseTask>eq("parentTaskId", t.getId())
                        .and((r, q, cb) -> cb.notEqual(r.get("status"), WarehouseTaskStatus.CANCELLED))).stream()
                .sorted(java.util.Comparator.comparing(c -> slotOf.getOrDefault(c.getRefId(), 0)))
                .map(c -> "#" + slotOf.get(c.getRefId()) + " ×" + c.getQty().stripTrailingZeros().toPlainString())
                .collect(java.util.stream.Collectors.joining(", "));
    }

    /**
     * Delivery note of an order (design doc 8.8): what was packed, by product and lot, with the cartons holding it and,
     * for serial-tracked goods, every serial. Dated the day the order left (today while it is not shipped yet).
     */
    public byte[] deliveryNotePdf(Long orderId) {
        OutboundOrder o = orders.get(orderId);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select l.id line_id, l.line_no, p.sku, p.name, bu.code uom, pi.lot_id, lo.lot_no, lo.expiry_date, sum(pi.qty) qty,
                       string_agg(distinct pk.package_no, ', ') cartons
                from package_items pi join packages pk on pk.id = pi.package_id
                join outbound_order_lines l on l.id = pi.outbound_order_line_id join products p on p.id = pi.product_id
                join uoms bu on bu.id = p.base_uom_id left join lots lo on lo.id = pi.lot_id
                where pk.outbound_order_id = ?
                group by l.id, l.line_no, p.sku, p.name, bu.code, pi.lot_id, lo.lot_no, lo.expiry_date
                order by l.line_no, lo.lot_no nulls first""", o.getId());
        if (rows.isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.orderNotPacked", o.getOrderNo()));
        }
        boolean vi = !"en".equals(LocaleContextHolder.getLocale().getLanguage());
        DateTimeFormatter df = DateTimeFormatter.ofPattern(vi ? "dd/MM/yyyy" : "dd MMM yyyy", LocaleContextHolder.getLocale());
        List<DeliveryLine> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        int n = 1;
        for (Map<String, Object> r : rows) {
            List<String> serials = jdbc.queryForList("""
                    select s.serial_no from serial_numbers s join packages pk on pk.id = s.package_id
                    where pk.outbound_order_id = ? and s.outbound_order_line_id = ? and s.lot_id is not distinct from ?
                    order by s.serial_no""", String.class, o.getId(), r.get("line_id"), r.get("lot_id"));
            BigDecimal qty = (BigDecimal) r.get("qty");
            total = total.add(qty);
            String lot = (String) r.get("lot_no");
            if (lot != null && r.get("expiry_date") != null) {
                lot += " · " + ((java.sql.Date) r.get("expiry_date")).toLocalDate().format(df);
            }
            lines.add(new DeliveryLine(String.valueOf(n++), (String) r.get("sku"), (String) r.get("name"), lot,
                    qty.stripTrailingZeros().toPlainString() + " " + r.get("uom"), (String) r.get("cartons"), serials));
        }
        List<Map<String, Object>> ships = jdbc.queryForList("""
                select distinct s.shipment_no, s.tracking_no, s.shipped_at, c.name carrier
                from packages pk join shipments s on s.id = pk.shipment_id left join partners c on c.id = s.carrier_id
                where pk.outbound_order_id = ? order by s.shipment_no""", o.getId());
        List<String> carrierParts = new ArrayList<>();
        Instant shippedAt = null;
        for (Map<String, Object> s : ships) {
            String part = s.get("carrier") == null ? (String) s.get("shipment_no") : s.get("carrier") + " (" + s.get("shipment_no") + ")";
            if (s.get("tracking_no") != null) {
                part += " · " + messages.get("label.tracking") + " " + s.get("tracking_no");
            }
            carrierParts.add(part);
            if (s.get("shipped_at") != null) {
                Instant at = ((Timestamp) s.get("shipped_at")).toInstant();
                shippedAt = shippedAt == null || at.isAfter(shippedAt) ? at : shippedAt;
            }
        }
        if (carrierParts.isEmpty() && o.getCarrierId() != null) {
            carrierParts.add(orders.partnerName(o.getCarrierId()));
        }
        ZoneId zone = ZoneId.of("Asia/Ho_Chi_Minh");
        LocalDate date = shippedAt == null ? LocalDate.now(zone) : shippedAt.atZone(zone).toLocalDate();
        var wh = warehouses.findById(o.getWarehouseId()).orElseThrow();
        long cartons = jdbc.queryForObject("""
                select count(distinct pk.id) from packages pk where pk.outbound_order_id = ?
                and exists (select 1 from package_items pi where pi.package_id = pk.id)""", Long.class, o.getId());
        String summary = messages.get("label.deliverySummary", cartons, total.stripTrailingZeros().toPlainString());
        DeliveryNote note = new DeliveryNote(o.getOrderNo(), o.getExternalRef(), date.format(df), owners.sender(o.getOwnerId(), wh.getName()), wh.getAddress(),
                o.getShipToName() != null ? o.getShipToName() : orders.partnerName(o.getCustomerId()), o.getShipToPhone(),
                o.getShipToAddress(), String.join("; ", carrierParts), summary, lines, o.getNote());
        DeliveryCaptions c = new DeliveryCaptions(messages.get("label.deliveryNote"), messages.get("label.from"), messages.get("label.to"),
                messages.get("label.order"), messages.get("label.externalRef"), messages.get("label.date"), messages.get("label.carrier"),
                messages.get("label.product"), messages.get("label.lotCol"), messages.get("label.qtyCol"), messages.get("label.cartons"),
                messages.get("label.serials"), messages.get("label.note"), messages.get("label.sender"), messages.get("label.receiver"),
                messages.get("label.signHint"));
        return renderer.deliveryNotePdf(note, c);
    }
}

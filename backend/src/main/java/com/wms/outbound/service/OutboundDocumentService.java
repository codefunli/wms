package com.wms.outbound.service;

import com.wms.common.data.Specs;
import com.wms.common.i18n.Messages;
import com.wms.common.label.LabelRenderer;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Printed outbound documents: carton shipping labels and the wave pick list (design doc 8.16). */
@Service
@Transactional(readOnly = true)
public class OutboundDocumentService {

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

    public OutboundDocumentService(LabelRenderer renderer, OutboundOrderService orders, OutboundOrderRepository orderRepo,
                                   PackingService packing, ShippingPackageItemRepository items, ShipmentRepository shipments,
                                   WarehouseTaskRepository tasks, WarehouseRepository warehouses, ProductRepository products,
                                   UomRepository uoms, LocationRepository locations, LotRepository lots, Messages messages) {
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
        String from = warehouses.findById(o.getWarehouseId()).map(w -> w.getName()).orElse("");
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

    /** Pick list of a released wave in walk order (the order the tasks were created in), with a tick column. */
    public byte[] pickListPdf(Wave w) {
        List<OutboundOrder> os = orderRepo.findAll(Specs.<OutboundOrder>eq("waveId", w.getId()));
        Map<Long, String> orderNo = new HashMap<>();
        os.forEach(o -> orderNo.put(o.getId(), o.getOrderNo()));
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
                    batchOrders.containsKey(t.getId()) ? "× " + batchOrders.get(t.getId()) : orderNo.get(t.getRefId()), t.getTaskNo(), ""));
        }
        String subtitle = warehouses.findById(w.getWarehouseId()).map(x -> x.getCode()).orElse("") + " · "
                + messages.get("label.orders") + ": " + os.size() + " · " + messages.get("label.lines") + ": " + rows.size();
        List<String> header = List.of("#", messages.get("label.location"), "SKU", messages.get("label.product"),
                messages.get("label.lot"), messages.get("label.expiry"), messages.get("label.qty"), messages.get("label.order"),
                messages.get("label.task"), "OK");
        return renderer.tablePdf(messages.get("label.pickList") + " " + w.getWaveNo(), subtitle, w.getWaveNo(), header,
                new float[] {3, 9, 9, 22, 9, 9, 9, 12, 12, 3}, rows);
    }
}

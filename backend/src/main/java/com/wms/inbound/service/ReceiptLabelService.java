package com.wms.inbound.service;

import com.wms.common.i18n.Messages;
import com.wms.common.label.Gs1;
import com.wms.common.label.LabelRenderer;
import com.wms.common.label.LabelRenderer.Captions;
import com.wms.common.label.LabelRenderer.ItemLabel;
import com.wms.inbound.domain.InboundOrder;
import com.wms.inbound.domain.Receipt;
import com.wms.inbound.domain.ReceiptLine;
import com.wms.inventory.domain.StockStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Receiving labels: one per pallet / carton group, that is one per receipt line and stock status (good and damaged
 * parts are labelled apart because they go to different zones). Once the receipt is completed the label also
 * carries the putaway destination of its task, so the forklift driver can drive without the PDA.
 */
@Service
@Transactional(readOnly = true)
public class ReceiptLabelService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final ReceiptService receipts;
    private final InboundOrderService orders;
    private final LabelRenderer renderer;
    private final JdbcTemplate jdbc;
    private final Messages messages;

    public ReceiptLabelService(ReceiptService receipts, InboundOrderService orders, LabelRenderer renderer,
                               JdbcTemplate jdbc, Messages messages) {
        this.receipts = receipts;
        this.orders = orders;
        this.renderer = renderer;
        this.jdbc = jdbc;
        this.messages = messages;
    }

    public byte[] pdf(Long receiptId, Long lineId, int copies) {
        return renderer.itemsPdf(labels(receiptId, lineId, copies), captions());
    }

    public String zpl(Long receiptId, Long lineId, int copies) {
        return renderer.itemsZpl(labels(receiptId, lineId, copies), captions());
    }

    public Captions captions() {
        boolean vi = !"en".equals(LocaleContextHolder.getLocale().getLanguage());
        return new Captions(messages.get("label.lot"), messages.get("label.expiry"), messages.get("label.qty"),
                messages.get("label.putawayTo"), DateTimeFormatter.ofPattern(vi ? "dd/MM/yyyy" : "dd MMM yyyy",
                LocaleContextHolder.getLocale()));
    }

    List<ItemLabel> labels(Long receiptId, Long lineId, int copies) {
        Receipt r = receipts.get(receiptId);
        InboundOrder o = orders.get(r.getInboundOrderId());
        String whCode = jdbc.queryForObject("select code from warehouses where id = ?", String.class, r.getWarehouseId());
        Instant at = r.getReceivedAt() != null ? r.getReceivedAt() : r.getCreatedAt();
        String header = whCode + " · " + r.getReceiptNo() + " · "
                + LocalDate.ofInstant(at == null ? Instant.now() : at, BUSINESS_ZONE).format(captions().dateFormat());
        String footer = o.getOrderNo() + (o.getExternalRef() == null ? "" : " · " + o.getExternalRef());

        List<ItemLabel> out = new ArrayList<>();
        for (ReceiptLine l : receipts.lineEntities(r.getId())) {
            if (lineId != null && !lineId.equals(l.getId())) {
                continue;
            }
            Map<String, Object> p = jdbc.queryForMap("""
                    select p.sku, p.name, p.barcode, u.code as uom from products p join uoms u on u.id = p.base_uom_id
                    where p.id = ?""", l.getProductId());
            String lotNo = null;
            LocalDate expiry = null;
            if (l.getLotId() != null) {
                Map<String, Object> lot = jdbc.queryForMap("select lot_no, expiry_date from lots where id = ?", l.getLotId());
                lotNo = (String) lot.get("lot_no");
                expiry = lot.get("expiry_date") == null ? null : ((java.sql.Date) lot.get("expiry_date")).toLocalDate();
            }
            BigDecimal good = l.getQty().subtract(l.getDamagedQty());
            List<Object[]> parts = new ArrayList<>();
            if (good.signum() > 0) {
                parts.add(new Object[]{ReceiptService.goodStatus(l.getQcStatus()), good});
            }
            if (l.getDamagedQty().signum() > 0) {
                parts.add(new Object[]{StockStatus.DAMAGED, l.getDamagedQty()});
            }
            for (Object[] part : parts) {
                StockStatus status = (StockStatus) part[0];
                BigDecimal qty = (BigDecimal) part[1];
                List<String> dest = jdbc.queryForList("""
                        select loc.code from tasks t join locations loc on loc.id = t.to_location_id
                        where t.ref_type = ? and t.ref_id = ? and t.stock_status = ? and t.status <> 'CANCELLED'
                        order by t.id limit 1""", String.class, ReceiptService.TASK_REF, l.getId(), status.name());
                String sku = (String) p.get("sku");
                Integer count = qty.stripTrailingZeros().scale() <= 0 ? qty.intValueExact() : null;
                String gs1 = Gs1.humanReadable(Gs1.gtin14((String) p.get("barcode")), sku, lotNo, expiry, count);
                String banner = switch (status) {
                    case QUARANTINE, HOLD -> messages.get("label.qcHold");
                    case DAMAGED -> messages.get("label.damaged");
                    case AVAILABLE -> null;
                };
                ItemLabel label = new ItemLabel(header, sku, (String) p.get("name"), lotNo, expiry,
                        qty.stripTrailingZeros().toPlainString(), (String) p.get("uom"), dest.isEmpty() ? null : dest.get(0),
                        banner, gs1, footer);
                for (int i = 0; i < copies; i++) {
                    out.add(label);
                }
            }
        }
        return out;
    }
}

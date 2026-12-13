package com.wms.common.label;

import com.lowagie.text.Document;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.Barcode128;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfWriter;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Renders thermal labels as PDF (any printer, preview in the browser) or ZPL (Zebra and compatible printers,
 * sent raw to port 9100). Item labels are 100 × 150 mm (4 × 6 in), location labels 100 × 50 mm, the common
 * stock sizes for direct-thermal printers.
 */
@Component
public class LabelRenderer {

    /** Content of one carton / pallet label. status is shown as a banner when it is not AVAILABLE. */
    public record ItemLabel(String header, String sku, String name, String lotNo, LocalDate expiry, String qty,
                            String uom, String destination, String statusBanner, String gs1, String footer) {
    }

    public record LocationLabel(String code, String subtitle) {
    }

    /**
     * Pallet label (A6, design doc 8.26): LPN code as Code 128, what the pallet holds, and with a GS1 company
     * prefix its SSCC-18 as GS1-128 (00), the logistic label receivers scan.
     */
    /** Tote label of one cart slot of a cluster or batch wave: the slot number in big, the order and its barcode. */
    public record CartSlotLabel(int slot, String orderNo, String customer, String detail, String waveNo) {
    }

    public record LpnLabel(String lpnNo, String sscc, String warehouse, List<String> lines, String footer) {
    }

    /**
     * Carton shipping label: ship-from and ship-to blocks, carrier, order and carton number as Code 128,
     * "carton n of m" and weight, like the labels carriers accept at pickup.
     */
    public record ShippingLabel(String fromName, String toName, String toPhone, String toAddress, String carrier,
                                String trackingNo, String orderNo, String externalRef, String packageNo, String sequence,
                                String weight, String contents, String footer) {
    }

    /** Captions of the shipping label, in the requester's language. */
    /** One delivered product / lot: quantity, cartons and (serial-tracked goods) the serial of each unit. */
    public record DeliveryLine(String no, String sku, String name, String lot, String qty, String cartons, List<String> serials) {
    }

    /** Delivery note of an order (design doc 8.8): who sends to whom, the shipments, what was packed. */
    public record DeliveryNote(String orderNo, String externalRef, String date, String fromName, String fromAddress, String toName,
                               String toPhone, String toAddress, String carrierLine, String summary, List<DeliveryLine> lines,
                               String note) {
    }

    /** Texts of the delivery note in the request language. */
    public record DeliveryCaptions(String title, String from, String to, String order, String externalRef, String date,
                                   String carrier, String product, String lot, String qty, String cartons, String serials,
                                   String note, String sender, String receiver, String signHint) {
    }

    public record ShippingCaptions(String from, String to, String carrier, String order, String carton, String weight) {
    }

    /** Captions in the requester's language. */
    public record Captions(String lot, String expiry, String qty, String putawayTo, DateTimeFormatter dateFormat) {
    }

    private static final float MM = 72f / 25.4f;
    private static final int DPMM = 8; // 203 dpi printers

    private final String zplFont;
    private volatile BaseFont regular;
    private volatile BaseFont bold;

    /**
     * zplFont "0" is the printer's built-in font, which has no Vietnamese glyphs: names are then printed without
     * diacritics. A downloaded TrueType font (for example "E:ARIALUNI.TTF") keeps full UTF-8 text.
     */
    public LabelRenderer(@Value("${wms.labels.zpl-font:0}") String zplFont) {
        this.zplFont = zplFont;
    }

    // ---------------------------------------------------------------- PDF

    public byte[] itemsPdf(List<ItemLabel> labels, Captions c) {
        float w = 100 * MM, h = 150 * MM;
        return pdf(new Rectangle(w, h), labels.size(), (cb, i) -> {
            ItemLabel l = labels.get(i);
            float x = 6 * MM, right = w - 6 * MM, y = h - 9 * MM;
            text(cb, regular(), 9, x, y, l.header());
            y -= 13 * MM;
            text(cb, bold(), 26, x, y, l.sku());
            y -= 7 * MM;
            for (String line : wrap(l.name(), regular(), 12, right - x, 2)) {
                text(cb, regular(), 12, x, y, line);
                y -= 5.5f * MM;
            }
            // Lot / expiry / quantity grid
            y -= 2 * MM;
            float cell = (right - x) / 3, top = y, bottom = y - 16 * MM;
            cb.setLineWidth(1f);
            cb.rectangle(x, bottom, right - x, top - bottom);
            cb.moveTo(x + cell, top);
            cb.lineTo(x + cell, bottom);
            cb.moveTo(x + 2 * cell, top);
            cb.lineTo(x + 2 * cell, bottom);
            cb.stroke();
            String[][] cells = {{c.lot(), nz(l.lotNo())}, {c.expiry(), l.expiry() == null ? "—" : l.expiry().format(c.dateFormat())},
                    {c.qty(), l.qty() + " " + nz(l.uom())}};
            for (int k = 0; k < 3; k++) {
                text(cb, regular(), 8, x + k * cell + 2 * MM, top - 5 * MM, cells[k][0]);
                text(cb, bold(), fit(cells[k][1], bold(), 14, cell - 4 * MM), x + k * cell + 2 * MM, top - 12 * MM, cells[k][1]);
            }
            y = bottom - 6 * MM;
            if (l.statusBanner() != null) {
                // Inverse banner so held goods are recognised from across the aisle
                cb.setColorFill(Color.BLACK);
                cb.rectangle(x, y - 12 * MM, right - x, 12 * MM);
                cb.fill();
                cb.setColorFill(Color.WHITE);
                textCentered(cb, bold(), 22, (x + right) / 2, y - 9 * MM, l.statusBanner());
                cb.setColorFill(Color.BLACK);
                y -= 16 * MM;
            }
            if (l.destination() != null) {
                text(cb, regular(), 9, x, y, c.putawayTo());
                y -= 12 * MM;
                text(cb, bold(), fit(l.destination(), bold(), 34, right - x), x, y, l.destination());
                y -= 6 * MM;
            }
            // GS1-128 at the bottom, full width
            if (l.gs1() != null && !l.gs1().isEmpty()) {
                Barcode128 bc = new Barcode128();
                bc.setCodeType(Barcode128.CODE128_UCC);
                bc.setCode(l.gs1());
                bc.setBarHeight(22 * MM);
                bc.setFont(regular());
                bc.setSize(8);
                bc.setBaseline(9);
                float natural = bc.getBarcodeSize().getWidth();
                bc.setX(Math.min(1.2f, bc.getX() * (right - x) / natural));
                var tpl = bc.createTemplateWithBarcode(cb, Color.BLACK, Color.BLACK);
                cb.addTemplate(tpl, x + ((right - x) - tpl.getWidth()) / 2, 12 * MM);
            }
            text(cb, regular(), 8, x, 6 * MM, nz(l.footer()));
        });
    }

    public byte[] locationsPdf(List<LocationLabel> labels) {
        float w = 100 * MM, h = 50 * MM;
        return pdf(new Rectangle(w, h), labels.size(), (cb, i) -> {
            LocationLabel l = labels.get(i);
            textCentered(cb, bold(), fit(l.code(), bold(), 30, w - 10 * MM), w / 2, h - 14 * MM, l.code());
            Barcode128 bc = new Barcode128();
            bc.setCode(l.code());
            bc.setBarHeight(16 * MM);
            bc.setFont(null);
            float natural = bc.getBarcodeSize().getWidth();
            bc.setX(Math.min(1.6f, bc.getX() * (w - 16 * MM) / natural));
            var tpl = bc.createTemplateWithBarcode(cb, Color.BLACK, Color.BLACK);
            cb.addTemplate(tpl, (w - tpl.getWidth()) / 2, 9 * MM);
            textCentered(cb, regular(), 8, w / 2, 4 * MM, nz(l.subtitle()));
        });
    }

    /** A6 tote labels for a cart (design doc 8.29): scanning the order barcode confirms a put into that slot. */
    public byte[] cartSlotPdf(List<CartSlotLabel> labels, String slotCaption) {
        float w = 105 * MM, h = 148 * MM;
        return pdf(new Rectangle(w, h), labels.size(), (cb, i) -> {
            CartSlotLabel l = labels.get(i);
            float x = 6 * MM, right = w - 6 * MM;
            text(cb, regular(), 9, x, h - 9 * MM, slotCaption.toUpperCase() + " · " + nz(l.waveNo()));
            String n = String.valueOf(l.slot());
            textCentered(cb, bold(), fit(n, bold(), 150, right - x), w / 2, h - 62 * MM, n);
            line(cb, x, h - 70 * MM, right);
            textCentered(cb, bold(), fit(l.orderNo(), bold(), 20, right - x), w / 2, h - 80 * MM, l.orderNo());
            Barcode128 code = new Barcode128();
            code.setCode(l.orderNo());
            code.setBarHeight(20 * MM);
            code.setFont(null);
            float natural = code.getBarcodeSize().getWidth();
            code.setX(Math.min(1.6f, code.getX() * (right - x) / natural));
            var tpl = code.createTemplateWithBarcode(cb, Color.BLACK, Color.BLACK);
            cb.addTemplate(tpl, (w - tpl.getWidth()) / 2, h - 106 * MM);
            text(cb, regular(), 11, x, 26 * MM, nz(l.customer()));
            text(cb, regular(), 9, x, 19 * MM, nz(l.detail()));
        });
    }

    public byte[] lpnPdf(List<LpnLabel> labels, String palletCaption, String contentsCaption) {
        float w = 105 * MM, h = 148 * MM;
        return pdf(new Rectangle(w, h), labels.size(), (cb, i) -> {
            LpnLabel l = labels.get(i);
            float x = 6 * MM, right = w - 6 * MM;
            text(cb, regular(), 8, x, h - 9 * MM, palletCaption.toUpperCase() + " · " + nz(l.warehouse()));
            textCentered(cb, bold(), fit(l.lpnNo(), bold(), 26, right - x), w / 2, h - 20 * MM, l.lpnNo());
            Barcode128 code = new Barcode128();
            code.setCode(l.lpnNo());
            code.setBarHeight(16 * MM);
            code.setFont(null);
            float natural = code.getBarcodeSize().getWidth();
            code.setX(Math.min(1.6f, code.getX() * (right - x) / natural));
            var tpl = code.createTemplateWithBarcode(cb, Color.BLACK, Color.BLACK);
            cb.addTemplate(tpl, (w - tpl.getWidth()) / 2, h - 40 * MM);
            line(cb, x, h - 44 * MM, right);
            text(cb, regular(), 7, x, h - 49 * MM, contentsCaption.toUpperCase());
            float y = h - 55 * MM;
            for (String s : l.lines()) {
                text(cb, regular(), 10, x, y, s);
                y -= 5.5f * MM;
            }
            if (l.sscc() != null) {
                line(cb, x, 44 * MM, right);
                text(cb, regular(), 7, x, 40 * MM, "SSCC");
                Barcode128 bc = new Barcode128();
                bc.setCodeType(Barcode128.CODE128_UCC);
                bc.setCode("(00)" + l.sscc());
                bc.setBarHeight(22 * MM);
                bc.setFont(regular());
                bc.setSize(9);
                bc.setBaseline(10);
                float n2 = bc.getBarcodeSize().getWidth();
                bc.setX(Math.min(1.4f, bc.getX() * (right - x) / n2));
                var t2 = bc.createTemplateWithBarcode(cb, Color.BLACK, Color.BLACK);
                cb.addTemplate(t2, (w - t2.getWidth()) / 2, 10 * MM);
            }
            text(cb, regular(), 7, x, 5 * MM, nz(l.footer()));
        });
    }

    public byte[] shippingPdf(List<ShippingLabel> labels, ShippingCaptions c) {
        float w = 100 * MM, h = 150 * MM;
        return pdf(new Rectangle(w, h), labels.size(), (cb, i) -> {
            ShippingLabel l = labels.get(i);
            float x = 5 * MM, right = w - 5 * MM;
            text(cb, regular(), 7, x, h - 8 * MM, c.from().toUpperCase());
            text(cb, bold(), 9, x, h - 12 * MM, nz(l.fromName()));
            line(cb, x, h - 15 * MM, right);
            text(cb, regular(), 7, x, h - 20 * MM, c.to().toUpperCase());
            float y = h - 27 * MM;
            text(cb, bold(), fit(l.toName(), bold(), 18, right - x), x, y, nz(l.toName()));
            y -= 6 * MM;
            text(cb, regular(), 11, x, y, nz(l.toPhone()));
            for (String part : wrap(l.toAddress(), regular(), 11, right - x, 4)) {
                y -= 5 * MM;
                text(cb, regular(), 11, x, y, part);
            }
            float box = h - 68 * MM;
            line(cb, x, box + 8 * MM, right);
            text(cb, regular(), 7, x, box + 4 * MM, c.carrier().toUpperCase());
            text(cb, bold(), fit(l.carrier(), bold(), 16, 55 * MM), x, box - 3 * MM, nz(l.carrier()));
            text(cb, regular(), 7, x + 60 * MM, box + 4 * MM, c.carton().toUpperCase());
            text(cb, bold(), 22, x + 60 * MM, box - 4 * MM, nz(l.sequence()));
            text(cb, regular(), 9, x, box - 9 * MM, nz(l.trackingNo()));
            line(cb, x, box - 12 * MM, right);
            text(cb, regular(), 7, x, box - 17 * MM, c.order().toUpperCase());
            text(cb, bold(), 14, x, box - 23 * MM, nz(l.orderNo()));
            text(cb, regular(), 9, x + 50 * MM, box - 23 * MM, nz(l.externalRef()));
            text(cb, regular(), 7, x + 60 * MM, box - 17 * MM, c.weight().toUpperCase());
            text(cb, regular(), 9, x + 75 * MM, box - 17 * MM, nz(l.weight()));
            for (String part : wrap(l.contents(), regular(), 8, right - x, 2)) {
                box -= 4 * MM;
                text(cb, regular(), 8, x, box - 25 * MM, part);
            }
            // A pallet shipped whole is numbered with its SSCC: printed as GS1-128 (00) so receivers can scan it
            boolean sscc = l.packageNo() != null && l.packageNo().matches("\\d{18}");
            Barcode128 bc = new Barcode128();
            if (sscc) {
                bc.setCodeType(Barcode128.CODE128_UCC);
                bc.setCode("(00)" + l.packageNo());
            } else {
                bc.setCode(l.packageNo());
            }
            bc.setBarHeight(22 * MM);
            bc.setFont(null);
            float natural = bc.getBarcodeSize().getWidth();
            bc.setX(Math.min(2.2f, bc.getX() * (w - 14 * MM) / natural));
            var tpl = bc.createTemplateWithBarcode(cb, Color.BLACK, Color.BLACK);
            cb.addTemplate(tpl, (w - tpl.getWidth()) / 2, 14 * MM);
            textCentered(cb, bold(), 12, w / 2, 9 * MM, sscc ? "(00) " + l.packageNo() : l.packageNo());
            textCentered(cb, regular(), 7, w / 2, 4 * MM, nz(l.footer()));
        });
    }

    /** A4 landscape document with a title, an optional Code 128 of the document number and a table. */
    public byte[] tablePdf(String title, String subtitle, String barcode, List<String> header, float[] widths,
                           List<List<String>> rows) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(com.lowagie.text.PageSize.A4.rotate(), 28, 28, 28, 28);
        PdfWriter writer = PdfWriter.getInstance(doc, out);
        doc.open();
        com.lowagie.text.Font h1 = new com.lowagie.text.Font(bold(), 16);
        com.lowagie.text.Font small = new com.lowagie.text.Font(regular(), 9);
        com.lowagie.text.Font th = new com.lowagie.text.Font(bold(), 9);
        doc.add(new com.lowagie.text.Paragraph(title, h1));
        doc.add(new com.lowagie.text.Paragraph(nz(subtitle), small));
        if (barcode != null) {
            Barcode128 bc = new Barcode128();
            bc.setCode(barcode);
            bc.setBarHeight(28);
            bc.setFont(null);
            var img = bc.createImageWithBarcode(writer.getDirectContent(), Color.BLACK, Color.BLACK);
            img.setAlignment(com.lowagie.text.Element.ALIGN_RIGHT);
            img.setAbsolutePosition(doc.getPageSize().getWidth() - 28 - img.getScaledWidth(), doc.getPageSize().getHeight() - 28 - 30);
            doc.add(img);
        }
        com.lowagie.text.pdf.PdfPTable t = new com.lowagie.text.pdf.PdfPTable(widths);
        t.setWidthPercentage(100);
        t.setSpacingBefore(10);
        t.setHeaderRows(1);
        for (String hcell : header) {
            com.lowagie.text.pdf.PdfPCell cell = new com.lowagie.text.pdf.PdfPCell(new com.lowagie.text.Phrase(hcell, th));
            cell.setBackgroundColor(new Color(0xE2, 0xE8, 0xF0));
            cell.setPadding(4);
            t.addCell(cell);
        }
        for (List<String> r : rows) {
            for (String v : r) {
                com.lowagie.text.pdf.PdfPCell cell = new com.lowagie.text.pdf.PdfPCell(new com.lowagie.text.Phrase(nz(v), small));
                cell.setPadding(4);
                cell.setMinimumHeight(18);
                t.addCell(cell);
            }
        }
        doc.add(t);
        doc.close();
        return out.toByteArray();
    }

    /**
     * A4 landscape report: title, subtitle, summary lines, then a table whose header repeats on every page. Columns
     * flagged in right are right-aligned (numbers). Pages are numbered "n / total" in the footer.
     */
    public byte[] reportPdf(String title, String subtitle, List<String> summary, List<String> header, float[] widths,
                            boolean[] right, List<List<String>> rows, String footer) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(com.lowagie.text.PageSize.A4.rotate(), 28, 28, 28, 36);
        PdfWriter writer = PdfWriter.getInstance(doc, out);
        com.lowagie.text.Font small = new com.lowagie.text.Font(regular(), 8);
        writer.setPageEvent(new com.lowagie.text.pdf.PdfPageEventHelper() {
            @Override
            public void onEndPage(PdfWriter w, Document d) {
                PdfContentByte cb = w.getDirectContent();
                cb.beginText();
                cb.setFontAndSize(regular(), 8);
                cb.showTextAligned(com.lowagie.text.Element.ALIGN_LEFT, nz(footer), d.left(), d.bottom() - 18, 0);
                cb.showTextAligned(com.lowagie.text.Element.ALIGN_RIGHT, String.valueOf(w.getPageNumber()), d.right(), d.bottom() - 18, 0);
                cb.endText();
            }
        });
        doc.open();
        doc.add(new com.lowagie.text.Paragraph(title, new com.lowagie.text.Font(bold(), 15)));
        doc.add(new com.lowagie.text.Paragraph(nz(subtitle), new com.lowagie.text.Font(regular(), 9)));
        if (summary != null && !summary.isEmpty()) {
            com.lowagie.text.Paragraph sp = new com.lowagie.text.Paragraph(String.join("     ", summary), new com.lowagie.text.Font(bold(), 9));
            sp.setSpacingBefore(4);
            doc.add(sp);
        }
        com.lowagie.text.Font th = new com.lowagie.text.Font(bold(), 8);
        com.lowagie.text.pdf.PdfPTable t = new com.lowagie.text.pdf.PdfPTable(widths);
        t.setWidthPercentage(100);
        t.setSpacingBefore(8);
        t.setHeaderRows(1);
        for (int i = 0; i < header.size(); i++) {
            com.lowagie.text.pdf.PdfPCell cell = new com.lowagie.text.pdf.PdfPCell(new com.lowagie.text.Phrase(header.get(i), th));
            cell.setBackgroundColor(new Color(0xE2, 0xE8, 0xF0));
            cell.setPadding(3);
            cell.setHorizontalAlignment(right[i] ? com.lowagie.text.Element.ALIGN_RIGHT : com.lowagie.text.Element.ALIGN_LEFT);
            t.addCell(cell);
        }
        for (List<String> r : rows) {
            for (int i = 0; i < r.size(); i++) {
                com.lowagie.text.pdf.PdfPCell cell = new com.lowagie.text.pdf.PdfPCell(new com.lowagie.text.Phrase(nz(r.get(i)), small));
                cell.setPadding(3);
                cell.setHorizontalAlignment(right[i] ? com.lowagie.text.Element.ALIGN_RIGHT : com.lowagie.text.Element.ALIGN_LEFT);
                t.addCell(cell);
            }
        }
        if (rows.isEmpty()) {
            com.lowagie.text.pdf.PdfPCell cell = new com.lowagie.text.pdf.PdfPCell(new com.lowagie.text.Phrase("—", small));
            cell.setColspan(header.size());
            cell.setPadding(6);
            t.addCell(cell);
        }
        doc.add(t);
        doc.close();
        return out.toByteArray();
    }

    /**
     * A4 portrait delivery note: title and order barcode, sender / receiver blocks, carrier, the packed lines (serials
     * listed under their line), totals and two signature boxes.
     */
    public byte[] deliveryNotePdf(DeliveryNote n, DeliveryCaptions c) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(com.lowagie.text.PageSize.A4, 32, 32, 32, 36);
        PdfWriter writer = PdfWriter.getInstance(doc, out);
        com.lowagie.text.Font f8 = new com.lowagie.text.Font(regular(), 8);
        com.lowagie.text.Font f9 = new com.lowagie.text.Font(regular(), 9);
        com.lowagie.text.Font b9 = new com.lowagie.text.Font(bold(), 9);
        com.lowagie.text.Font b10 = new com.lowagie.text.Font(bold(), 10);
        com.lowagie.text.Font mono = new com.lowagie.text.Font(regular(), 7.5f, com.lowagie.text.Font.NORMAL, new Color(0x33, 0x41, 0x55));
        writer.setPageEvent(new com.lowagie.text.pdf.PdfPageEventHelper() {
            @Override
            public void onEndPage(PdfWriter w, Document d) {
                PdfContentByte cb = w.getDirectContent();
                cb.beginText();
                cb.setFontAndSize(regular(), 8);
                cb.showTextAligned(com.lowagie.text.Element.ALIGN_LEFT, c.title() + " " + n.orderNo(), d.left(), d.bottom() - 18, 0);
                cb.showTextAligned(com.lowagie.text.Element.ALIGN_RIGHT, String.valueOf(w.getPageNumber()), d.right(), d.bottom() - 18, 0);
                cb.endText();
            }
        });
        doc.open();
        doc.add(new com.lowagie.text.Paragraph(c.title(), new com.lowagie.text.Font(bold(), 18)));
        com.lowagie.text.Paragraph meta = new com.lowagie.text.Paragraph(c.order() + ": " + n.orderNo()
                + (n.externalRef() == null ? "" : "     " + c.externalRef() + ": " + n.externalRef())
                + "     " + c.date() + ": " + nz(n.date()), f9);
        doc.add(meta);
        Barcode128 bc = new Barcode128();
        bc.setCode(n.orderNo());
        bc.setBarHeight(26);
        bc.setFont(null);
        var img = bc.createImageWithBarcode(writer.getDirectContent(), Color.BLACK, Color.BLACK);
        img.setAbsolutePosition(doc.getPageSize().getWidth() - 32 - img.getScaledWidth(), doc.getPageSize().getHeight() - 32 - 28);
        doc.add(img);

        com.lowagie.text.pdf.PdfPTable parties = new com.lowagie.text.pdf.PdfPTable(new float[] {1, 1});
        parties.setWidthPercentage(100);
        parties.setSpacingBefore(10);
        parties.addCell(partyCell(c.from(), n.fromName(), null, n.fromAddress(), b9, b10, f9));
        parties.addCell(partyCell(c.to(), n.toName(), n.toPhone(), n.toAddress(), b9, b10, f9));
        doc.add(parties);
        if (n.carrierLine() != null && !n.carrierLine().isBlank()) {
            com.lowagie.text.Paragraph cp = new com.lowagie.text.Paragraph(c.carrier() + ": " + n.carrierLine(), f9);
            cp.setSpacingBefore(6);
            doc.add(cp);
        }

        float[] widths = {4, 13, 33, 14, 10, 26};
        com.lowagie.text.pdf.PdfPTable t = new com.lowagie.text.pdf.PdfPTable(widths);
        t.setWidthPercentage(100);
        t.setSpacingBefore(10);
        t.setHeaderRows(1);
        String[] head = {"#", "SKU", c.product(), c.lot(), c.qty(), c.cartons()};
        for (int i = 0; i < head.length; i++) {
            com.lowagie.text.pdf.PdfPCell h = new com.lowagie.text.pdf.PdfPCell(new com.lowagie.text.Phrase(head[i], b9));
            h.setBackgroundColor(new Color(0xE2, 0xE8, 0xF0));
            h.setPadding(4);
            h.setHorizontalAlignment(i == 4 ? com.lowagie.text.Element.ALIGN_RIGHT : com.lowagie.text.Element.ALIGN_LEFT);
            t.addCell(h);
        }
        for (DeliveryLine l : n.lines()) {
            String[] v = {l.no(), l.sku(), l.name(), l.lot(), l.qty(), l.cartons()};
            for (int i = 0; i < v.length; i++) {
                com.lowagie.text.pdf.PdfPCell cell = new com.lowagie.text.pdf.PdfPCell(new com.lowagie.text.Phrase(nz(v[i]), f9));
                cell.setPadding(4);
                cell.setHorizontalAlignment(i == 4 ? com.lowagie.text.Element.ALIGN_RIGHT : com.lowagie.text.Element.ALIGN_LEFT);
                if (!l.serials().isEmpty()) {
                    cell.setBorderWidthBottom(0);
                }
                t.addCell(cell);
            }
            if (!l.serials().isEmpty()) {
                com.lowagie.text.Phrase ph = new com.lowagie.text.Phrase();
                ph.add(new com.lowagie.text.Chunk(c.serials() + " (" + l.serials().size() + "): ", new com.lowagie.text.Font(bold(), 7.5f)));
                ph.add(new com.lowagie.text.Chunk(String.join("  ·  ", l.serials()), mono));
                com.lowagie.text.pdf.PdfPCell sc = new com.lowagie.text.pdf.PdfPCell(ph);
                sc.setColspan(widths.length);
                sc.setPaddingLeft(4 + 0.04f * (doc.right() - doc.left()));
                sc.setPaddingTop(0);
                sc.setPaddingBottom(5);
                sc.setBorderWidthTop(0);
                t.addCell(sc);
            }
        }
        doc.add(t);
        com.lowagie.text.Paragraph sum = new com.lowagie.text.Paragraph(nz(n.summary()), b9);
        sum.setSpacingBefore(4);
        sum.setAlignment(com.lowagie.text.Element.ALIGN_RIGHT);
        doc.add(sum);
        if (n.note() != null && !n.note().isBlank()) {
            doc.add(new com.lowagie.text.Paragraph(c.note() + ": " + n.note(), f9));
        }

        com.lowagie.text.pdf.PdfPTable sign = new com.lowagie.text.pdf.PdfPTable(new float[] {1, 1});
        sign.setWidthPercentage(100);
        sign.setSpacingBefore(18);
        sign.setKeepTogether(true);
        for (String who : List.of(c.sender(), c.receiver())) {
            com.lowagie.text.Phrase ph = new com.lowagie.text.Phrase();
            ph.add(new com.lowagie.text.Chunk(who + "\n", b10));
            ph.add(new com.lowagie.text.Chunk(c.signHint(), f8));
            com.lowagie.text.pdf.PdfPCell sc = new com.lowagie.text.pdf.PdfPCell(ph);
            sc.setHorizontalAlignment(com.lowagie.text.Element.ALIGN_CENTER);
            sc.setBorder(Rectangle.NO_BORDER);
            sc.setMinimumHeight(80);
            sign.addCell(sc);
        }
        doc.add(sign);
        doc.close();
        return out.toByteArray();
    }

    private static com.lowagie.text.pdf.PdfPCell partyCell(String caption, String name, String phone, String address,
                                                           com.lowagie.text.Font cap, com.lowagie.text.Font big, com.lowagie.text.Font body) {
        com.lowagie.text.Phrase ph = new com.lowagie.text.Phrase();
        ph.add(new com.lowagie.text.Chunk(caption.toUpperCase(java.util.Locale.ROOT) + "\n", cap));
        ph.add(new com.lowagie.text.Chunk(nz(name) + "\n", big));
        if (phone != null && !phone.isBlank()) {
            ph.add(new com.lowagie.text.Chunk(phone + "\n", body));
        }
        ph.add(new com.lowagie.text.Chunk(nz(address), body));
        com.lowagie.text.pdf.PdfPCell cell = new com.lowagie.text.pdf.PdfPCell(ph);
        cell.setPadding(6);
        cell.setBorderColor(new Color(0xCB, 0xD5, 0xE1));
        return cell;
    }

    private static void line(PdfContentByte cb, float x1, float y, float x2) {
        cb.setLineWidth(1f);
        cb.moveTo(x1, y);
        cb.lineTo(x2, y);
        cb.stroke();
    }

    private interface PagePainter {
        void paint(PdfContentByte cb, int index);
    }

    private byte[] pdf(Rectangle size, int pages, PagePainter painter) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(size, 0, 0, 0, 0);
        PdfWriter writer = PdfWriter.getInstance(doc, out);
        doc.open();
        PdfContentByte cb = writer.getDirectContent();
        for (int i = 0; i < pages; i++) {
            if (i > 0) {
                doc.newPage();
            }
            painter.paint(cb, i);
        }
        if (pages == 0) {
            writer.setPageEmpty(false);
        }
        doc.close();
        return out.toByteArray();
    }

    private static void text(PdfContentByte cb, BaseFont f, float size, float x, float y, String s) {
        cb.beginText();
        cb.setFontAndSize(f, size);
        cb.showTextAligned(PdfContentByte.ALIGN_LEFT, nz(s), x, y, 0);
        cb.endText();
    }

    private static void textCentered(PdfContentByte cb, BaseFont f, float size, float x, float y, String s) {
        cb.beginText();
        cb.setFontAndSize(f, size);
        cb.showTextAligned(PdfContentByte.ALIGN_CENTER, nz(s), x, y, 0);
        cb.endText();
    }

    /** Largest size ≤ max at which the text fits the width. */
    private static float fit(String s, BaseFont f, float max, float width) {
        float size = max;
        while (size > 7 && f.getWidthPoint(nz(s), size) > width) {
            size -= 1;
        }
        return size;
    }

    private static List<String> wrap(String s, BaseFont f, float size, float width, int maxLines) {
        List<String> lines = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String word : nz(s).split("\\s+")) {
            String next = cur.isEmpty() ? word : cur + " " + word;
            if (f.getWidthPoint(next, size) <= width || cur.isEmpty()) {
                cur = new StringBuilder(next);
            } else {
                lines.add(cur.toString());
                cur = new StringBuilder(word);
            }
        }
        if (!cur.isEmpty()) {
            lines.add(cur.toString());
        }
        if (lines.size() > maxLines) {
            lines = new java.util.ArrayList<>(lines.subList(0, maxLines));
            lines.set(maxLines - 1, lines.get(maxLines - 1) + "…");
        }
        return lines;
    }

    private BaseFont regular() {
        if (regular == null) {
            regular = font("liberation/LiberationSans-Regular.ttf");
        }
        return regular;
    }

    private BaseFont bold() {
        if (bold == null) {
            bold = font("liberation/LiberationSans-Bold.ttf");
        }
        return bold;
    }

    private static BaseFont font(String resource) {
        try (InputStream in = LabelRenderer.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Font not on classpath: " + resource);
            }
            return BaseFont.createFont(resource, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, in.readAllBytes(), null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---------------------------------------------------------------- ZPL

    public String itemsZpl(List<ItemLabel> labels, Captions c) {
        StringBuilder z = new StringBuilder();
        for (ItemLabel l : labels) {
            z.append("^XA^CI28^PW").append(100 * DPMM).append("^LL").append(150 * DPMM).append("^LH0,0\n");
            field(z, 48, 40, 26, l.header());
            field(z, 48, 90, 90, l.sku());
            field(z, 48, 200, 36, l.name());
            z.append("^FO48,260^GB704,130,3^FS^FO282,260^GB0,130,3^FS^FO516,260^GB0,130,3^FS\n");
            field(z, 64, 275, 24, c.lot());
            field(z, 298, 275, 24, c.expiry());
            field(z, 532, 275, 24, c.qty());
            field(z, 64, 320, 44, nz(l.lotNo()));
            field(z, 298, 320, 44, l.expiry() == null ? "-" : l.expiry().format(c.dateFormat()));
            field(z, 532, 320, 44, l.qty() + " " + nz(l.uom()));
            int y = 420;
            if (l.statusBanner() != null) {
                z.append("^FO48,").append(y).append("^GB704,100,100^FS");
                z.append("^FO48,").append(y + 22).append("^FR^FB704,1,0,C");
                font(z, 64).append("^FD").append(zpl(l.statusBanner())).append("^FS\n");
                y += 130;
            }
            if (l.destination() != null) {
                field(z, 48, y, 26, c.putawayTo());
                field(z, 48, y + 40, 110, l.destination());
            }
            if (l.gs1() != null && !l.gs1().isEmpty()) {
                // Mode D: UCC/EAN-128 with automatic FNC1; parentheses only drive the human-readable line
                z.append("^FO48,920^BY3^BCN,180,Y,N,N,D^FD").append(l.gs1()).append("^FS\n");
            }
            field(z, 48, 1170, 24, nz(l.footer()));
            z.append("^XZ\n");
        }
        return z.toString();
    }

    public String shippingZpl(List<ShippingLabel> labels, ShippingCaptions c) {
        StringBuilder z = new StringBuilder();
        for (ShippingLabel l : labels) {
            z.append("^XA^CI28^PW").append(100 * DPMM).append("^LL").append(150 * DPMM).append("^LH0,0\n");
            field(z, 40, 30, 22, c.from().toUpperCase());
            field(z, 40, 60, 28, l.fromName());
            z.append("^FO40,100^GB720,3,3^FS\n");
            field(z, 40, 115, 22, c.to().toUpperCase());
            field(z, 40, 145, 50, l.toName());
            field(z, 40, 205, 34, l.toPhone());
            z.append("^FO40,250^FB720,4,6,L");
            font(z, 32).append("^FD").append(zpl(l.toAddress())).append("^FS\n");
            z.append("^FO40,420^GB720,3,3^FS\n");
            field(z, 40, 435, 22, c.carrier().toUpperCase());
            field(z, 40, 465, 44, l.carrier());
            field(z, 520, 435, 22, c.carton().toUpperCase());
            field(z, 520, 465, 60, l.sequence());
            field(z, 40, 520, 28, l.trackingNo());
            z.append("^FO40,560^GB720,3,3^FS\n");
            field(z, 40, 575, 22, c.order().toUpperCase());
            field(z, 40, 605, 40, l.orderNo());
            field(z, 420, 615, 26, l.externalRef());
            field(z, 520, 575, 22, c.weight().toUpperCase() + " " + nz(l.weight()));
            z.append("^FO40,670^FB720,2,4,L");
            font(z, 24).append("^FD").append(zpl(l.contents())).append("^FS\n");
            z.append("^FO60,800^BY3^BCN,220,N,N,N^FD").append(zpl(l.packageNo())).append("^FS\n");
            z.append("^FO0,1040^FB800,1,0,C");
            font(z, 40).append("^FD").append(zpl(l.packageNo())).append("^FS\n");
            field(z, 40, 1150, 22, l.footer());
            z.append("^XZ\n");
        }
        return z.toString();
    }

    public String locationsZpl(List<LocationLabel> labels) {
        StringBuilder z = new StringBuilder();
        for (LocationLabel l : labels) {
            z.append("^XA^CI28^PW").append(100 * DPMM).append("^LL").append(50 * DPMM).append("^LH0,0\n");
            z.append("^FO0,30^FB800,1,0,C");
            font(z, 90).append("^FD").append(zpl(l.code())).append("^FS\n");
            z.append("^FO80,140^BY3^BCN,150,N,N,N^FD").append(zpl(l.code())).append("^FS\n");
            z.append("^FO0,320^FB800,1,0,C");
            font(z, 26).append("^FD").append(zpl(l.subtitle())).append("^FS\n^XZ\n");
        }
        return z.toString();
    }

    private void field(StringBuilder z, int x, int y, int h, String s) {
        z.append("^FO").append(x).append(',').append(y);
        font(z, h).append("^FD").append(zpl(s)).append("^FS\n");
    }

    private StringBuilder font(StringBuilder z, int h) {
        return "0".equals(zplFont)
                ? z.append("^A0N,").append(h).append(',').append(h)
                : z.append("^A@N,").append(h).append(',').append(h).append(',').append(zplFont);
    }

    /** Escapes ZPL control characters; without a Unicode printer font also drops Vietnamese diacritics. */
    private String zpl(String s) {
        String t = nz(s).replace("^", " ").replace("~", " ");
        if ("0".equals(zplFont)) {
            t = Normalizer.normalize(t.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                    .replace('·', '-').replaceAll("[^\\x20-\\x7E]", "?");
        }
        return t;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}

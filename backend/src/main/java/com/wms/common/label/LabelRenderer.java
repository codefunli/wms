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

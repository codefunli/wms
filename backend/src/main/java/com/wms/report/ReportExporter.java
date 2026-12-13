package com.wms.report;

import com.wms.common.i18n.Messages;
import com.wms.common.label.LabelRenderer;
import com.wms.report.ReportResult.Column;
import com.wms.report.ReportResult.ColumnType;
import com.wms.report.ReportResult.SummaryItem;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

/**
 * Writes a ReportResult to Excel or PDF (RPT-05). Excel keeps real numbers and dates (formatted, filterable, with
 * frozen header) so the file can be analysed further; PDF is for printing and archiving.
 */
@Component
public class ReportExporter {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final LabelRenderer pdf;
    private final Messages messages;

    public ReportExporter(LabelRenderer pdf, Messages messages) {
        this.pdf = pdf;
        this.messages = messages;
    }

    public byte[] xlsx(ReportResult r, String generatedBy) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sh = wb.createSheet(sheetName(r.title()));
            Font bold = wb.createFont();
            bold.setBold(true);
            Font big = wb.createFont();
            big.setBold(true);
            big.setFontHeightInPoints((short) 14);
            CellStyle titleStyle = wb.createCellStyle();
            titleStyle.setFont(big);
            CellStyle boldStyle = wb.createCellStyle();
            boldStyle.setFont(bold);
            CellStyle head = wb.createCellStyle();
            head.setFont(bold);
            head.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            head.setBorderBottom(BorderStyle.THIN);
            head.setWrapText(true);
            Map<ColumnType, CellStyle> styles = new EnumMap<>(ColumnType.class);
            var fmt = wb.createDataFormat();
            for (ColumnType t : ColumnType.values()) {
                CellStyle s = wb.createCellStyle();
                switch (t) {
                    case QTY -> s.setDataFormat(fmt.getFormat("#,##0.###"));
                    case INT -> s.setDataFormat(fmt.getFormat("#,##0"));
                    case DECIMAL -> s.setDataFormat(fmt.getFormat("#,##0.0#"));
                    case PERCENT -> s.setDataFormat(fmt.getFormat("0.0\"%\""));
                    case DATE -> s.setDataFormat(fmt.getFormat("dd/mm/yyyy"));
                    case DATETIME -> s.setDataFormat(fmt.getFormat("dd/mm/yyyy hh:mm"));
                    default -> { }
                }
                styles.put(t, s);
            }

            int rowNo = 0;
            cell(sh.createRow(rowNo++), 0, r.title(), titleStyle);
            cell(sh.createRow(rowNo++), 0, r.subtitle(), null);
            cell(sh.createRow(rowNo++), 0, footer(generatedBy), null);
            for (SummaryItem s : r.summary()) {
                Row row = sh.createRow(rowNo++);
                cell(row, 0, s.label(), boldStyle);
                value(row.createCell(1), s.value(), styles.get(s.type()));
            }
            rowNo++;
            int headerRow = rowNo;
            Row h = sh.createRow(rowNo++);
            List<Column> cols = r.columns();
            for (int i = 0; i < cols.size(); i++) {
                cell(h, i, cols.get(i).label(), head);
            }
            for (List<Object> data : r.rows()) {
                Row row = sh.createRow(rowNo++);
                for (int i = 0; i < cols.size(); i++) {
                    value(row.createCell(i), data.get(i), styles.get(cols.get(i).type()));
                }
            }
            sh.createFreezePane(0, headerRow + 1);
            if (!r.rows().isEmpty()) {
                sh.setAutoFilter(new CellRangeAddress(headerRow, rowNo - 1, 0, cols.size() - 1));
            }
            for (int i = 0; i < cols.size(); i++) {
                sh.setColumnWidth(i, width(cols.get(i)) * 256);
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public byte[] pdf(ReportResult r, String generatedBy) {
        List<Column> cols = r.columns();
        float[] widths = new float[cols.size()];
        boolean[] right = new boolean[cols.size()];
        for (int i = 0; i < cols.size(); i++) {
            widths[i] = width(cols.get(i));
            right[i] = numeric(cols.get(i).type());
        }
        List<List<String>> rows = r.rows().stream()
                .map(row -> java.util.stream.IntStream.range(0, cols.size()).mapToObj(i -> text(row.get(i), cols.get(i).type())).toList())
                .toList();
        List<String> summary = r.summary().stream().map(s -> s.label() + ": " + text(s.value(), s.type())).toList();
        return pdf.reportPdf(r.title(), r.subtitle(), summary, cols.stream().map(Column::label).toList(), widths, right, rows,
                footer(generatedBy));
    }

    private String footer(String generatedBy) {
        return messages.get("report.generated", DATE_TIME.format(ZonedDateTime.now(ReportService.BUSINESS_ZONE)), generatedBy);
    }

    /** Values printed in PDF: numbers in the user's locale, dates as dd/MM/yyyy in business time. */
    private static String text(Object v, ColumnType t) {
        if (v == null) {
            return "";
        }
        Locale loc = LocaleContextHolder.getLocale();
        return switch (t) {
            case QTY -> new DecimalFormat("#,##0.###", DecimalFormatSymbols.getInstance(loc)).format(v);
            case INT -> new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(loc)).format(v);
            case DECIMAL -> new DecimalFormat("#,##0.0#", DecimalFormatSymbols.getInstance(loc)).format(v);
            case PERCENT -> new DecimalFormat("0.0", DecimalFormatSymbols.getInstance(loc)).format(v) + "%";
            case DATE -> v instanceof LocalDate d ? DATE.format(d) : v instanceof Instant i ? DATE.format(i.atZone(ReportService.BUSINESS_ZONE)) : v.toString();
            case DATETIME -> v instanceof Instant i ? DATE_TIME.format(i.atZone(ReportService.BUSINESS_ZONE)) : v.toString();
            default -> v.toString();
        };
    }

    private static void value(Cell c, Object v, CellStyle style) {
        if (v == null) {
            return;
        }
        if (v instanceof BigDecimal b) {
            c.setCellValue(b.doubleValue());
        } else if (v instanceof Number n) {
            c.setCellValue(n.doubleValue());
        } else if (v instanceof LocalDate d) {
            c.setCellValue(d);
        } else if (v instanceof Instant i) {
            c.setCellValue(i.atZone(ReportService.BUSINESS_ZONE).toLocalDateTime());
        } else {
            c.setCellValue(v.toString());
        }
        if (style != null) {
            c.setCellStyle(style);
        }
    }

    private static void cell(Row row, int col, String text, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(text == null ? "" : text);
        if (style != null) {
            c.setCellStyle(style);
        }
    }

    private static boolean numeric(ColumnType t) {
        return t == ColumnType.QTY || t == ColumnType.INT || t == ColumnType.PERCENT || t == ColumnType.DECIMAL;
    }

    /** Column width in characters; also the relative width in PDF. */
    private static int width(Column c) {
        return switch (c.type()) {
            case TEXT -> c.key().toLowerCase().contains("name") || c.key().equals("customer") ? 34 : 20;
            case CODE -> 14;
            case DATE -> 12;
            case DATETIME -> 17;
            default -> 12;
        };
    }

    /** Excel sheet names: at most 31 characters, none of : \ / ? * [ ]. */
    private static String sheetName(String title) {
        String s = title.replaceAll("[:\\\\/?*\\[\\]]", " ");
        return s.length() > 31 ? s.substring(0, 31) : s;
    }
}

package com.wms.masterdata.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.masterdata.domain.Category;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.LocationStatus;
import com.wms.masterdata.domain.LocationType;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.Uom;
import com.wms.masterdata.domain.Zone;
import com.wms.masterdata.repository.CategoryRepository;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.UomRepository;
import com.wms.masterdata.repository.ZoneRepository;
import com.wms.system.service.AuditService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

/**
 * Bulk import of products and locations from Excel (MD-07, design doc 8.20). Rows are matched by SKU / location code:
 * new codes are created, existing ones updated. The whole file is checked first; if any row has an error nothing is
 * written and every error is returned with its row and column, so the user fixes the file and uploads it again.
 */
@Service
public class MasterImportService {

    public static final int MAX_ROWS = 5000;
    private static final Pattern CODE = Pattern.compile("[A-Z0-9_-]+");
    private static final Pattern HEADER_KEY = Pattern.compile("\\(([A-Za-z]+)\\)\\s*\\*?\\s*$");

    public record ImportError(int row, String column, String message) {
    }

    public record ImportResult(boolean applied, int rows, int created, int updated, List<ImportError> errors) {
    }

    /** One template column: key, required, example value. */
    private record Col(String key, boolean required, Object example) {
    }

    private static final List<Col> PRODUCT_COLS = List.of(
            new Col("sku", true, "SP-100"), new Col("name", true, "Sữa hộp 180ml"), new Col("baseUom", true, "PCS"),
            new Col("category", false, ""), new Col("barcode", false, "8930000000100"),
            new Col("trackLot", false, "Y"), new Col("trackExpiry", false, "Y"), new Col("trackSerial", false, "N"),
            new Col("requiresQc", false, "N"), new Col("shelfLifeDays", false, 180),
            new Col("lengthCm", false, 5), new Col("widthCm", false, 4), new Col("heightCm", false, 12), new Col("weightKg", false, 0.2),
            new Col("minStock", false, 100), new Col("maxStock", false, 2000), new Col("isActive", false, "Y"));

    private static final List<Col> LOCATION_COLS = List.of(
            new Col("code", true, "A-01-01-01"), new Col("zone", true, "STO"), new Col("aisle", false, "A"),
            new Col("rack", false, "01"), new Col("level", false, "01"), new Col("bin", false, "01"),
            new Col("locationType", false, "BIN"), new Col("maxWeightKg", false, 500), new Col("maxVolumeM3", false, 1.2),
            new Col("pickSequence", false, 1));

    private final ProductRepository products;
    private final UomRepository uoms;
    private final CategoryRepository categories;
    private final LocationRepository locations;
    private final ZoneRepository zones;
    private final OwnerService owners;
    private final JdbcTemplate jdbc;
    private final Messages messages;
    private final AuditService audit;

    public MasterImportService(ProductRepository products, UomRepository uoms, CategoryRepository categories,
                               LocationRepository locations, ZoneRepository zones, OwnerService owners,
                               JdbcTemplate jdbc, Messages messages, AuditService audit) {
        this.products = products;
        this.uoms = uoms;
        this.categories = categories;
        this.locations = locations;
        this.zones = zones;
        this.owners = owners;
        this.jdbc = jdbc;
        this.messages = messages;
        this.audit = audit;
    }

    // ---------- templates

    public byte[] productTemplate() {
        return template("products", PRODUCT_COLS);
    }

    public byte[] locationTemplate() {
        return template("locations", LOCATION_COLS);
    }

    /** Sheet 1: header "Label (key)" and one example row; sheet 2: what each column means. */
    private byte[] template(String kind, List<Col> cols) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Font bold = wb.createFont();
            bold.setBold(true);
            CellStyle head = wb.createCellStyle();
            head.setFont(bold);
            head.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            CellStyle text = wb.createCellStyle();
            text.setDataFormat(wb.createDataFormat().getFormat("@"));
            Sheet sh = wb.createSheet(messages.get("import." + kind + ".sheet"));
            Row h = sh.createRow(0);
            Row ex = sh.createRow(1);
            for (int i = 0; i < cols.size(); i++) {
                Col c = cols.get(i);
                Cell hc = h.createCell(i);
                hc.setCellValue(label(kind, c.key()) + " (" + c.key() + ")" + (c.required() ? " *" : ""));
                hc.setCellStyle(head);
                Cell ec = ex.createCell(i);
                if (c.example() instanceof Number n) {
                    ec.setCellValue(n.doubleValue());
                } else {
                    ec.setCellValue(String.valueOf(c.example()));
                    ec.setCellStyle(text); // codes and barcodes stay text (no 8.93E+12)
                }
                if (!(c.example() instanceof Number)) {
                    sh.setDefaultColumnStyle(i, text);
                }
                sh.setColumnWidth(i, Math.max(14, label(kind, c.key()).length() + c.key().length() + 6) * 256);
            }
            sh.createFreezePane(0, 1);
            Sheet help = wb.createSheet(messages.get("import.help.sheet"));
            Row hh = help.createRow(0);
            hh.createCell(0).setCellValue(messages.get("import.help.column"));
            hh.createCell(1).setCellValue(messages.get("import.help.meaning"));
            hh.getCell(0).setCellStyle(head);
            hh.getCell(1).setCellStyle(head);
            for (int i = 0; i < cols.size(); i++) {
                Row r = help.createRow(i + 1);
                r.createCell(0).setCellValue(cols.get(i).key() + (cols.get(i).required() ? " *" : ""));
                r.createCell(1).setCellValue(messages.get("import." + kind + "." + cols.get(i).key() + ".help"));
            }
            Row note = help.createRow(cols.size() + 2);
            note.createCell(0).setCellValue(messages.get("import.help.rules", MAX_ROWS));
            help.setColumnWidth(0, 22 * 256);
            help.setColumnWidth(1, 90 * 256);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String label(String kind, String key) {
        return messages.get("import." + kind + "." + key);
    }

    // ---------- products

    @Transactional
    public ImportResult importProducts(Long requestedOwner, InputStream file, boolean dryRun) {
        Long ownerId = owners.resolve(requestedOwner);
        owners.lockBarcodes(ownerId);
        List<Map<String, String>> rows = read(file, PRODUCT_COLS);
        List<ImportError> errors = new ArrayList<>();
        Map<String, Uom> uomByCode = uoms.findAll().stream().collect(Collectors.toMap(u -> u.getCode().toUpperCase(Locale.ROOT), Function.identity(), (a, b) -> a));
        Map<String, Category> catByCode = categories.findAll().stream().collect(Collectors.toMap(c -> c.getCode().toUpperCase(Locale.ROOT), Function.identity(), (a, b) -> a));
        Map<String, Product> bySku = new HashMap<>();
        // SKUs are the owner's own: the same SKU of another owner is another product
        products.findAll(Specs.<Product>eq("ownerId", ownerId)).forEach(p -> bySku.put(p.getSku().toUpperCase(Locale.ROOT), p));
        Set<String> skus = new HashSet<>();
        Set<String> barcodes = new HashSet<>();
        List<Product> toSave = new ArrayList<>();
        int created = 0;
        int updated = 0;
        for (Map<String, String> r : rows) {
            int line = Integer.parseInt(r.get("#"));
            RowCheck c = new RowCheck(line, errors, "products");
            String sku = c.text(r, "sku", 64, true);
            String name = c.text(r, "name", 255, true);
            String uomCode = c.text(r, "baseUom", 20, true);
            String catCode = c.text(r, "category", 50, false);
            String barcode = c.text(r, "barcode", 64, false);
            Uom uom = uomCode == null ? null : uomByCode.get(uomCode.toUpperCase(Locale.ROOT));
            if (uomCode != null && uom == null) {
                c.error("baseUom", "import.notFound", uomCode);
            }
            Category cat = catCode == null ? null : catByCode.get(catCode.toUpperCase(Locale.ROOT));
            if (catCode != null && cat == null) {
                c.error("category", "import.notFound", catCode);
            }
            if (sku != null && !skus.add(sku.toUpperCase(Locale.ROOT))) {
                c.error("sku", "import.duplicateInFile", sku);
            }
            Product p = sku == null ? null : bySku.get(sku.toUpperCase(Locale.ROOT));
            if (barcode != null) {
                if (!barcodes.add(barcode)) {
                    c.error("barcode", "import.duplicateInFile", barcode);
                } else if (owners.barcodeTaken(ownerId, barcode, p == null ? null : p.getId())) {
                    c.error("barcode", "import.taken", barcode);
                }
            }
            Boolean trackLot = c.flag(r, "trackLot");
            Boolean trackExpiry = c.flag(r, "trackExpiry");
            Boolean trackSerial = c.flag(r, "trackSerial");
            Boolean requiresQc = c.flag(r, "requiresQc");
            Boolean active = c.flag(r, "isActive");
            BigDecimal shelf = c.number(r, "shelfLifeDays", true);
            BigDecimal len = c.number(r, "lengthCm", false);
            BigDecimal wid = c.number(r, "widthCm", false);
            BigDecimal hei = c.number(r, "heightCm", false);
            BigDecimal wei = c.number(r, "weightKg", false);
            BigDecimal min = c.number(r, "minStock", false);
            BigDecimal max = c.number(r, "maxStock", false);
            if (min != null && max != null && max.compareTo(min) < 0) {
                c.error("maxStock", "import.maxBelowMin", max.toPlainString(), min.toPlainString());
            }
            // The base unit decides how stock is stored: it cannot change once the product has moved
            if (p != null && uom != null && !uom.getId().equals(p.getBaseUomId()) && hasStock(p.getId())) {
                c.error("baseUom", "import.baseUomInUse", p.getSku());
            }
            if (c.failed()) {
                continue;
            }
            boolean isNew = p == null;
            if (isNew) {
                p = new Product();
                p.setOwnerId(ownerId);
                p.setSku(sku);
                created++;
            } else {
                updated++;
            }
            p.setName(name);
            p.setBaseUomId(uom.getId());
            p.setCategoryId(cat == null ? null : cat.getId());
            p.setBarcode(barcode);
            p.setTrackLot(trackLot != null ? trackLot : !isNew && p.getTrackLot());
            p.setTrackExpiry(trackExpiry != null ? trackExpiry : !isNew && p.getTrackExpiry());
            p.setTrackSerial(trackSerial != null ? trackSerial : !isNew && p.getTrackSerial());
            p.setRequiresQc(requiresQc != null ? requiresQc : !isNew && p.getRequiresQc());
            p.setIsActive(active != null ? active : isNew || p.getIsActive());
            p.setShelfLifeDays(shelf == null ? null : shelf.intValue());
            p.setLengthCm(len);
            p.setWidthCm(wid);
            p.setHeightCm(hei);
            p.setWeightKg(wei);
            p.setMinStock(min);
            p.setMaxStock(max);
            toSave.add(p);
        }
        return finish("PRODUCT", rows.size(), created, updated, errors, dryRun, () -> products.saveAll(toSave));
    }

    // ---------- locations

    @Transactional
    public ImportResult importLocations(Long warehouseId, InputStream file, boolean dryRun) {
        CurrentUser.requireWarehouse(warehouseId);
        List<Map<String, String>> rows = read(file, LOCATION_COLS);
        List<ImportError> errors = new ArrayList<>();
        Map<String, Zone> zoneByCode = zones.findAll((root, q, cb) -> cb.equal(root.get("warehouseId"), warehouseId)).stream()
                .collect(Collectors.toMap(z -> z.getCode().toUpperCase(Locale.ROOT), Function.identity(), (a, b) -> a));
        Map<String, Location> byCode = new HashMap<>();
        locations.findAll((root, q, cb) -> cb.equal(root.get("warehouseId"), warehouseId)).forEach(l -> byCode.put(l.getCode(), l));
        Set<String> codes = new HashSet<>();
        List<Location> toSave = new ArrayList<>();
        int created = 0;
        int updated = 0;
        for (Map<String, String> r : rows) {
            RowCheck c = new RowCheck(Integer.parseInt(r.get("#")), errors, "locations");
            String code = c.text(r, "code", 50, true);
            if (code != null) {
                code = code.toUpperCase(Locale.ROOT);
                if (!CODE.matcher(code).matches()) {
                    c.error("code", "import.badCode", code);
                } else if (!codes.add(code)) {
                    c.error("code", "import.duplicateInFile", code);
                }
            }
            String zoneCode = c.text(r, "zone", 20, true);
            Zone zone = zoneCode == null ? null : zoneByCode.get(zoneCode.toUpperCase(Locale.ROOT));
            if (zoneCode != null && zone == null) {
                c.error("zone", "import.notFound", zoneCode);
            }
            String typeText = c.text(r, "locationType", 20, false);
            LocationType type = null;
            if (typeText != null) {
                try {
                    type = LocationType.valueOf(typeText.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    c.error("locationType", "import.badChoice", typeText, java.util.Arrays.toString(LocationType.values()));
                }
            }
            String aisle = c.text(r, "aisle", 10, false);
            String rack = c.text(r, "rack", 10, false);
            String level = c.text(r, "level", 10, false);
            String bin = c.text(r, "bin", 10, false);
            BigDecimal maxW = c.number(r, "maxWeightKg", false);
            BigDecimal maxV = c.number(r, "maxVolumeM3", false);
            BigDecimal seq = c.number(r, "pickSequence", true);
            if (c.failed()) {
                continue;
            }
            Location l = byCode.get(code);
            if (l == null) {
                l = new Location();
                l.setWarehouseId(warehouseId);
                l.setCode(code);
                l.setStatus(LocationStatus.AVAILABLE);
                created++;
            } else {
                updated++;
            }
            l.setZoneId(zone.getId());
            l.setAisle(aisle);
            l.setRack(rack);
            l.setLevel(level);
            l.setBin(bin);
            l.setLocationType(type != null ? type : l.getLocationType() != null ? l.getLocationType() : LocationType.BIN);
            l.setMaxWeightKg(maxW);
            l.setMaxVolumeM3(maxV);
            l.setPickSequence(seq == null ? null : seq.intValue());
            toSave.add(l);
        }
        return finish("LOCATION", rows.size(), created, updated, errors, dryRun, () -> locations.saveAll(toSave));
    }

    // ---------- shared

    private ImportResult finish(String entity, int rows, int created, int updated, List<ImportError> errors, boolean dryRun,
                                Runnable save) {
        boolean apply = errors.isEmpty() && !dryRun && rows > 0;
        if (apply) {
            save.run();
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("rows", rows);
            summary.put("created", created);
            summary.put("updated", updated);
            audit.log("IMPORT", entity, null, null, summary);
        } else {
            // Existing entities were modified in memory while checking (dry run or errors): make sure nothing is flushed
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        }
        return new ImportResult(apply, rows, errors.isEmpty() ? created : 0, errors.isEmpty() ? updated : 0, errors);
    }

    private boolean hasStock(Long productId) {
        Boolean b = jdbc.queryForObject("select exists (select 1 from inventory_transactions where product_id = ?)", Boolean.class, productId);
        return Boolean.TRUE.equals(b);
    }

    /**
     * Reads the first sheet: row 1 is the header ("Label (key)" or just "key"), data from row 2; empty rows are skipped.
     * Each map has the column keys plus "#" = the Excel row number shown to the user.
     */
    private List<Map<String, String>> read(InputStream in, List<Col> cols) {
        Set<String> known = cols.stream().map(Col::key).collect(Collectors.toSet());
        try (Workbook wb = WorkbookFactory.create(in)) {
            Sheet sh = wb.getSheetAt(0);
            Row header = sh.getRow(sh.getFirstRowNum());
            if (header == null) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, messages.get("import.badHeader"));
            }
            Map<Integer, String> keyAt = new HashMap<>();
            for (Cell c : header) {
                String k = headerKey(value(c));
                if (k != null && known.contains(k)) {
                    keyAt.put(c.getColumnIndex(), k);
                }
            }
            for (Col c : cols) {
                if (c.required() && !keyAt.containsValue(c.key())) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, messages.get("import.missingColumn", c.key()));
                }
            }
            List<Map<String, String>> out = new ArrayList<>();
            for (int i = header.getRowNum() + 1; i <= sh.getLastRowNum(); i++) {
                Row row = sh.getRow(i);
                if (row == null) {
                    continue;
                }
                Map<String, String> m = new HashMap<>();
                for (var e : keyAt.entrySet()) {
                    String v = value(row.getCell(e.getKey()));
                    if (v != null && !v.isBlank()) {
                        m.put(e.getValue(), v.trim());
                    }
                }
                if (m.isEmpty()) {
                    continue;
                }
                if (out.size() >= MAX_ROWS) {
                    throw new ApiException(ErrorCode.BULK_LIMIT_EXCEEDED, sh.getLastRowNum(), MAX_ROWS);
                }
                m.put("#", String.valueOf(i + 1));
                out.add(m);
            }
            return out;
        } catch (IOException | RuntimeException e) {
            if (e instanceof ApiException api) {
                throw api;
            }
            throw new ApiException(ErrorCode.VALIDATION_ERROR, messages.get("import.badFile"));
        }
    }

    private static String headerKey(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = HEADER_KEY.matcher(text.trim());
        return m.find() ? m.group(1) : text.replace("*", "").trim();
    }

    /** Cell as text: numbers without exponent or trailing zeros, formulas by their cached value. */
    private static String value(Cell c) {
        if (c == null) {
            return null;
        }
        CellType t = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        return switch (t) {
            case STRING -> c.getStringCellValue();
            case NUMERIC -> DateUtil.isCellDateFormatted(c) ? c.getLocalDateTimeCellValue().toLocalDate().toString()
                    : BigDecimal.valueOf(c.getNumericCellValue()).stripTrailingZeros().toPlainString();
            case BOOLEAN -> String.valueOf(c.getBooleanCellValue());
            default -> null;
        };
    }

    /** Checks of one row; errors carry the Excel row number and the column key. */
    private final class RowCheck {
        private final int row;
        private final List<ImportError> errors;
        private final String kind;
        private boolean failed;

        RowCheck(int row, List<ImportError> errors, String kind) {
            this.row = row;
            this.errors = errors;
            this.kind = kind;
        }

        void error(String col, String key, Object... args) {
            failed = true;
            errors.add(new ImportError(row, col, messages.get(key, args)));
        }

        boolean failed() {
            return failed;
        }

        String text(Map<String, String> r, String col, int max, boolean required) {
            String v = r.get(col);
            if (v == null || v.isBlank()) {
                if (required) {
                    error(col, "import.required", label(kind, col));
                }
                return null;
            }
            if (v.length() > max) {
                error(col, "import.tooLong", label(kind, col), max);
                return null;
            }
            return v;
        }

        Boolean flag(Map<String, String> r, String col) {
            String v = r.get(col);
            if (v == null) {
                return null;
            }
            return switch (v.trim().toLowerCase(Locale.ROOT)) {
                case "y", "yes", "true", "1", "x", "có", "co" -> true;
                case "n", "no", "false", "0", "không", "khong" -> false;
                default -> {
                    error(col, "import.badFlag", v);
                    yield null;
                }
            };
        }

        BigDecimal number(Map<String, String> r, String col, boolean integer) {
            String v = r.get(col);
            if (v == null) {
                return null;
            }
            try {
                BigDecimal n = new BigDecimal(v.replace(",", "."));
                if (n.signum() < 0 || (integer && n.stripTrailingZeros().scale() > 0)) {
                    throw new NumberFormatException();
                }
                return n;
            } catch (NumberFormatException e) {
                error(col, integer ? "import.badInteger" : "import.badNumber", v);
                return null;
            }
        }
    }
}

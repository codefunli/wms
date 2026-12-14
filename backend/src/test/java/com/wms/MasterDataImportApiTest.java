package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Excel import of products and locations (MD-07), product fields and lot corrections. */
@IntegrationTest
class MasterDataImportApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    TestData data;
    String admin;
    String n;
    long wh;
    long uom;
    String uomCode;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        uom = data.uom();
        uomCode = jdbc.queryForObject("select code from uoms where id = ?", String.class, uom);
    }

    @Test
    void productTemplateRoundTripsAndBadFilesWriteNothing() throws Exception {
        // The template's own header row is accepted as is
        byte[] template = call(get("/api/v1/products/import/template")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        List<String> header;
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(template))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            Row h = wb.getSheetAt(0).getRow(0);
            header = new java.util.ArrayList<>();
            h.forEach(c -> header.add(c.getStringCellValue()));
        }
        assertThat(header.get(0)).isEqualTo("Mã SKU (sku) *");
        String cat = "C" + n;
        jdbc.update("insert into categories (code, name) values (?, 'Danh mục')", cat);
        String existing = "OLD-" + n;
        jdbc.update("insert into products (owner_id, sku, name, base_uom_id, track_lot) values ((select id from owners where code = 'DEFAULT'), ?, 'Cũ', ?, true)", existing, uom);

        // One bad row (unknown unit) and one duplicate SKU: nothing is written, every error is reported
        byte[] bad = xlsx(header, List.of(
                row(header, "sku", "N1-" + n, "name", "Mới 1", "baseUom", uomCode, "barcode", "89" + n.hashCode()),
                row(header, "sku", "N2-" + n, "name", "Mới 2", "baseUom", "NOPE", "trackLot", "maybe"),
                row(header, "sku", "N1-" + n, "name", "Trùng", "baseUom", uomCode)));
        JsonNode r = body(upload("/api/v1/products/import", bad, Map.of()).andExpect(status().isOk()));
        assertThat(r.get("applied").asBoolean()).isFalse();
        assertThat(r.get("rows").asInt()).isEqualTo(3);
        assertThat(r.get("errors")).hasSize(3);
        assertThat(r.get("errors").get(0).get("row").asInt()).isEqualTo(3);
        assertThat(r.get("errors").get(0).get("column").asText()).isEqualTo("baseUom");
        assertThat(r.get("errors").get(0).get("message").asText()).contains("NOPE");
        assertThat(jdbc.queryForObject("select count(*) from products where sku like ?", Long.class, "N_-" + n)).isZero();

        // A valid file: dry run checks only, then the real import creates one and updates one
        byte[] good = xlsx(header, List.of(
                row(header, "sku", "N1-" + n, "name", "Mới 1", "baseUom", uomCode.toLowerCase(), "category", cat,
                        "trackExpiry", "Y", "shelfLifeDays", 180, "lengthCm", 5, "weightKg", 0.25, "minStock", 10, "maxStock", 100),
                row(header, "sku", existing, "name", "Cũ đã sửa", "baseUom", uomCode)));
        JsonNode dry = body(upload("/api/v1/products/import", good, Map.of("dryRun", "true")).andExpect(status().isOk()));
        assertThat(dry.get("applied").asBoolean()).isFalse();
        assertThat(dry.get("created").asInt()).isEqualTo(1);
        assertThat(dry.get("updated").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from products where sku = ?", Long.class, "N1-" + n)).isZero();

        JsonNode done = body(upload("/api/v1/products/import", good, Map.of()).andExpect(status().isOk()));
        assertThat(done.get("applied").asBoolean()).isTrue();
        Map<String, Object> p = jdbc.queryForMap("select * from products where sku = ?", "N1-" + n);
        assertThat(p.get("track_expiry")).isEqualTo(true);
        assertThat(p.get("track_lot")).isEqualTo(false);
        assertThat(p.get("shelf_life_days")).isEqualTo(180);
        assertThat(p.get("weight_kg").toString()).isEqualTo("0.250");
        assertThat(p.get("category_id")).isNotNull();
        // Flags left blank keep the existing value
        Map<String, Object> old = jdbc.queryForMap("select * from products where sku = ?", existing);
        assertThat(old.get("name")).isEqualTo("Cũ đã sửa");
        assertThat(old.get("track_lot")).isEqualTo(true);
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'IMPORT' and entity_type = 'PRODUCT' and new_value->>'created' = '1' and created_at > now() - interval '1 minute'", Long.class)).isPositive();

        // A file without the required columns is rejected as a whole
        byte[] noCols = xlsx(List.of("foo"), List.of(Map.of("foo", "x")));
        upload("/api/v1/products/import", noCols, Map.of()).andExpect(status().isBadRequest());
    }

    @Test
    void productFormKeepsDimensionsAndRejectsSharedBarcodes() throws Exception {
        long other = data.product(false);
        String code = "BC" + n;
        jdbc.update("insert into product_uoms (product_id, uom_id, conversion_factor, barcode) values (?, ?, 12, ?)", other, data.uom(), code);
        Map<String, Object> form = new HashMap<>(Map.of("sku", "D-" + n, "name", "Kích thước", "baseUomId", uom,
                "lengthCm", 10, "widthCm", 20, "heightCm", 30, "weightKg", 1.5, "imageUrl", "https://img.example/a.png"));
        form.put("barcode", code);
        call(post("/api/v1/products").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(form)))
                .andExpect(status().isConflict());
        form.put("barcode", "OK" + n);
        form.put("minStock", 50);
        form.put("maxStock", 10);
        call(post("/api/v1/products").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(form)))
                .andExpect(status().isBadRequest());
        form.put("maxStock", 500);
        JsonNode p = body(call(post("/api/v1/products").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(form)))
                .andExpect(status().isCreated()));
        assertThat(p.get("heightCm").decimalValue()).isEqualByComparingTo("30");
        assertThat(p.get("weightKg").decimalValue()).isEqualByComparingTo("1.5");
        assertThat(p.get("imageUrl").asText()).isEqualTo("https://img.example/a.png");
    }

    @Test
    void locationImportCreatesAndUpdatesWithinTheWarehouse() throws Exception {
        long zone = data.zone(wh);
        String zoneCode = jdbc.queryForObject("select code from zones where id = ?", String.class, zone);
        long kept = data.location(wh, zone, "X-" + n);
        List<String> header = List.of("Mã vị trí (code) *", "Mã khu (zone) *", "locationType", "pickSequence", "maxWeightKg");
        byte[] bad = xlsx(header, List.of(
                row(header, "code", "x-" + n, "zone", zoneCode, "pickSequence", 1.5),
                row(header, "code", "bad code", "zone", "NOZONE", "locationType", "SHELF")));
        JsonNode r = body(upload("/api/v1/locations/import", bad, Map.of("warehouseId", String.valueOf(wh))).andExpect(status().isOk()));
        assertThat(r.get("errors")).hasSize(4);

        byte[] good = xlsx(header, List.of(
                row(header, "code", "x-" + n, "zone", zoneCode, "pickSequence", 7, "maxWeightKg", 300),
                row(header, "code", "Y-" + n, "zone", zoneCode.toLowerCase(), "locationType", "pallet")));
        JsonNode done = body(upload("/api/v1/locations/import", good, Map.of("warehouseId", String.valueOf(wh))).andExpect(status().isOk()));
        assertThat(done.get("applied").asBoolean()).isTrue();
        assertThat(done.get("created").asInt()).isEqualTo(1);
        assertThat(done.get("updated").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select pick_sequence from locations where id = ?", Integer.class, kept)).isEqualTo(7);
        Map<String, Object> y = jdbc.queryForMap("select * from locations where warehouse_id = ? and code = ?", wh, "Y-" + n);
        assertThat(y.get("location_type")).isEqualTo("PALLET");
        assertThat(y.get("status")).isEqualTo("AVAILABLE");

        byte[] template = call(get("/api/v1/locations/import/template")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(template.length).isPositive();
    }

    @Test
    void lotsAreSearchedHeldAndCorrectedWithAudit() throws Exception {
        long product = data.product(true);
        long lot = data.lot(product, "L-" + n);
        long zone = data.zone(wh);
        long loc = data.location(wh, zone, "L-" + n);
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, lot_id, qty_on_hand) values (?, ?, ?, ?, 40)", wh, loc, product, lot);
        data.lot(product, "M-" + n);

        JsonNode page = body(call(get("/api/v1/lots").param("q", n).param("onHandOnly", "true")).andExpect(status().isOk()));
        assertThat(page.get("content")).hasSize(1);
        JsonNode l = page.get("content").get(0);
        assertThat(l.get("lotNo").asText()).isEqualTo("L-" + n);
        assertThat(l.get("qtyOnHand").decimalValue()).isEqualByComparingTo("40");
        assertThat(l.get("daysLeft").asInt()).isBetween(89, 91);

        // Expiry before manufacture is refused
        call(put("/api/v1/lots/" + lot).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mfgDate\":\"2026-05-01\",\"expiryDate\":\"2026-04-01\"}")).andExpect(status().isUnprocessableEntity());
        JsonNode held = body(call(put("/api/v1/lots/" + lot).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mfgDate\":\"2026-05-01\",\"expiryDate\":\"2027-05-01\",\"status\":\"HOLD\"}")).andExpect(status().isOk()));
        assertThat(held.get("status").asText()).isEqualTo("HOLD");
        assertThat(held.get("expiryDate").asText()).isEqualTo("2027-05-01");
        assertThat(body(call(get("/api/v1/lots").param("q", n).param("status", "HOLD"))).get("content")).hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where entity_type = 'LOT' and entity_id = ?", Long.class, lot)).isEqualTo(1);
    }

    // ---------- helpers

    static Map<String, Object> row(List<String> header, Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            String key = (String) kv[i];
            String col = header.stream().filter(h -> h.equals(key) || h.contains("(" + key + ")")).findFirst().orElseThrow();
            m.put(col, kv[i + 1]);
        }
        return m;
    }

    static byte[] xlsx(List<String> header, List<Map<String, Object>> rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet();
            Row h = sh.createRow(0);
            for (int i = 0; i < header.size(); i++) {
                h.createCell(i).setCellValue(header.get(i));
            }
            for (int r = 0; r < rows.size(); r++) {
                Row row = sh.createRow(r + 1);
                for (int i = 0; i < header.size(); i++) {
                    Object v = rows.get(r).get(header.get(i));
                    if (v instanceof Number num) {
                        row.createCell(i).setCellValue(num.doubleValue());
                    } else if (v != null) {
                        row.createCell(i).setCellValue(v.toString());
                    }
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    ResultActions upload(String url, byte[] file, Map<String, String> params) throws Exception {
        var req = multipart(url).file(new MockMultipartFile("file", "data.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", file));
        params.forEach(req::param);
        return call(req);
    }

    String login() throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", "admin", "password", "admin-test-pass"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }

    ResultActions call(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer " + admin).header("Accept-Language", "vi"));
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}

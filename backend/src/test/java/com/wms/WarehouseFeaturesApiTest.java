package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.wms.common.label.Gs1;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** ABC slotting, GS1 scanning, receiving and bin labels, Idempotency-Key. */
@IntegrationTest
class WarehouseFeaturesApiTest {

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
    long dock;
    long near;
    long middle;
    long far;
    long ea;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        dock = location(zone("RECEIVING"), "RCV-" + n, null);
        long storage = zone("STORAGE");
        near = location(storage, "A-" + n, 1);
        middle = location(storage, "B-" + n, 2);
        far = location(storage, "C-" + n, 3);
        location(zone("QUARANTINE"), "Q-" + n, null);
        location(zone("DAMAGE"), "D-" + n, null);
        ea = data.uom();
    }

    @Test
    void abcClassificationDrivesSlotting() throws Exception {
        long fast = product("FAST", false, false, null);
        long medium = product("MED", false, false, null);
        long slow = product("SLOW", false, false, null);
        picks(fast, 10);
        picks(medium, 2);
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 1)",
                wh, dock, slow);

        call(post("/api/v1/abc-classifications/recalculate?warehouseId=" + wh), null)
                .andExpect(jsonPath("$.products").value(3)).andExpect(jsonPath("$.a").value(1))
                .andExpect(jsonPath("$.b").value(1)).andExpect(jsonPath("$.c").value(1));
        JsonNode rows = body(call(get("/api/v1/abc-classifications?warehouseId=" + wh), null));
        assertThat(rows.get(0).get("productId").asLong()).isEqualTo(fast);
        assertThat(rows.get(0).get("effectiveClass").asText()).isEqualTo("A");
        assertThat(rows.get(2).get("effectiveClass").asText()).isEqualTo("C");

        // A goes to the start of the walk path, B to the middle, C to the end
        assertThat(topSuggestion(fast)).isEqualTo(near);
        assertThat(topSuggestion(medium)).isEqualTo(middle);
        assertThat(topSuggestion(slow)).isEqualTo(far);
        JsonNode s = body(call(get(suggest(slow)), null));
        assertThat(s.get(0).get("reasons").toString()).contains("EMPTY", "SLOT_C");

        // A manager promotes the slow item (for example a product launch)
        call(put("/api/v1/abc-classifications/" + wh + "/" + slow), Map.of("overrideClass", "A"))
                .andExpect(jsonPath("$[0].effectiveClass").value("A")).andExpect(jsonPath("$[0].abcClass").value("C"));
        assertThat(topSuggestion(slow)).isEqualTo(near);
        // Recalculation keeps the override
        call(post("/api/v1/abc-classifications/recalculate?warehouseId=" + wh), null).andExpect(status().isOk());
        assertThat(topSuggestion(slow)).isEqualTo(near);
    }

    @Test
    void gs1ScanReceivingLabelsAndBinLabels() throws Exception {
        String gtin = "893" + String.format("%09d", Math.abs(n.hashCode()) % 1_000_000_000);
        gtin = gtin + Gs1.checkDigit("0" + gtin);
        long milk = product("MILK", true, true, gtin);
        jdbc.update("update products set name = 'Sữa tươi Việt Nam 180ml' where id = ?", milk);
        long orderId = confirmedOrder(milk, 20);
        long receipt = body(call(post("/api/v1/inbound-orders/" + orderId + "/receipts"), Map.of("dockLocationId", dock))).get("id").asLong();

        // A supplier carton label: GTIN, expiry, count and lot all come from the barcode
        LocalDate exp = LocalDate.now().plusYears(1);
        String label = Gs1.humanReadable("0" + gtin, null, "LX1", exp, 12);
        call(get("/api/v1/barcodes/resolve").param("code", label), null)
                .andExpect(jsonPath("$.productId").value(milk)).andExpect(jsonPath("$.gs1").value(true))
                .andExpect(jsonPath("$.lotNo").value("LX1")).andExpect(jsonPath("$.count").value(12));
        call(post("/api/v1/receipts/" + receipt + "/scan"), Map.of("barcode", label))
                .andExpect(jsonPath("$.receiptLine.qty").value(12)).andExpect(jsonPath("$.receiptLine.lotNo").value("LX1"))
                .andExpect(jsonPath("$.receiptLine.expiryDate").value(exp.toString()))
                .andExpect(jsonPath("$.receiptLine.scannedBy").isNotEmpty());
        // Scanner output form (]C1 + GS separators), qty typed on the PDA
        String raw = "]C101" + "0" + gtin + "17" + exp.format(java.time.format.DateTimeFormatter.ofPattern("yyMMdd")) + "10LX1";
        call(post("/api/v1/receipts/" + receipt + "/scan"), Map.of("barcode", raw, "qty", 8, "damagedQty", 1))
                .andExpect(jsonPath("$.receiptLine.qty").value(8));

        // Before completion: one label per line and status, no destination yet
        byte[] pdf = call(get("/api/v1/receipts/" + receipt + "/labels?format=pdf"), null)
                .andExpect(status().isOk()).andExpect(header().string("Content-Type", "application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();
        PdfReader reader = new PdfReader(pdf);
        assertThat(reader.getNumberOfPages()).isEqualTo(3);
        String page1 = new PdfTextExtractor(reader).getTextFromPage(1);
        assertThat(page1).contains("Sữa tươi Việt Nam").contains("LX1").contains("(01)0" + gtin);

        call(post("/api/v1/receipts/" + receipt + "/complete"), null).andExpect(status().isOk());
        String zpl = call(get("/api/v1/receipts/" + receipt + "/labels?format=zpl&copies=2").header("Accept-Language", "vi"), null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(zpl.split("\\^XA", -1)).hasSize(7);
        // Built-in printer font: no diacritics; destination and GS1 mode D present
        assertThat(zpl).contains("Sua tuoi Viet Nam").contains("^BCN,180,Y,N,N,D^FD(01)0" + gtin)
                .contains("CAT VAO VI TRI").contains("D-" + n);

        byte[] bins = call(get("/api/v1/locations/labels?ids=" + near + "," + far), null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        PdfReader binReader = new PdfReader(bins);
        assertThat(binReader.getNumberOfPages()).isEqualTo(2);
        assertThat(new PdfTextExtractor(binReader).getTextFromPage(2)).contains("C-" + n);
    }

    @Test
    void idempotencyKeyReplaysInsteadOfReceivingTwice() throws Exception {
        long p = product("IDEM", false, false, "IDEM" + n);
        long orderId = confirmedOrder(p, 50);
        long receipt = body(call(post("/api/v1/inbound-orders/" + orderId + "/receipts"), Map.of("dockLocationId", dock))).get("id").asLong();
        String scan = "/api/v1/receipts/" + receipt + "/scan";
        String key = "scan-" + n.toLowerCase().replace("_", "-");
        Map<String, Object> body = Map.of("barcode", "IDEM" + n, "qty", 5);

        String first = call(post(scan).header("Idempotency-Key", key), body).andExpect(status().isOk())
                .andExpect(header().doesNotExist("Idempotency-Replayed")).andReturn().getResponse().getContentAsString();
        // Network retry: same key, same body → same response, nothing posted again
        String second = call(post(scan).header("Idempotency-Key", key), body).andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true")).andReturn().getResponse().getContentAsString();
        assertThat(second).isEqualTo(first);
        assertThat(jdbc.queryForObject("select qty_on_hand from inventory_balances where location_id = ? and product_id = ?",
                BigDecimal.class, dock, p)).isEqualByComparingTo("5");

        // Same key, other body → client bug
        call(post(scan).header("Idempotency-Key", key), Map.of("barcode", "IDEM" + n, "qty", 6))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        call(post(scan).header("Idempotency-Key", "bad key!"), body)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_INVALID"));

        // 4xx results are kept too: the retry gets the same error without running again
        String overKey = key + "-over";
        call(post(scan).header("Idempotency-Key", overKey), Map.of("barcode", "IDEM" + n, "qty", 100))
                .andExpect(jsonPath("$.code").value("OVER_RECEIPT"));
        call(post(scan).header("Idempotency-Key", overKey), Map.of("barcode", "IDEM" + n, "qty", 100))
                .andExpect(status().isUnprocessableEntity()).andExpect(header().string("Idempotency-Replayed", "true"));

        // Keys are per user: without the header nothing changes for normal calls
        call(post(scan), body).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select qty_on_hand from inventory_balances where location_id = ? and product_id = ?",
                BigDecimal.class, dock, p)).isEqualByComparingTo("10");
    }

    @Test
    void invalidQueryParameterIsA400NotA500() throws Exception {
        long p = product("BADQ", false, false, null);
        call(get(suggest(p).replace("qty=1", "qty=0")), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("qty"));
        call(get("/api/v1/putaway/suggestions?warehouseId=" + wh), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    /** A wrong path, method or content type is the caller's mistake: 404 / 405 / 415, not a server error. */
    @Test
    void wrongPathMethodOrContentTypeIsNotA500() throws Exception {
        call(get("/api/v1/no-such-api"), null).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ENDPOINT_NOT_FOUND"));
        call(get("/api/v1/outbound-orders/1/packages"), null).andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("POST")));
        mvc.perform(post("/api/v1/products").header("Authorization", "Bearer " + admin)
                        .contentType(org.springframework.http.MediaType.TEXT_PLAIN).content("x=1"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    // ---- helpers

    long topSuggestion(long productId) throws Exception {
        return body(call(get(suggest(productId)), null)).get(0).get("locationId").asLong();
    }

    String suggest(long productId) {
        return "/api/v1/putaway/suggestions?warehouseId=%d&productId=%d&qty=1".formatted(wh, productId);
    }

    void picks(long productId, int lines) {
        long admin = data.adminId();
        for (int i = 0; i < lines; i++) {
            jdbc.update("""
                    insert into inventory_transactions (txn_no, txn_type, warehouse_id, product_id, from_location_id, qty, performed_by)
                    values (?, 'PICK', ?, ?, ?, 1, ?)""", "T" + n + "-" + productId + "-" + i, wh, productId, dock, admin);
        }
    }

    long confirmedOrder(long productId, int qty) throws Exception {
        String order = """
                {"warehouseId":%d,"lines":[{"productId":%d,"uomId":%d,"expectedQty":%d}]}""".formatted(wh, productId, ea, qty);
        long id = body(call(post("/api/v1/inbound-orders"), order)).get("id").asLong();
        call(post("/api/v1/inbound-orders/" + id + "/confirm"), null).andExpect(status().isOk());
        return id;
    }

    long zone(String type) {
        return jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, ?) returning id",
                Long.class, wh, type.substring(0, 3) + n, type);
    }

    long location(long zoneId, String code, Integer pickSequence) {
        return jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code, pick_sequence) values (?, ?, ?, ?) returning id",
                Long.class, wh, zoneId, code, pickSequence);
    }

    long product(String sku, boolean trackLot, boolean trackExpiry, String barcode) {
        return jdbc.queryForObject("""
                insert into products (owner_id, sku, name, base_uom_id, track_lot, track_expiry, barcode)
                values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?, ?, ?) returning id""", Long.class, sku + "-" + n, "Hàng " + sku, ea, trackLot, trackExpiry, barcode);
    }

    String login() throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", "admin", "password", "admin-test-pass"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }

    ResultActions call(MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("Authorization", "Bearer " + admin);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(body instanceof String s ? s : json.writeValueAsString(body));
        }
        return mvc.perform(req.header("Accept-Language", "en"));
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}

package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.wms.common.label.Gs1;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** License plates (design doc 8.26): receive into an LPN, put it away and move it with one scan, contents follow stock. */
@IntegrationTest
class LpnApiTest {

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
    long ea;
    long dock;
    long s1;
    long s2;
    long a;
    long b;
    String eanA;
    String eanB;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        ea = data.uom();
        dock = location(zone("RECEIVING", "RCV"), "D-" + n, null);
        long sto = zone("STORAGE", "STO");
        s1 = location(sto, "S1-" + n, 1);
        s2 = location(sto, "S2-" + n, 2);
        String packCode = "PACK-" + n;
        location(zone("STAGING", "PAK"), packCode, null);
        jdbc.update("insert into settings (setting_key, warehouse_id, value) values ('outbound.packingLocationCode', ?, to_jsonb(?::text))",
                wh, packCode);
        eanA = "A" + n;
        eanB = "B" + n;
        a = product("A", eanA);
        b = product("B", eanB);
    }

    @Test
    void goodsReceivedIntoAnLpnArePutAwayAndMovedWithOneScanAndContentsFollowStock() throws Exception {
        JsonNode created = body(call(post("/api/v1/lpns"), Map.of("warehouseId", wh, "count", 2)).andExpect(status().isCreated()));
        long lp1 = created.get(0).get("id").asLong();
        String no1 = created.get(0).get("lpnNo").asText();
        long lp2 = created.get(1).get("id").asLong();
        String no2 = created.get(1).get("lpnNo").asText();
        assertThat(no1).startsWith("LP-");
        assertThat(created.get(0).get("status").asText()).isEqualTo("NEW");

        // ---- receiving into LPNs
        long inbound = body(call(post("/api/v1/inbound-orders"), """
                {"warehouseId":%d,"lines":[{"productId":%d,"uomId":%d,"expectedQty":10},{"productId":%d,"uomId":%d,"expectedQty":5}]}"""
                .formatted(wh, a, ea, b, ea))).get("id").asLong();
        call(post("/api/v1/inbound-orders/" + inbound + "/confirm"), null).andExpect(status().isOk());
        long receipt = body(call(post("/api/v1/inbound-orders/" + inbound + "/receipts"), Map.of("dockLocationId", dock))
                .andExpect(status().isCreated())).get("id").asLong();
        String scan = "/api/v1/receipts/" + receipt + "/scan";
        call(post(scan), Map.of("barcode", eanA, "qty", 6, "lpnCode", "LP-NOPE")).andExpect(jsonPath("$.code").value("LPN_NOT_FOUND"));
        call(post(scan), Map.of("barcode", eanA, "qty", 6, "lpnCode", no1.toLowerCase()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.receiptLine.lpnNo").value(no1));
        long bLine = body(call(post(scan), Map.of("barcode", eanB, "qty", 3, "lpnCode", no1)).andExpect(status().isOk()))
                .at("/receiptLine/id").asLong();
        // A mis-scan taken back leaves the LPN too
        call(delete("/api/v1/receipts/" + receipt + "/lines/" + bLine), null).andExpect(status().is2xxSuccessful());
        assertThat(content(lp1, b)).isEqualByComparingTo("0");
        call(post(scan), Map.of("barcode", eanB, "qty", 5, "lpnCode", no1)).andExpect(status().isOk());
        call(post(scan), Map.of("barcode", eanA, "qty", 4, "lpnCode", no2)).andExpect(status().isOk());
        JsonNode v1 = body(call(get("/api/v1/lpns/" + lp1), null).andExpect(status().isOk()));
        assertThat(v1.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(v1.get("locationCode").asText()).isEqualTo("D-" + n);
        assertThat(v1.get("contents")).hasSize(2);
        assertThat(v1.get("receiving").asBoolean()).isTrue();
        // Not before the receipt is complete
        call(post("/api/v1/lpns/" + lp1 + "/move"), Map.of("toLocation", "S1-" + n)).andExpect(jsonPath("$.code").value("INVALID_STATE"));

        // ---- putaway: one scan of the LPN and one of the bin completes every task of the LPN
        JsonNode done = body(call(post("/api/v1/receipts/" + receipt + "/complete"), null).andExpect(status().isOk()));
        assertThat(done.get("taskIds")).hasSize(3);
        JsonNode task = body(call(get("/api/v1/tasks/" + done.get("taskIds").get(0).asLong()), null));
        assertThat(task.get("lpnNo").asText()).isEqualTo(no1);
        JsonNode byCode = body(call(get("/api/v1/lpns/by-code?warehouseId=" + wh + "&code=" + no1.toLowerCase()), null).andExpect(status().isOk()));
        assertThat(byCode.get("putaway")).hasSize(2);
        JsonNode moved = body(call(post("/api/v1/lpns/" + lp1 + "/move"), Map.of("toLocation", "s1-" + n)).andExpect(status().isOk()));
        assertThat(moved.get("locationCode").asText()).isEqualTo("S1-" + n);
        assertThat(moved.get("putaway")).isEmpty();
        assertThat(moved.get("totalQty").decimalValue()).isEqualByComparingTo("11");
        assertThat(onHand(s1, a)).isEqualByComparingTo("6");
        assertThat(onHand(s1, b)).isEqualByComparingTo("5");
        assertThat(onHand(dock, a)).isEqualByComparingTo("4");
        assertThat(jdbc.queryForObject("select count(*) from tasks where lpn_id = ? and status = 'DONE'", Integer.class, lp1)).isEqualTo(2);

        // ---- a plain move of the whole LPN
        call(post("/api/v1/lpns/" + lp1 + "/move"), Map.of("toLocation", "S2-" + n)).andExpect(status().isOk())
                .andExpect(jsonPath("$.locationCode").value("S2-" + n));
        assertThat(onHand(s2, a)).isEqualByComparingTo("6");
        assertThat(onHand(s1, a)).isEqualByComparingTo("0");

        // ---- picking from the pallet: reserved goods keep it in place, the pick takes them out of the LPN
        long order = allocatedOrder(a, 4);
        call(post("/api/v1/lpns/" + lp1 + "/move"), Map.of("toLocation", "S1-" + n)).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        JsonNode rel = body(call(post("/api/v1/outbound-orders/" + order + "/release"), null).andExpect(status().isOk()));
        long pick = rel.get("taskIds").get(0).asLong();
        long pv = body(call(get("/api/v1/tasks/" + pick), null)).get("version").asLong();
        call(post("/api/v1/tasks/" + pick + "/confirm"), Map.of("version", pv, "scannedLocation", "S2-" + n, "scannedBarcode", eanA, "qty", 4))
                .andExpect(status().isOk());
        assertThat(content(lp1, a)).isEqualByComparingTo("2");
        assertThat(content(lp1, b)).isEqualByComparingTo("5");

        // ---- goods of LPN 2 put away task by task leave the LPN, which becomes empty
        long t2 = jdbc.queryForObject("select id from tasks where lpn_id = ?", Long.class, lp2);
        long tv = body(call(get("/api/v1/tasks/" + t2), null)).get("version").asLong();
        call(post("/api/v1/tasks/" + t2 + "/confirm"), Map.of("version", tv, "scannedLocation", "S1-" + n, "qty", 4)).andExpect(status().isOk());
        JsonNode v2 = body(call(get("/api/v1/lpns/" + lp2), null));
        assertThat(v2.get("status").asText()).isEqualTo("EMPTY");
        assertThat(v2.get("contents")).isEmpty();
        assertThat(v2.hasNonNull("locationCode")).isFalse();

        // ---- lookup and labels
        call(get("/api/v1/lpns?warehouseId=" + wh), null).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].lpnNo").value(no1)).andExpect(jsonPath("$.content[0].productCount").value(2));
        call(get("/api/v1/lpns?warehouseId=" + wh + "&q=s2-" + n.toLowerCase()), null).andExpect(jsonPath("$.totalElements").value(1));
        byte[] pdf = call(get("/api/v1/lpns/labels?ids=" + lp1 + "," + lp2), null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }

    // ---- helpers

    @Test
    void palletsInOneBinAreMergedAndSplitWithoutMovingStock() throws Exception {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 10)", wh, s1, a);
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 6)", wh, s1, b);
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 2)", wh, s2, a);
        long p1 = pallet(s1, Map.of(a, 7, b, 6));
        long p2 = pallet(s1, Map.of(a, 3));
        long p3 = pallet(s2, Map.of(a, 2));
        long fresh = pallet(null, Map.of());
        String no = "/api/v1/lpns/";
        long txns = jdbc.queryForObject("select count(*) from inventory_transactions", Long.class);

        // ---- split: part of pallet 1 onto an unused label, which is placed in the same bin
        JsonNode split = body(call(post(no + p1 + "/transfer"), Map.of("toLpn", lpnNo(fresh).toLowerCase(),
                "items", List.of(Map.of("productId", b, "qty", 4)))).andExpect(status().isOk()));
        assertThat(split.at("/to/status").asText()).isEqualTo("ACTIVE");
        assertThat(split.at("/to/locationCode").asText()).isEqualTo("S1-" + n);
        assertThat(content(p1, b)).isEqualByComparingTo("2");
        assertThat(content(fresh, b)).isEqualByComparingTo("4");
        call(post(no + p1 + "/transfer"), Map.of("toLpn", lpnNo(fresh), "items", List.of(Map.of("productId", b, "qty", 3))))
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(post(no + p1 + "/transfer"), Map.of("toLpn", lpnNo(p1))).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        // Not across bins
        call(post(no + p3 + "/transfer"), Map.of("toLpn", lpnNo(p1))).andExpect(jsonPath("$.code").value("INVALID_STATE"));

        // ---- merge: everything of pallet 2 onto pallet 1; pallet 2 is empty and free again
        JsonNode merged = body(call(post(no + p2 + "/transfer"), Map.of("toLpn", lpnNo(p1))).andExpect(status().isOk()));
        assertThat(merged.at("/from/status").asText()).isEqualTo("EMPTY");
        assertThat(merged.at("/from/locationCode").isMissingNode() || merged.at("/from/locationCode").isNull()).isTrue();
        assertThat(content(p1, a)).isEqualByComparingTo("10");
        assertThat(content(p1, b)).isEqualByComparingTo("2");
        // Stock itself did not move
        assertThat(onHand(s1, a)).isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("select count(*) from inventory_transactions", Long.class)).isEqualTo(txns);
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'LPN_TRANSFER' and entity_id = ?", Long.class, p2)).isEqualTo(1);
    }

    @Test
    void palletIsPickedPackedAndShippedWhole() throws Exception {
        jdbc.update("insert into settings (setting_key, warehouse_id, value) values ('outbound.gs1CompanyPrefix', null, '\"8930001\"'::jsonb)");
        try {
            jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 10)", wh, s1, a);
            long p = pallet(s1, Map.of(a, 10));
            String no = lpnNo(p);

            // ---- SSCC-18: extension 0 + company prefix + serial reference + check digit, created with the label
            byte[] label = call(get("/api/v1/lpns/labels?ids=" + p), null).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            String sscc = jdbc.queryForObject("select sscc from lpns where id = ?", String.class, p);
            assertThat(sscc).hasSize(18).startsWith("08930001");
            assertThat(Gs1.checkDigit(sscc.substring(0, 17))).isEqualTo(sscc.charAt(17) - '0');
            assertThat(new PdfTextExtractor(new PdfReader(label)).getTextFromPage(1)).contains(no, "(00)" + sscc);
            // The SSCC finds the pallet like its LPN code
            call(get("/api/v1/lpns/by-code?warehouseId=" + wh + "&code=(00)" + sscc), null).andExpect(jsonPath("$.id").value(p));

            // ---- picking: the pallet holds more than this order needs, so it is not picked whole
            long small = allocatedOrder(a, 4);
            long smallTask = body(call(post("/api/v1/outbound-orders/" + small + "/release"), null).andExpect(status().isOk())).get("taskIds").get(0).asLong();
            call(post("/api/v1/tasks/" + smallTask + "/pick-lpn"), Map.of("scannedLocation", "S1-" + n, "lpnCode", no))
                    .andExpect(jsonPath("$.code").value("INVALID_STATE"));
            long v = jdbc.queryForObject("select version from outbound_orders where id = ?", Long.class, small);
            call(post("/api/v1/outbound-orders/" + small + "/cancel"), Map.of("version", v)).andExpect(status().isOk());

            long order = allocatedOrder(a, 10);
            long task = body(call(post("/api/v1/outbound-orders/" + order + "/release"), null).andExpect(status().isOk())).get("taskIds").get(0).asLong();
            call(post("/api/v1/tasks/" + task + "/pick-lpn"), Map.of("scannedLocation", "S2-" + n, "lpnCode", no))
                    .andExpect(jsonPath("$.code").value("WRONG_LOCATION"));
            call(post("/api/v1/tasks/" + task + "/pick-lpn"), Map.of("scannedLocation", "S1-" + n, "lpnCode", sscc))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.taskIds[0]").value(task));
            assertThat(jdbc.queryForObject("select status from tasks where id = ?", String.class, task)).isEqualTo("DONE");
            assertThat(jdbc.queryForObject("select status from outbound_orders where id = ?", String.class, order)).isEqualTo("PICKED");
            JsonNode picked = body(call(get("/api/v1/lpns/" + p), null));
            assertThat(picked.get("locationCode").asText()).isEqualTo("PACK-" + n);
            assertThat(picked.get("orderNo").asText()).isNotBlank();
            assertThat(content(p, a)).isEqualByComparingTo("10");
            assertThat(onHand(s1, a)).isEqualByComparingTo("0");
            // Kept for the order: not moved elsewhere
            call(post("/api/v1/lpns/" + p + "/move"), Map.of("toLocation", "S2-" + n)).andExpect(jsonPath("$.code").value("INVALID_STATE"));

            // ---- packing: one package numbered with the SSCC, closed at once
            JsonNode view = body(call(get("/api/v1/outbound-orders/" + order + "/packing"), null));
            assertThat(view.get("pallets").get(0).get("lpnNo").asText()).isEqualTo(no);
            JsonNode pkg = body(call(post("/api/v1/outbound-orders/" + order + "/pallets"), Map.of("lpnCode", "(00)" + sscc, "weightKg", 180))
                    .andExpect(status().isCreated()));
            assertThat(pkg.get("packageNo").asText()).isEqualTo(sscc);
            assertThat(pkg.get("closed").asBoolean()).isTrue();
            assertThat(pkg.get("lpnNo").asText()).isEqualTo(no);
            assertThat(jdbc.queryForObject("select status from outbound_orders where id = ?", String.class, order)).isEqualTo("PACKED");
            call(post("/api/v1/outbound-orders/" + order + "/pallets"), Map.of("lpnCode", no)).andExpect(jsonPath("$.code").value("INVALID_STATE"));
            call(post("/api/v1/packages/" + pkg.get("id").asLong() + "/reopen"), null).andExpect(jsonPath("$.code").value("INVALID_STATE"));

            // ---- shipping: the pallet leaves with its label
            long ship = body(call(post("/api/v1/shipments"), Map.of("warehouseId", wh)).andExpect(status().isCreated())).get("id").asLong();
            call(post("/api/v1/shipments/" + ship + "/packages"), Map.of("packageNos", List.of(sscc))).andExpect(status().isOk());
            call(post("/api/v1/shipments/" + ship + "/ship"), Map.of()).andExpect(status().isOk());
            assertThat(jdbc.queryForObject("select status from lpns where id = ?", String.class, p)).isEqualTo("SHIPPED");
            assertThat(content(p, a)).isEqualByComparingTo("0");
            assertThat(jdbc.queryForObject("select status from outbound_orders where id = ?", String.class, order)).isEqualTo("SHIPPED");
            // A shipped label is not used again
            long fresh = pallet(s1, Map.of(a, 1));
            call(post("/api/v1/lpns/" + fresh + "/transfer"), Map.of("toLpn", no)).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        } finally {
            jdbc.update("delete from settings where setting_key = 'outbound.gs1CompanyPrefix' and warehouse_id is null");
        }
    }

    @Test
    void allocationReservesAWholePalletFirst() throws Exception {
        // Loose goods in the first bin of the walk, a pallet of the same lot further on
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 6)", wh, s1, b);
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 8)", wh, s2, b);
        long p = pallet(s2, Map.of(b, 8));
        long order = allocatedOrder(b, 8);
        assertThat(jdbc.queryForList("""
                select r.location_id from reservations r join outbound_order_lines l on l.id = r.outbound_order_line_id
                where l.outbound_order_id = ? and r.status = 'ACTIVE'""", Long.class, order)).containsExactly(s2);
        // More than the pallet: the pallet whole, the rest loose
        long more = allocatedOrder(b, 2);
        assertThat(jdbc.queryForList("""
                select r.location_id from reservations r join outbound_order_lines l on l.id = r.outbound_order_line_id
                where l.outbound_order_id = ? and r.status = 'ACTIVE'""", Long.class, more)).containsExactly(s1);
        assertThat(content(p, b)).isEqualByComparingTo("8");
    }

    long pallet(Long location, Map<Long, Integer> contents) {
        String no = "LP-" + n + "-" + jdbc.queryForObject("select count(*) + 1 from lpns", Long.class);
        long id = jdbc.queryForObject("insert into lpns (lpn_no, warehouse_id, location_id, status) values (?, ?, ?, ?) returning id", Long.class,
                no, wh, location, contents.isEmpty() ? "NEW" : "ACTIVE");
        contents.forEach((p, q) -> jdbc.update("insert into lpn_contents (lpn_id, product_id, qty) values (?, ?, ?)", id, p, q));
        return id;
    }

    String lpnNo(long id) {
        return jdbc.queryForObject("select lpn_no from lpns where id = ?", String.class, id);
    }

    long allocatedOrder(long productId, int qty) throws Exception {
        Map<String, Object> o = new HashMap<>();
        o.put("warehouseId", wh);
        o.put("shipToName", "Nguyễn Văn An");
        o.put("shipToAddress", "12 Lê Lợi, Quận 1, TP. Hồ Chí Minh");
        o.put("lines", List.of(Map.of("productId", productId, "uomId", ea, "orderedQty", qty)));
        long id = body(call(post("/api/v1/outbound-orders"), o).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/outbound-orders/" + id + "/confirm"), null).andExpect(status().isOk());
        call(post("/api/v1/outbound-orders/" + id + "/allocate"), Map.of("allowPartial", false)).andExpect(status().isOk());
        return id;
    }

    BigDecimal content(long lpn, long product) {
        return jdbc.queryForObject("select coalesce(sum(qty), 0) from lpn_contents where lpn_id = ? and product_id = ?", BigDecimal.class, lpn, product);
    }

    BigDecimal onHand(long location, long product) {
        return jdbc.queryForObject("select coalesce(sum(qty_on_hand), 0) from inventory_balances where location_id = ? and product_id = ?",
                BigDecimal.class, location, product);
    }

    long product(String sku, String barcode) {
        return jdbc.queryForObject("insert into products (owner_id, sku, name, base_uom_id, barcode) values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?) returning id",
                Long.class, sku + "-" + n, "Hàng " + sku, ea, barcode);
    }

    long zone(String type, String prefix) {
        return jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, ?) returning id",
                Long.class, wh, prefix + n, type);
    }

    long location(long zoneId, String code, Integer seq) {
        return jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code, pick_sequence) values (?, ?, ?, ?) returning id",
                Long.class, wh, zoneId, code, seq);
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
        return mvc.perform(req.header("Accept-Language", "vi"));
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}

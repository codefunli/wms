package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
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

/** Inbound order → receipt scans → QC → putaway tasks → order completed, through the REST API. */
@IntegrationTest
class InboundFlowApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    TestData data;
    String admin;
    long wh;
    long dock;
    long binA;
    long binB;
    long quarantineBin;
    long damageBin;
    String n;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        dock = location(zone("RECEIVING"), "RCV-" + n, null);
        long storage = zone("STORAGE");
        binA = location(storage, "A-" + n, null);
        binB = location(storage, "B-" + n, null);
        quarantineBin = location(zone("QUARANTINE"), "Q-" + n, null);
        damageBin = location(zone("DAMAGE"), "D-" + n, null);
    }

    @Test
    void fullInboundFlow() throws Exception {
        long ea = data.uom();
        long ctn = data.uom();
        long plain = product("P1", ea, false, false, false, null, "8930000" + n);
        jdbc.update("insert into product_uoms (product_id, uom_id, conversion_factor, barcode) values (?, ?, 12, ?)",
                plain, ctn, "CTN" + n);
        long food = product("P2", ea, true, true, true, 365, "8940000" + n);
        long other = product("P3", ea, false, false, false, null, "8950000" + n);
        LocalDate expiry = LocalDate.now().plusDays(300);

        // Create, then confirm: 2 cartons (= 24 units) of plain, 20 units of the QC-required food
        String order = """
                {"warehouseId":%d,"orderType":"PURCHASE","externalRef":"PO-%s","lines":[
                 {"productId":%d,"uomId":%d,"expectedQty":2},
                 {"productId":%d,"uomId":%d,"expectedQty":20}]}""".formatted(wh, n, plain, ctn, food, ea);
        JsonNode created = body(call(post("/api/v1/inbound-orders"), order).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.lines[0].expectedBaseQty").value(24))
                .andExpect(jsonPath("$.allowedActions[1]").value("confirm")));
        long orderId = created.get("id").asLong();
        assertThat(created.get("orderNo").asText()).startsWith("PN-");
        call(post("/api/v1/inbound-orders/" + orderId + "/confirm"), Map.of("version", 99))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        call(post("/api/v1/inbound-orders/" + orderId + "/confirm"), Map.of("version", created.get("version").asLong()))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
        call(put("/api/v1/inbound-orders/" + orderId), order).andExpect(jsonPath("$.code").value("INVALID_STATE"));

        // The dock must be a RECEIVING location
        call(post("/api/v1/inbound-orders/" + orderId + "/receipts"), Map.of("dockLocationId", binA))
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        long receipt = body(call(post("/api/v1/inbound-orders/" + orderId + "/receipts"), Map.of("dockLocationId", dock))
                .andExpect(status().isCreated())).get("id").asLong();
        String scan = "/api/v1/receipts/" + receipt + "/scan";

        call(post(scan), Map.of("barcode", "NOPE" + n, "qty", 1)).andExpect(jsonPath("$.code").value("BARCODE_NOT_FOUND"));
        call(post(scan), Map.of("barcode", "8950000" + n, "qty", 1)).andExpect(jsonPath("$.code").value("WRONG_PRODUCT"));
        // One carton = 12 base units
        call(post(scan), Map.of("barcode", "CTN" + n, "qty", 1))
                .andExpect(jsonPath("$.receiptLine.qty").value(12))
                .andExpect(jsonPath("$.orderLine.remainingQty").value(12));
        assertThat(orderStatus(orderId)).isEqualTo("RECEIVING");
        call(post(scan), Map.of("barcode", "8930000" + n, "qty", 13))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("OVER_RECEIPT"));
        call(post(scan), Map.of("barcode", "8930000" + n, "qty", 12, "damagedQty", 2))
                .andExpect(jsonPath("$.receiptLine.damagedQty").value(2))
                .andExpect(jsonPath("$.warnings").isEmpty());

        call(post(scan), Map.of("barcode", "8940000" + n, "qty", 10)).andExpect(jsonPath("$.code").value("LOT_REQUIRED"));
        call(post(scan), Map.of("barcode", "8940000" + n, "qty", 10, "lotNo", "l1"))
                .andExpect(jsonPath("$.code").value("EXPIRY_REQUIRED"));
        long foodLine1 = body(call(post(scan), Map.of("barcode", "8940000" + n, "qty", 10, "lotNo", "l1", "expiryDate", expiry.toString()))
                .andExpect(jsonPath("$.receiptLine.lotNo").value("L1"))
                .andExpect(jsonPath("$.receiptLine.qcStatus").value("PENDING"))).at("/receiptLine/id").asLong();
        call(post(scan), Map.of("barcode", "8940000" + n, "qty", 1, "lotNo", "L1", "expiryDate", expiry.plusDays(1).toString()))
                .andExpect(jsonPath("$.code").value("LOT_EXPIRY_MISMATCH"));
        // Same lot again: expiry may be left out, it comes from the lot
        long foodLine2 = body(call(post(scan), Map.of("barcode", "8940000" + n, "qty", 10, "lotNo", "L1")))
                .at("/receiptLine/id").asLong();
        long lotId = jdbc.queryForObject("select id from lots where product_id = ? and lot_no = 'L1'", Long.class, food);
        assertThat(qty(dock, food, "QUARANTINE")).isEqualByComparingTo("20");
        assertThat(qty(dock, plain, "AVAILABLE")).isEqualByComparingTo("22");
        assertThat(qty(dock, plain, "DAMAGED")).isEqualByComparingTo("2");

        // QC: one line passes, the other fails
        String qc = "/api/v1/receipts/" + receipt + "/lines/";
        call(put(qc + foodLine1 + "/qc"), Map.of("result", "PASSED")).andExpect(jsonPath("$.qcStatus").value("PASSED"));
        call(put(qc + foodLine2 + "/qc"), Map.of("result", "FAILED")).andExpect(jsonPath("$.qcStatus").value("FAILED"));
        call(put(qc + foodLine2 + "/qc"), Map.of("result", "PASSED")).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(qty(dock, food, "AVAILABLE")).isEqualByComparingTo("10");
        assertThat(qty(dock, food, "DAMAGED")).isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("select count(*) from inventory_transactions where ref_type = 'RECEIPT' and ref_id = ? and txn_type = 'STATUS_CHANGE'",
                Integer.class, receipt)).isEqualTo(2);

        // Complete: 5 putaway tasks (plain 12, plain 10 + 2 damaged, food 10 available, food 10 damaged)
        JsonNode done = body(call(post("/api/v1/receipts/" + receipt + "/complete"), null)
                .andExpect(jsonPath("$.receipt.status").value("COMPLETED")));
        List<Long> taskIds = new ArrayList<>();
        done.get("taskIds").forEach(t -> taskIds.add(t.asLong()));
        assertThat(taskIds).hasSize(5);
        assertThat(orderStatus(orderId)).isEqualTo("RECEIVED");
        call(post(scan), Map.of("barcode", "8930000" + n, "qty", 1)).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(post("/api/v1/inbound-orders/" + orderId + "/cancel"), null).andExpect(jsonPath("$.code").value("INVALID_STATE"));

        for (long taskId : taskIds) {
            JsonNode task = body(call(get("/api/v1/tasks/" + taskId), null).andExpect(jsonPath("$.taskType").value("PUTAWAY")));
            String stockStatus = task.get("stockStatus").asText();
            long to = task.get("toLocationId").asLong();
            BigDecimal taskQty = task.get("qty").decimalValue();
            if (stockStatus.equals("DAMAGED")) {
                assertThat(to).isEqualTo(damageBin);
                // Damaged goods may not go to a storage bin
                call(post("/api/v1/tasks/" + taskId + "/confirm"), Map.of("scannedLocation", "a-" + n, "qty", taskQty))
                        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
            } else {
                assertThat(to).isIn(binA, binB);
            }
            String code = jdbc.queryForObject("select code from locations where id = ?", String.class, to);
            call(post("/api/v1/tasks/" + taskId + "/claim"), null).andExpect(jsonPath("$.status").value("ASSIGNED"));
            if (taskQty.compareTo(BigDecimal.TEN) == 0 && stockStatus.equals("AVAILABLE")) {
                // Partial confirm, then the rest
                call(post("/api/v1/tasks/" + taskId + "/confirm"), Map.of("scannedLocation", code, "qty", 4))
                        .andExpect(jsonPath("$.status").value("IN_PROGRESS")).andExpect(jsonPath("$.doneQty").value(4));
                call(post("/api/v1/tasks/" + taskId + "/confirm"), Map.of("scannedLocation", code, "qty", 7))
                        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
                taskQty = taskQty.subtract(BigDecimal.valueOf(4));
            }
            call(post("/api/v1/tasks/" + taskId + "/confirm"), Map.of("scannedLocation", code, "qty", taskQty))
                    .andExpect(jsonPath("$.status").value("DONE"));
        }

        assertThat(orderStatus(orderId)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("select coalesce(sum(qty_on_hand), 0) from inventory_balances where location_id = ?",
                BigDecimal.class, dock)).isEqualByComparingTo("0");
        assertThat(qty(damageBin, food, "DAMAGED")).isEqualByComparingTo("10");
        assertThat(qty(damageBin, plain, "DAMAGED")).isEqualByComparingTo("2");
        assertThat(jdbc.queryForObject("select coalesce(sum(qty_on_hand), 0) from inventory_balances where product_id = ? and lot_id = ? and status = 'AVAILABLE' and location_id in (?, ?)",
                BigDecimal.class, food, lotId, binA, binB)).isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("select count(*) from tasks where ref_type = 'RECEIPT_LINE' and status = 'DONE' and id = any(?)",
                Integer.class, (Object) taskIds.toArray(new Long[0]))).isEqualTo(5);
    }

    @Test
    void putawaySuggestionsAndCapacity() throws Exception {
        long ea = data.uom();
        long p = product("P4", ea, false, false, false, null, "8960000" + n);
        long q = product("P5", ea, false, false, false, null, "8970000" + n);
        jdbc.update("update products set weight_kg = 1 where id in (?, ?)", p, q);
        long small = location(jdbc.queryForObject("select zone_id from locations where id = ?", Long.class, binA), "S-" + n, new BigDecimal("15"));
        // binA already holds the same product, binB another product
        balance(binA, p, 5);
        balance(binB, q, 5);

        JsonNode s = body(call(get("/api/v1/putaway/suggestions?warehouseId=%d&productId=%d&qty=10".formatted(wh, p)), null)
                .andExpect(status().isOk()));
        assertThat(s.get(0).get("locationId").asLong()).isEqualTo(binA);
        List<Long> ids = new ArrayList<>();
        s.forEach(x -> ids.add(x.get("locationId").asLong()));
        assertThat(ids).doesNotContain(binB, quarantineBin, damageBin, dock).contains(small);
        // 20 kg does not fit the 15 kg bin
        JsonNode big = body(call(get("/api/v1/putaway/suggestions?warehouseId=%d&productId=%d&qty=20".formatted(wh, p)), null));
        big.forEach(x -> assertThat(x.get("locationId").asLong()).isNotEqualTo(small));
        // Quarantined goods only go to the quarantine zone
        JsonNode qs = body(call(get("/api/v1/putaway/suggestions?warehouseId=%d&productId=%d&qty=1&status=QUARANTINE".formatted(wh, p)), null));
        assertThat(qs).hasSize(1);
        assertThat(qs.get(0).get("locationId").asLong()).isEqualTo(quarantineBin);

        // Receive 20 and put them into the small bin: refused, then forced by a manager
        long orderId = confirmedOrder(p, ea, 20);
        long receipt = body(call(post("/api/v1/inbound-orders/" + orderId + "/receipts"), Map.of("dockLocationId", dock))).get("id").asLong();
        call(post("/api/v1/receipts/" + receipt + "/scan"), Map.of("barcode", "8960000" + n, "qty", 20)).andExpect(status().isOk());
        long task = body(call(post("/api/v1/receipts/" + receipt + "/complete"), null)).get("taskIds").get(0).asLong();
        call(post("/api/v1/tasks/" + task + "/confirm"), Map.of("scannedLocation", "S-" + n, "qty", 20))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("LOCATION_FULL"));
        call(post("/api/v1/tasks/" + task + "/confirm"), Map.of("scannedLocation", "S-" + n, "qty", 20, "force", true))
                .andExpect(jsonPath("$.status").value("DONE")).andExpect(jsonPath("$.toLocationId").value(small));
        assertThat(qty(small, p, "AVAILABLE")).isEqualByComparingTo("20");
    }

    @Test
    void draftEditDeleteLineCloseAndShelfLife() throws Exception {
        long ea = data.uom();
        long p = product("P6", ea, false, false, false, null, "8980000" + n);
        long food = product("P7", ea, false, true, false, 100, "8990000" + n);

        // Draft: edit then delete
        long draft = body(call(post("/api/v1/inbound-orders"), orderJson(p, ea, 5))).get("id").asLong();
        call(put("/api/v1/inbound-orders/" + draft), orderJson(p, ea, 7)).andExpect(jsonPath("$.lines[0].expectedQty").value(7));
        call(delete("/api/v1/inbound-orders/" + draft), null).andExpect(status().isNoContent());
        call(get("/api/v1/inbound-orders/" + draft), null).andExpect(status().isNotFound());

        // Cancel before receiving
        long cancelled = confirmedOrder(p, ea, 5);
        call(post("/api/v1/inbound-orders/" + cancelled + "/cancel"), null).andExpect(jsonPath("$.status").value("CANCELLED"));

        String order = """
                {"warehouseId":%d,"lines":[{"productId":%d,"uomId":%d,"expectedQty":10},{"productId":%d,"uomId":%d,"expectedQty":10}]}"""
                .formatted(wh, p, ea, food, ea);
        long orderId = body(call(post("/api/v1/inbound-orders"), order)).get("id").asLong();
        call(post("/api/v1/inbound-orders/" + orderId + "/confirm"), null).andExpect(status().isOk());
        long receipt = body(call(post("/api/v1/inbound-orders/" + orderId + "/receipts"), Map.of("dockLocationId", dock))).get("id").asLong();
        String scan = "/api/v1/receipts/" + receipt + "/scan";

        // Mis-scan, then delete the line: stock and received quantity go back, the order back to CONFIRMED
        long line = body(call(post(scan), Map.of("barcode", "8980000" + n, "qty", 3))).at("/receiptLine/id").asLong();
        call(delete("/api/v1/receipts/" + receipt + "/lines/" + line), null).andExpect(status().isNoContent());
        assertThat(qty(dock, p, "AVAILABLE")).isEqualByComparingTo("0");
        assertThat(orderStatus(orderId)).isEqualTo("CONFIRMED");

        // Expiry-tracked product without lots: lot named after the expiry; 30 of 100 days left → quarantine
        LocalDate shortExpiry = LocalDate.now().plusDays(30);
        call(post(scan), Map.of("barcode", "8990000" + n, "qty", 10, "expiryDate", shortExpiry.toString()))
                .andExpect(jsonPath("$.warnings[0]").value("LOW_SHELF_LIFE"))
                .andExpect(jsonPath("$.receiptLine.lotNo").value("EXP-" + shortExpiry.toString().replace("-", "")))
                .andExpect(jsonPath("$.receiptLine.qcStatus").value("PENDING"));
        assertThat(qty(dock, food, "QUARANTINE")).isEqualByComparingTo("10");
        call(post(scan), Map.of("barcode", "8980000" + n, "qty", 6)).andExpect(status().isOk());

        // Close with a shortage needs the receipt completed first
        call(post("/api/v1/inbound-orders/" + orderId + "/close"), null).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        JsonNode done = body(call(post("/api/v1/receipts/" + receipt + "/complete"), null));
        assertThat(orderStatus(orderId)).isEqualTo("RECEIVING");
        long quarantineTask = done.get("taskIds").get(0).asLong();
        call(get("/api/v1/tasks/" + quarantineTask), null)
                .andExpect(jsonPath("$.stockStatus").value("QUARANTINE")).andExpect(jsonPath("$.toLocationId").value(quarantineBin));
        call(post("/api/v1/inbound-orders/" + orderId + "/close"), null).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.lines[0].receivedQty").value(6)).andExpect(jsonPath("$.lines[0].remainingQty").value(4));

        // Task queue: next hands out the most urgent pending task of the warehouse, then release puts it back
        JsonNode next = body(call(post("/api/v1/tasks/next?warehouseId=" + wh), null).andExpect(jsonPath("$.status").value("ASSIGNED")));
        call(post("/api/v1/tasks/" + next.get("id").asLong() + "/release"), null).andExpect(jsonPath("$.status").value("PENDING"));
        call(get("/api/v1/tasks?warehouseId=" + wh + "&refType=RECEIPT_LINE"), null).andExpect(jsonPath("$.totalElements").value(2));
    }

    // ---- helpers

    long confirmedOrder(long productId, long uomId, int qty) throws Exception {
        long id = body(call(post("/api/v1/inbound-orders"), orderJson(productId, uomId, qty))).get("id").asLong();
        call(post("/api/v1/inbound-orders/" + id + "/confirm"), null).andExpect(status().isOk());
        return id;
    }

    String orderJson(long productId, long uomId, int qty) {
        return """
                {"warehouseId":%d,"lines":[{"productId":%d,"uomId":%d,"expectedQty":%d}]}""".formatted(wh, productId, uomId, qty);
    }

    long zone(String type) {
        return jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, ?) returning id",
                Long.class, wh, type + n, type);
    }

    long location(long zoneId, String code, BigDecimal maxWeight) {
        return jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code, max_weight_kg) values (?, ?, ?, ?) returning id",
                Long.class, wh, zoneId, code, maxWeight);
    }

    long product(String sku, long uom, boolean trackLot, boolean trackExpiry, boolean requiresQc, Integer shelfLife, String barcode) {
        return jdbc.queryForObject("""
                insert into products (owner_id, sku, name, base_uom_id, track_lot, track_expiry, requires_qc, shelf_life_days, barcode)
                values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?, ?, ?, ?, ?) returning id""", Long.class,
                sku + "-" + n, "Hàng " + sku, uom, trackLot, trackExpiry, requiresQc, shelfLife, barcode);
    }

    void balance(long locationId, long productId, int qty) {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', ?)",
                wh, locationId, productId, qty);
    }

    BigDecimal qty(long locationId, long productId, String status) {
        return jdbc.queryForObject("select coalesce(sum(qty_on_hand), 0) from inventory_balances where location_id = ? and product_id = ? and status = ?",
                BigDecimal.class, locationId, productId, status);
    }

    String orderStatus(long id) {
        return jdbc.queryForObject("select status from inbound_orders where id = ?", String.class, id);
    }

    String login() throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", "admin", "password", "admin-test-pass"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }

    ResultActions call(MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("Authorization", "Bearer " + admin).header("Accept-Language", "en");
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(body instanceof String s ? s : json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }
}

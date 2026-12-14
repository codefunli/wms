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
import com.wms.integration.IntegrationDtos.DocumentStatus;
import com.wms.integration.IntegrationOrderService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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

/** Serial numbers (design doc 8.25): captured at receipt, packing and returns; shipped with the carton; looked up. */
@IntegrationTest
class SerialApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    IntegrationOrderService integration;

    TestData data;
    String admin;
    String n;
    long wh;
    long ea;
    long dock;
    long pickBin;
    long phone;
    String ean;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        ea = data.uom();
        dock = location(zone("RECEIVING", "RCV"), "D-" + n, null);
        pickBin = location(zone("PICKING", "PCK"), "P-" + n, 1);
        String packCode = "PACK-" + n;
        location(zone("STAGING", "PAK"), packCode, null);
        jdbc.update("insert into settings (setting_key, warehouse_id, value) values ('outbound.packingLocationCode', ?, to_jsonb(?::text))",
                wh, packCode);
        // The flows below capture serials at packing; serialsScannedAtPicking turns capture at picking on
        jdbc.update("insert into settings (setting_key, warehouse_id, value) values ('outbound.serialAtPick', ?, 'false'::jsonb)", wh);
        ean = OutboundFlowApiTest.ean13("8930099" + String.format("%05d", Math.abs(n.hashCode()) % 100000));
        phone = jdbc.queryForObject("""
                insert into products (owner_id, sku, name, base_uom_id, track_serial, barcode) values ((select id from owners where code = 'DEFAULT'), ?, 'Điện thoại', ?, true, ?) returning id""",
                Long.class, "PHONE-" + n, ea, ean);
    }

    @Test
    void serialsFollowEachUnitFromReceiptThroughShipmentAndBack() throws Exception {
        // ---- receipt: one serial per unit, normalised, no duplicates, a mis-scan is undone
        long inbound = body(call(post("/api/v1/inbound-orders"), """
                {"warehouseId":%d,"lines":[{"productId":%d,"uomId":%d,"expectedQty":3}]}""".formatted(wh, phone, ea))).get("id").asLong();
        call(post("/api/v1/inbound-orders/" + inbound + "/confirm"), null).andExpect(status().isOk());
        long receipt = body(call(post("/api/v1/inbound-orders/" + inbound + "/receipts"), Map.of("dockLocationId", dock))
                .andExpect(status().isCreated())).get("id").asLong();
        String scan = "/api/v1/receipts/" + receipt + "/scan";
        call(post(scan), Map.of("barcode", ean, "qty", 2)).andExpect(jsonPath("$.code").value("SERIAL_COUNT_MISMATCH"));
        call(post(scan), Map.of("barcode", ean, "qty", 2, "serials", List.of("a-" + n, "A-" + n)))
                .andExpect(jsonPath("$.code").value("SERIAL_DUPLICATE"));
        call(post(scan), Map.of("barcode", ean, "qty", 2, "serials", List.of(" a-" + n + " ", "b-" + n)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.receiptLine.serials[0]").value("A-" + n));
        call(post(scan), Map.of("barcode", ean, "qty", 1, "serials", List.of("A-" + n)))
                .andExpect(jsonPath("$.code").value("SERIAL_NOT_AVAILABLE"));
        long mis = body(call(post(scan), Map.of("barcode", ean, "qty", 1, "serials", List.of("C-" + n))).andExpect(status().isOk()))
                .at("/receiptLine/id").asLong();
        call(delete("/api/v1/receipts/" + receipt + "/lines/" + mis), null).andExpect(status().is2xxSuccessful());
        assertThat(serialStatus("C-" + n)).isNull();
        call(post(scan), Map.of("barcode", ean, "qty", 1, "serials", List.of("C-" + n))).andExpect(status().isOk());
        assertThat(serialStatus("A-" + n)).isEqualTo("IN_STOCK");
        JsonNode receiptView = body(call(get("/api/v1/receipts/" + receipt), null));
        assertThat(receiptView.get("lines").get(0).get("serials").toString()).contains("A-" + n, "B-" + n);

        // ---- outbound: pick 2 (from stock booked straight in the bin), pack with serials, ship
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 5)",
                wh, pickBin, phone);
        long order = pickedOrder(2);
        long box = body(call(post("/api/v1/outbound-orders/" + order + "/packages"), null).andExpect(status().isCreated())).get("id").asLong();
        String pack = "/api/v1/packages/" + box + "/scan";
        call(post(pack), Map.of("barcode", ean)).andExpect(jsonPath("$.code").value("SERIAL_COUNT_MISMATCH"));
        JsonNode p1 = body(call(post(pack), Map.of("barcode", ean, "serials", List.of("A-" + n))).andExpect(status().isOk()));
        call(post(pack), Map.of("barcode", ean, "serials", List.of("A-" + n))).andExpect(jsonPath("$.code").value("SERIAL_NOT_AVAILABLE"));
        assertThat(serialStatus("A-" + n)).isEqualTo("PACKED");
        // Taking the line out of the carton puts the serial back in stock
        call(delete("/api/v1/packages/" + box + "/items/" + p1.get("items").get(0).get("id").asLong()), null).andExpect(status().isOk());
        assertThat(serialStatus("A-" + n)).isEqualTo("IN_STOCK");
        // A serial the system has never seen (stock that came in before tracking) is captured at packing
        JsonNode p2 = body(call(post(pack), Map.of("barcode", ean, "qty", 2, "serials", List.of("A-" + n, "NEW-" + n)))
                .andExpect(status().isOk()));
        assertThat(p2.get("items").get(0).get("serials").toString()).contains("A-" + n, "NEW-" + n);
        call(post("/api/v1/packages/" + box + "/close"), Map.of()).andExpect(status().isOk());
        String packageNo = p2.get("packageNo").asText();
        long ship = body(call(post("/api/v1/shipments"), Map.of("warehouseId", wh)).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/shipments/" + ship + "/packages"), Map.of("packageNos", List.of(packageNo))).andExpect(status().isOk());
        call(post("/api/v1/shipments/" + ship + "/ship"), Map.of()).andExpect(status().isOk());
        assertThat(serialStatus("A-" + n)).isEqualTo("SHIPPED");
        assertThat(serialStatus("NEW-" + n)).isEqualTo("SHIPPED");
        assertThat(serialStatus("B-" + n)).isEqualTo("IN_STOCK");

        // ---- delivery note and the outbound.shipped payload list the serials that left
        byte[] note = call(get("/api/v1/outbound-orders/" + order + "/delivery-note"), null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        String text = new PdfTextExtractor(new PdfReader(note)).getTextFromPage(1);
        assertThat(text).contains("PHIẾU GIAO HÀNG", orderNo(order), "A-" + n, "NEW-" + n, packageNo, "Người nhận hàng");
        assertThat(text).doesNotContain("B-" + n);
        DocumentStatus shipped = integration.outboundStatus(order);
        assertThat(shipped.serials()).extracting(m -> m.get("serialNo")).containsExactlyInAnyOrder("A-" + n, "NEW-" + n);
        assertThat(shipped.serials()).allSatisfy(m -> assertThat(m.get("packageNo")).isEqualTo(packageNo));

        // ---- lookup: where it went and its history
        JsonNode found = body(call(get("/api/v1/serials?q=a-" + n.toLowerCase()), null).andExpect(status().isOk()));
        assertThat(found.get("totalElements").asInt()).isEqualTo(1);
        JsonNode row = found.get("content").get(0);
        assertThat(row.get("status").asText()).isEqualTo("SHIPPED");
        assertThat(row.get("orderNo").asText()).isEqualTo(orderNo(order));
        JsonNode detail = body(call(get("/api/v1/serials/" + row.get("id").asLong()), null).andExpect(status().isOk()));
        assertThat(detail.get("packageNo").asText()).isEqualTo(packageNo);
        List<String> events = new ArrayList<>();
        detail.get("events").forEach(e -> events.add(e.get("event").asText()));
        assertThat(events).containsExactly("RECEIVED", "PACKED", "UNPACKED", "PACKED", "SHIPPED");
        call(get("/api/v1/serials?status=IN_STOCK&warehouseId=" + wh), null).andExpect(jsonPath("$.totalElements").value(2));

        // ---- customer return: only serials shipped on that order; inspection splits by serial
        long line = jdbc.queryForObject("select id from outbound_order_lines where outbound_order_id = ?", Long.class, order);
        long rma = body(call(post("/api/v1/return-orders"), Map.of("warehouseId", wh, "outboundOrderId", order, "reason", "Lỗi",
                "lines", List.of(Map.of("outboundOrderLineId", line, "productId", phone, "qty", 2)))).andExpect(status().isCreated()))
                .get("id").asLong();
        returnScan(rma, List.of("B-" + n)).andExpect(jsonPath("$.code").value("SERIAL_NOT_AVAILABLE"));
        returnScan(rma, List.of("ZZ-" + n)).andExpect(jsonPath("$.code").value("SERIAL_NOT_ON_ORDER"));
        Map<String, Object> two = new HashMap<>(Map.of("locationId", dock, "productId", phone, "qty", 2,
                "serials", List.of("A-" + n, "NEW-" + n)));
        call(post("/api/v1/return-orders/" + rma + "/receive"), two).andExpect(status().isOk());
        assertThat(serialStatus("A-" + n)).isEqualTo("IN_RETURN");
        JsonNode received = body(call(post("/api/v1/return-orders/" + rma + "/finish-receiving"), Map.of()).andExpect(status().isOk()));
        JsonNode retLine = received.get("lines").get(0);
        assertThat(retLine.get("trackSerial").asBoolean()).isTrue();
        assertThat(retLine.get("serials")).hasSize(2);
        String inspect = "/api/v1/return-orders/" + rma + "/lines/" + retLine.get("id").asLong() + "/inspect";
        call(post(inspect), Map.of("results", List.of(Map.of("qty", 1, "condition", "GOOD", "disposition", "RESTOCK"),
                Map.of("qty", 1, "condition", "DAMAGED", "disposition", "SCRAP")))).andExpect(jsonPath("$.code").value("SERIAL_COUNT_MISMATCH"));
        call(post(inspect), Map.of("results", List.of(
                Map.of("qty", 1, "condition", "GOOD", "disposition", "RESTOCK", "serials", List.of("a-" + n)),
                Map.of("qty", 1, "condition", "DAMAGED", "disposition", "SCRAP", "serials", List.of("NEW-" + n)))))
                .andExpect(status().isOk());
        JsonNode closed = body(call(post("/api/v1/return-orders/" + rma + "/close"), Map.of()).andExpect(status().isOk()));
        assertThat(closed.get("lines").get(0).get("results").get(1).get("serials").get(0).asText()).isEqualTo("NEW-" + n);
        assertThat(serialStatus("A-" + n)).isEqualTo("IN_STOCK");
        assertThat(serialStatus("NEW-" + n)).isEqualTo("SCRAPPED");
    }

    @Test
    void cancellingAPackedOrderPutsItsSerialsBackInStock() throws Exception {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 2)",
                wh, pickBin, phone);
        long order = pickedOrder(1);
        call(get("/api/v1/outbound-orders/" + order + "/delivery-note"), null).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        long box = body(call(post("/api/v1/outbound-orders/" + order + "/packages"), null)).get("id").asLong();
        call(post("/api/v1/packages/" + box + "/scan"), Map.of("barcode", ean, "serials", List.of("X-" + n))).andExpect(status().isOk());
        assertThat(serialStatus("X-" + n)).isEqualTo("PACKED");
        long v = jdbc.queryForObject("select version from outbound_orders where id = ?", Long.class, order);
        call(post("/api/v1/outbound-orders/" + order + "/cancel"), Map.of("version", v)).andExpect(status().isOk());
        assertThat(serialStatus("X-" + n)).isEqualTo("IN_STOCK");
        assertThat(jdbc.queryForObject("select package_id from serial_numbers where serial_no = ?", Long.class, "X-" + n)).isNull();
    }

    // ---- helpers

    @Test
    void serialsScannedAtPickingAreTheOnesPacked() throws Exception {
        jdbc.update("update settings set value = 'true'::jsonb where setting_key = 'outbound.serialAtPick' and warehouse_id = ?", wh);
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 5)",
                wh, pickBin, phone);
        for (String s : List.of("S1-", "S2-", "S3-")) {
            jdbc.update("insert into serial_numbers (product_id, serial_no, status, warehouse_id) values (?, ?, 'IN_STOCK', ?)", phone, s + n, wh);
        }
        long a = allocatedOrder(2);
        long b = allocatedOrder(1);
        long wave = body(call(post("/api/v1/waves"), Map.of("warehouseId", wh, "orderIds", List.of(a, b), "pickMethod", "DISCRETE"))
                .andExpect(status().isCreated())).get("id").asLong();
        JsonNode rel = body(call(post("/api/v1/waves/" + wave + "/release"), null).andExpect(status().isOk()));
        Map<Long, JsonNode> taskOf = new HashMap<>();
        for (JsonNode id : rel.get("taskIds")) {
            JsonNode t = body(call(get("/api/v1/tasks/" + id.asLong()), null));
            taskOf.put(t.get("refId").asLong(), t);
        }
        JsonNode ta = taskOf.get(a);
        assertThat(ta.get("serialsRequired").asBoolean()).isTrue();

        // ---- picking: one serial per unit, in stock here; an unknown serial is captured
        call(post("/api/v1/tasks/" + ta.get("id").asLong() + "/confirm"), pickBody(ta, 2, List.of()))
                .andExpect(jsonPath("$.code").value("SERIAL_COUNT_MISMATCH"));
        call(post("/api/v1/tasks/" + ta.get("id").asLong() + "/confirm"), pickBody(ta, 2, List.of("S1-" + n, "NEW-" + n)))
                .andExpect(status().isOk());
        assertThat(serialStatus("S1-" + n)).isEqualTo("PICKED");
        assertThat(serialStatus("NEW-" + n)).isEqualTo("PICKED");
        JsonNode tb = taskOf.get(b);
        call(post("/api/v1/tasks/" + tb.get("id").asLong() + "/confirm"), pickBody(tb, 1, List.of("S1-" + n)))
                .andExpect(jsonPath("$.code").value("SERIAL_NOT_AVAILABLE"));
        call(post("/api/v1/tasks/" + tb.get("id").asLong() + "/confirm"), pickBody(tb, 1, List.of("S2-" + n))).andExpect(status().isOk());

        // ---- packing: only picked serials; the packing screen lists them
        JsonNode view = body(call(get("/api/v1/outbound-orders/" + a + "/packing"), null));
        assertThat(view.get("lines").get(0).get("pickedSerials").toString()).contains("S1-" + n, "NEW-" + n);
        long box = body(call(post("/api/v1/outbound-orders/" + a + "/packages"), null).andExpect(status().isCreated())).get("id").asLong();
        String pack = "/api/v1/packages/" + box + "/scan";
        call(post(pack), Map.of("barcode", ean, "serials", List.of("S3-" + n))).andExpect(jsonPath("$.code").value("SERIAL_NOT_PICKED"));
        // A unit picked for another order of the wave is swapped with one of this order's
        JsonNode p1 = body(call(post(pack), Map.of("barcode", ean, "serials", List.of("S2-" + n))).andExpect(status().isOk()));
        assertThat(serialStatus("S2-" + n)).isEqualTo("PACKED");
        assertThat(lineOrder("S1-" + n)).isEqualTo(b);
        // Taken out of the carton it is picked again, still for this order
        call(delete("/api/v1/packages/" + box + "/items/" + p1.get("items").get(0).get("id").asLong()), null).andExpect(status().isOk());
        assertThat(serialStatus("S2-" + n)).isEqualTo("PICKED");
        assertThat(lineOrder("S2-" + n)).isEqualTo(a);
        call(post(pack), Map.of("barcode", ean, "qty", 2, "serials", List.of("S2-" + n, "NEW-" + n))).andExpect(status().isOk());

        // ---- cancelling the other order puts its picked unit back in stock
        long v = jdbc.queryForObject("select version from outbound_orders where id = ?", Long.class, b);
        call(post("/api/v1/outbound-orders/" + b + "/cancel"), Map.of("version", v)).andExpect(status().isOk());
        assertThat(serialStatus("S1-" + n)).isEqualTo("IN_STOCK");
        assertThat(jdbc.queryForList("""
                select e.event from serial_events e join serial_numbers s on s.id = e.serial_id
                where s.product_id = ? and s.serial_no = ? order by e.id""", String.class, phone, "S1-" + n))
                .containsExactly("PICKED", "UNPICKED");
    }

    @Test
    void aUnitLeftBehindByACancelledOrderOfTheWaveIsPackedInPlaceOfOne() throws Exception {
        jdbc.update("update settings set value = 'true'::jsonb where setting_key = 'outbound.serialAtPick' and warehouse_id = ?", wh);
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 3)",
                wh, pickBin, phone);
        for (String s : List.of("T1-", "T2-", "T3-")) {
            jdbc.update("insert into serial_numbers (product_id, serial_no, status, warehouse_id) values (?, ?, 'IN_STOCK', ?)", phone, s + n, wh);
        }
        long a = allocatedOrder(1);
        long b = allocatedOrder(1);
        long wave = body(call(post("/api/v1/waves"), Map.of("warehouseId", wh, "orderIds", List.of(a, b), "pickMethod", "DISCRETE"))
                .andExpect(status().isCreated())).get("id").asLong();
        for (JsonNode id : body(call(post("/api/v1/waves/" + wave + "/release"), null).andExpect(status().isOk())).get("taskIds")) {
            JsonNode t = body(call(get("/api/v1/tasks/" + id.asLong()), null));
            String serial = t.get("refId").asLong() == a ? "T1-" + n : "T2-" + n;
            call(post("/api/v1/tasks/" + id.asLong() + "/confirm"), pickBody(t, 1, List.of(serial))).andExpect(status().isOk());
        }
        // Order a is cancelled after its unit T1 went into b's slot (and b's T2 into a's, going back to storage)
        long v = jdbc.queryForObject("select version from outbound_orders where id = ?", Long.class, a);
        call(post("/api/v1/outbound-orders/" + a + "/cancel"), Map.of("version", v)).andExpect(status().isOk());
        assertThat(serialStatus("T1-" + n)).isEqualTo("IN_STOCK");

        long box = body(call(post("/api/v1/outbound-orders/" + b + "/packages"), null).andExpect(status().isCreated())).get("id").asLong();
        String pack = "/api/v1/packages/" + box + "/scan";
        // Any other unit in stock is still refused
        call(post(pack), Map.of("barcode", ean, "serials", List.of("T3-" + n))).andExpect(jsonPath("$.code").value("SERIAL_NOT_PICKED"));
        call(post(pack), Map.of("barcode", ean, "serials", List.of("T1-" + n))).andExpect(status().isOk());
        assertThat(serialStatus("T1-" + n)).isEqualTo("PACKED");
        assertThat(lineOrder("T1-" + n)).isEqualTo(b);
        assertThat(serialStatus("T2-" + n)).isEqualTo("IN_STOCK");
        assertThat(jdbc.queryForList("""
                select e.event from serial_events e join serial_numbers s on s.id = e.serial_id
                where s.product_id = ? and s.serial_no = ? order by e.id""", String.class, phone, "T2-" + n))
                .containsExactly("PICKED", "UNPICKED");
    }

    Map<String, Object> pickBody(JsonNode task, int qty, List<String> serials) {
        return Map.of("version", task.get("version").asLong(), "scannedLocation", "P-" + n, "scannedBarcode", ean, "qty", qty,
                "serials", serials);
    }

    Long lineOrder(String serialNo) {
        return jdbc.queryForObject("""
                select l.outbound_order_id from serial_numbers s join outbound_order_lines l on l.id = s.outbound_order_line_id
                where s.product_id = ? and s.serial_no = ?""", Long.class, phone, serialNo);
    }

    long allocatedOrder(int qty) throws Exception {
        Map<String, Object> o = new HashMap<>();
        o.put("warehouseId", wh);
        o.put("shipToName", "Trần Thị Bình");
        o.put("lines", List.of(Map.of("productId", phone, "uomId", ea, "orderedQty", qty)));
        long id = body(call(post("/api/v1/outbound-orders"), o).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/outbound-orders/" + id + "/confirm"), null).andExpect(status().isOk());
        call(post("/api/v1/outbound-orders/" + id + "/allocate"), Map.of("allowPartial", false)).andExpect(status().isOk());
        return id;
    }

    long pickedOrder(int qty) throws Exception {
        Map<String, Object> o = new HashMap<>();
        o.put("warehouseId", wh);
        o.put("shipToName", "Nguyễn Văn An");
        o.put("shipToAddress", "12 Lê Lợi, Quận 1, TP. Hồ Chí Minh");
        o.put("lines", List.of(Map.of("productId", phone, "uomId", ea, "orderedQty", qty)));
        long id = body(call(post("/api/v1/outbound-orders"), o).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/outbound-orders/" + id + "/confirm"), null).andExpect(status().isOk());
        call(post("/api/v1/outbound-orders/" + id + "/allocate"), Map.of("allowPartial", false)).andExpect(status().isOk());
        JsonNode rel = body(call(post("/api/v1/outbound-orders/" + id + "/release"), null).andExpect(status().isOk()));
        long task = rel.get("taskIds").get(0).asLong();
        long v = body(call(get("/api/v1/tasks/" + task), null)).get("version").asLong();
        call(post("/api/v1/tasks/" + task + "/confirm"), Map.of("version", v, "scannedLocation", "P-" + n, "scannedBarcode", ean, "qty", qty))
                .andExpect(status().isOk());
        return id;
    }

    ResultActions returnScan(long rma, List<String> serials) throws Exception {
        return call(post("/api/v1/return-orders/" + rma + "/receive"),
                Map.of("locationId", dock, "productId", phone, "qty", serials.size(), "serials", serials));
    }

    String serialStatus(String serialNo) {
        return jdbc.queryForList("select status from serial_numbers where product_id = ? and serial_no = ?", String.class, phone, serialNo)
                .stream().findFirst().orElse(null);
    }

    String orderNo(long id) {
        return jdbc.queryForObject("select order_no from outbound_orders where id = ?", String.class, id);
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

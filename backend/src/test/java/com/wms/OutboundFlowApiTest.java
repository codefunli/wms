package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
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

/** Outbound end to end: allocation, waves, picking with scan checks, short pick, packing, shipping, cancel. */
@IntegrationTest
class OutboundFlowApiTest {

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
    long pickBin;
    long storageBin;
    long pack;
    String packCode;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        ea = data.uom();
        pickBin = location(zone("PICKING", "PCK"), "P-" + n, 1);
        storageBin = location(zone("STORAGE", "STO"), "S-" + n, 5);
        packCode = "PACK-" + n;
        pack = location(zone("STAGING", "PAK"), packCode, null);
        jdbc.update("insert into settings (setting_key, warehouse_id, value) values ('outbound.packingLocationCode', ?, to_jsonb(?::text))",
                wh, packCode);
    }

    @Test
    void fefoAllocationScanCheckedPickingPackingAndShipping() throws Exception {
        String ean = ean13("8930077" + String.format("%05d", Math.abs(n.hashCode()) % 100000));
        long milk = product("MILK", true, true, ean);
        long other = product("OTHER", false, false, ean13("8930088" + String.format("%05d", Math.abs(n.hashCode()) % 100000)));
        long soon = lot(milk, "L1-" + n, 60);
        long later = lot(milk, "L2-" + n, 200);
        long tooShort = lot(milk, "L3-" + n, 10);
        stock(storageBin, milk, soon, 30);
        stock(pickBin, milk, later, 100);
        stock(pickBin, milk, tooShort, 50);

        long order = confirmedOrder(milk, 40);
        // FEFO: the lot expiring first (in storage) before the picking face; the lot with < 30 days left is skipped
        JsonNode alloc = body(call(post("/api/v1/outbound-orders/" + order + "/allocate"), Map.of("allowPartial", false))
                .andExpect(status().isOk()));
        assertThat(alloc.get("fullyAllocated").asBoolean()).isTrue();
        JsonNode res = alloc.get("lines").get(0).get("reservations");
        assertThat(res).hasSize(2);
        assertThat(res.get(0).get("lotId").asLong()).isEqualTo(soon);
        assertThat(res.get(0).get("qty").decimalValue()).isEqualByComparingTo("30");
        assertThat(res.get(1).get("lotId").asLong()).isEqualTo(later);
        assertThat(res.get(1).get("qty").decimalValue()).isEqualByComparingTo("10");
        assertThat(reserved(storageBin, milk, soon)).isEqualByComparingTo("30");

        JsonNode rel = body(call(post("/api/v1/outbound-orders/" + order + "/release"), null).andExpect(status().isOk()));
        assertThat(rel.get("tasksCreated").asInt()).isEqualTo(2);
        assertThat(orderStatus(order)).isEqualTo("PICKING");
        long t1 = taskFor(rel, soon);
        long t2 = taskFor(rel, later);

        // Scan checks: wrong bin, wrong product, a later-expiring lot is not an allowed substitute
        confirm(t1, "P-" + n, ean, null, 30).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("WRONG_LOCATION"));
        confirm(t1, "S-" + n, data.sku(other).isEmpty() ? null : barcode(other), null, 30)
                .andExpect(jsonPath("$.code").value("WRONG_PRODUCT"));
        confirm(t1, "S-" + n, ean, "L2-" + n, 30).andExpect(jsonPath("$.code").value("WRONG_LOT"));

        // Partial pick, then the rest; the reservation travels to the packing location with the goods
        confirm(t1, "S-" + n, ean, "L1-" + n, 20).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        confirm(t1, "S-" + n, ean, null, 10).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"));
        String gs1 = Gs1.humanReadable(Gs1.gtin14(ean), null, "L2-" + n, null, null);
        confirm(t2, "P-" + n, gs1, null, 10).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"));
        assertThat(orderStatus(order)).isEqualTo("PICKED");
        assertThat(onHand(pack, milk, soon)).isEqualByComparingTo("30");
        assertThat(reserved(pack, milk, soon)).isEqualByComparingTo("30");
        assertThat(onHand(storageBin, milk, soon)).isEqualByComparingTo("0");

        // Packing: lots are taken from what was picked; over-packing is refused
        long box = body(call(post("/api/v1/outbound-orders/" + order + "/packages"), null).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/packages/" + box + "/scan"), Map.of("barcode", ean, "qty", 25)).andExpect(status().isOk());
        call(post("/api/v1/packages/" + box + "/scan"), Map.of("barcode", ean, "qty", 20))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        JsonNode packed = body(call(post("/api/v1/packages/" + box + "/scan"), Map.of("barcode", ean, "qty", 15)).andExpect(status().isOk()));
        assertThat(packed.get("items")).hasSize(2);
        assertThat(orderStatus(order)).isEqualTo("PICKED");
        JsonNode closed = body(call(post("/api/v1/packages/" + box + "/close"), Map.of("weightKg", 4.5)).andExpect(status().isOk()));
        assertThat(closed.get("closed").asBoolean()).isTrue();
        assertThat(orderStatus(order)).isEqualTo("PACKED");

        byte[] label = call(get("/api/v1/packages/" + box + "/label"), null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        String text = new PdfTextExtractor(new PdfReader(label)).getTextFromPage(1);
        assertThat(text).contains(closed.get("packageNo").asText()).contains("Nguyễn Văn An");

        String waveNo = body(call(get("/api/v1/outbound-orders/" + order), null)).get("waveNo").asText();
        long waveId = jdbc.queryForObject("select id from waves where wave_no = ?", Long.class, waveNo);
        byte[] pickList = call(get("/api/v1/waves/" + waveId + "/pick-list"), null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        // Long test codes wrap inside table cells, so compare without whitespace
        assertThat(new PdfTextExtractor(new PdfReader(pickList)).getTextFromPage(1).replaceAll("\\s+", "")).contains("S-" + n).contains("L1-" + n).contains("HàngMILK");
        assertThat(jdbc.queryForObject("select status from waves where id = ?", String.class, waveId)).isEqualTo("COMPLETED");

        // Shipping issues the picked stock from the packing location and closes the order
        long ship = body(call(post("/api/v1/shipments"), Map.of("warehouseId", wh, "trackingNo", "GHN" + n))
                .andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/shipments/" + ship + "/packages"), Map.of("packageNos", List.of(closed.get("packageNo").asText().toLowerCase())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("READY"));
        call(post("/api/v1/shipments/" + ship + "/ship"), Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SHIPPED")).andExpect(jsonPath("$.orders[0].status").value("SHIPPED"));
        JsonNode line = body(call(get("/api/v1/outbound-orders/" + order), null)).get("lines").get(0);
        assertThat(line.get("shippedQty").decimalValue()).isEqualByComparingTo("40");
        assertThat(line.get("shortQty").decimalValue()).isEqualByComparingTo("0");
        assertThat(onHand(pack, milk, soon)).isEqualByComparingTo("0");
        assertThat(onHand(pickBin, milk, later)).isEqualByComparingTo("90");
        assertThat(jdbc.queryForObject("select count(*) from inventory_transactions where txn_type = 'SHIP' and ref_type = 'SHIPMENT' and ref_id = ?",
                Integer.class, ship)).isEqualTo(3); // partial pick of L1 → two pick lines, plus L2
        assertThat(jdbc.queryForObject("select count(*) from reservations r join outbound_order_lines l on l.id = r.outbound_order_line_id "
                + "where l.outbound_order_id = ? and r.status = 'SHIPPED'", Integer.class, order)).isEqualTo(3);
    }

    @Test
    void shortPickHoldsStockReallocatesAndCancelSendsGoodsBack() throws Exception {
        long water = product("WATER", false, false, null);
        stock(pickBin, water, null, 5);
        stock(storageBin, water, null, 20);
        long order = confirmedOrder(water, 8);
        call(post("/api/v1/outbound-orders/" + order + "/allocate"), null).andExpect(status().isOk());
        JsonNode rel = body(call(post("/api/v1/outbound-orders/" + order + "/release"), null).andExpect(status().isOk()));
        long fromFace = -1, fromStorage = -1;
        for (JsonNode id : rel.get("taskIds")) {
            JsonNode t = body(call(get("/api/v1/tasks/" + id.asLong()), null));
            if (t.get("fromLocationId").asLong() == pickBin) {
                fromFace = t.get("id").asLong();
                assertThat(t.get("qty").decimalValue()).isEqualByComparingTo("5");
            } else {
                fromStorage = t.get("id").asLong();
            }
        }

        // Only 2 of 5 found: the other 3 are held at the bin for a count and allocated again from storage
        long v = body(call(get("/api/v1/tasks/" + fromFace), null)).get("version").asLong();
        JsonNode sh = body(call(post("/api/v1/tasks/" + fromFace + "/short"), Map.of("version", v, "pickedQty", 2))
                .andExpect(status().isOk()));
        assertThat(sh.get("missingQty").decimalValue()).isEqualByComparingTo("3");
        assertThat(sh.get("heldQty").decimalValue()).isEqualByComparingTo("3");
        assertThat(sh.get("reallocatedQty").decimalValue()).isEqualByComparingTo("3");
        assertThat(sh.get("shortQty").decimalValue()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select qty_on_hand from inventory_balances where location_id = ? and product_id = ? and status = 'HOLD'",
                BigDecimal.class, pickBin, water)).isEqualByComparingTo("3");
        long again = sh.get("newTaskIds").get(0).asLong();

        confirm(fromStorage, "S-" + n, null, null, 3).andExpect(status().isOk());
        confirm(again, "S-" + n, null, null, 3).andExpect(status().isOk());
        assertThat(orderStatus(order)).isEqualTo("PICKED");
        assertThat(onHand(pack, water, null)).isEqualByComparingTo("8");

        // Cancel after picking: reservations released, one MOVE task brings the 8 back from the packing location
        long ov = body(call(get("/api/v1/outbound-orders/" + order), null)).get("version").asLong();
        JsonNode moves = body(call(post("/api/v1/outbound-orders/" + order + "/cancel"), Map.of("version", ov)).andExpect(status().isOk()));
        assertThat(moves).hasSize(1);
        assertThat(moves.get(0).get("taskType").asText()).isEqualTo("MOVE");
        assertThat(moves.get(0).get("qty").decimalValue()).isEqualByComparingTo("8");
        assertThat(moves.get(0).get("fromLocationId").asLong()).isEqualTo(pack);
        assertThat(reserved(pack, water, null)).isEqualByComparingTo("0");
        assertThat(orderStatus(order)).isEqualTo("CANCELLED");
    }

    @Test
    void partialAllocationAndPartialShipmentFollowTheSettings() throws Exception {
        long item = product("ITEM", false, false, ean13("8930099" + String.format("%05d", Math.abs(n.hashCode()) % 100000)));
        stock(pickBin, item, null, 6);
        long order = confirmedOrder(item, 10);

        call(post("/api/v1/outbound-orders/" + order + "/allocate"), Map.of("allowPartial", false))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        assertThat(reserved(pickBin, item, null)).isEqualByComparingTo("0");
        assertThat(orderStatus(order)).isEqualTo("CONFIRMED");

        JsonNode alloc = body(call(post("/api/v1/outbound-orders/" + order + "/allocate"), Map.of("allowPartial", true)).andExpect(status().isOk()));
        assertThat(alloc.get("fullyAllocated").asBoolean()).isFalse();
        assertThat(alloc.get("lines").get(0).get("shortQty").decimalValue()).isEqualByComparingTo("4");

        long ov = body(call(get("/api/v1/outbound-orders/" + order), null)).get("version").asLong();
        call(post("/api/v1/outbound-orders/" + order + "/deallocate"), Map.of("version", ov)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
        assertThat(reserved(pickBin, item, null)).isEqualByComparingTo("0");

        call(post("/api/v1/outbound-orders/" + order + "/allocate"), Map.of("allowPartial", true)).andExpect(status().isOk());
        JsonNode rel = body(call(post("/api/v1/outbound-orders/" + order + "/release"), null));
        confirm(rel.get("taskIds").get(0).asLong(), "P-" + n, barcode(item), null, 6).andExpect(status().isOk());
        long box = body(call(post("/api/v1/outbound-orders/" + order + "/packages"), null)).get("id").asLong();
        call(post("/api/v1/packages/" + box + "/scan"), Map.of("barcode", barcode(item), "qty", 6)).andExpect(status().isOk());
        String boxNo = body(call(post("/api/v1/packages/" + box + "/close"), null).andExpect(status().isOk())).get("packageNo").asText();
        long ship = body(call(post("/api/v1/shipments"), Map.of("warehouseId", wh))).get("id").asLong();
        call(post("/api/v1/shipments/" + ship + "/packages"), Map.of("packageNos", List.of(boxNo))).andExpect(status().isOk());

        // Short orders ship only when partial shipment is allowed; the shortage is then recorded on the line
        call(post("/api/v1/shipments/" + ship + "/ship"), null).andExpect(status().isConflict());
        jdbc.update("insert into settings (setting_key, warehouse_id, value) values ('outbound.allowPartialShipment', ?, 'true'::jsonb)", wh);
        call(post("/api/v1/shipments/" + ship + "/ship"), null).andExpect(status().isOk());
        JsonNode line = body(call(get("/api/v1/outbound-orders/" + order), null)).get("lines").get(0);
        assertThat(line.get("shippedQty").decimalValue()).isEqualByComparingTo("6");
        assertThat(line.get("shortQty").decimalValue()).isEqualByComparingTo("4");
        assertThat(onHand(pickBin, item, null)).isEqualByComparingTo("0");
    }

    // ---- helpers

    ResultActions confirm(long taskId, String location, String barcode, String lotNo, int qty) throws Exception {
        long v = body(call(get("/api/v1/tasks/" + taskId), null)).get("version").asLong();
        Map<String, Object> b = new HashMap<>(Map.of("version", v, "scannedLocation", location, "qty", qty));
        if (barcode != null) {
            b.put("scannedBarcode", barcode);
        }
        if (lotNo != null) {
            b.put("lotNo", lotNo);
        }
        return call(post("/api/v1/tasks/" + taskId + "/confirm"), b);
    }

    @Test
    void batchWavePicksEachBinOnceThenSortsToOrderSlots() throws Exception {
        String eanA = ean13("8930101" + String.format("%05d", Math.abs(n.hashCode()) % 100000));
        String eanB = ean13("8930102" + String.format("%05d", Math.abs(n.hashCode()) % 100000));
        long a = product("BA", false, false, eanA);
        long b = product("BB", false, false, eanB);
        stock(pickBin, a, null, 12);
        stock(storageBin, b, null, 10);
        long o1 = allocated(Map.of(a, 5));
        long o2 = allocated(Map.of(a, 3, b, 2));
        long o3 = allocated(Map.of(a, 4));
        long wave = batchWave(o1, o2, o3);
        JsonNode rel = body(call(post("/api/v1/waves/" + wave + "/release"), null).andExpect(status().isOk()));
        // A: three orders, one bin -> one batch pick; B: a single pick stays an ordinary task
        assertThat(rel.get("tasksCreated").asInt()).isEqualTo(2);
        long parent = jdbc.queryForObject("select id from tasks where ref_type = 'WAVE' and ref_id = ?", Long.class, wave);
        JsonNode pv = body(call(get("/api/v1/tasks/" + parent), null));
        assertThat(pv.get("qty").decimalValue()).isEqualByComparingTo("12");
        assertThat(pv.get("batchOrders").asInt()).isEqualTo(3);
        assertThat(jdbc.queryForList("select sort_slot from outbound_orders where id in (?, ?, ?) order by id", Integer.class, o1, o2, o3))
                .containsExactly(1, 2, 3);

        // Children are worked through the parent only, and the task board lists the batch once
        long child = jdbc.queryForObject("select min(id) from tasks where parent_task_id = ?", Long.class, parent);
        confirm(child, "P-" + n, eanA, null, 1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        JsonNode board = body(call(get("/api/v1/tasks").param("warehouseId", String.valueOf(wh)).param("type", "PICK"), null));
        assertThat(board.get("totalElements").asInt()).isEqualTo(2);

        // 7 picked: order 1 gets its 5, order 2 two of its 3
        confirm(parent, "P-" + n, eanA, null, 7).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        assertThat(orderStatus(o1)).isEqualTo("PICKED");
        assertThat(picked(o2, a)).isEqualByComparingTo("2");
        // Only 3 more found: order 2 is completed first, order 3 gets 2 and is short 2 (no stock left anywhere)
        JsonNode sh = body(call(post("/api/v1/tasks/" + parent + "/short"), Map.of("pickedQty", 3)).andExpect(status().isOk()));
        assertThat(sh.get("missingQty").decimalValue()).isEqualByComparingTo("2");
        assertThat(sh.get("shortQty").decimalValue()).isEqualByComparingTo("2");
        assertThat(picked(o2, a)).isEqualByComparingTo("3");
        assertThat(picked(o3, a)).isEqualByComparingTo("2");
        assertThat(orderStatus(o3)).isEqualTo("PICKED");
        assertThat(jdbc.queryForObject("select status from tasks where id = ?", String.class, parent)).isEqualTo("DONE");
        long taskB = jdbc.queryForObject("select id from tasks where ref_type = 'OUTBOUND_ORDER' and ref_id = ? and product_id = ?",
                Long.class, o2, b);
        confirm(taskB, "S-" + n, eanB, null, 2).andExpect(status().isOk());
        assertThat(orderStatus(o2)).isEqualTo("PICKED");

        JsonNode wall = body(call(get("/api/v1/waves/" + wave + "/sort"), null).andExpect(status().isOk()));
        assertThat(wall.get("toSort").decimalValue()).isEqualByComparingTo("12");

        // Packing waits for sorting
        long box = body(call(post("/api/v1/outbound-orders/" + o1 + "/packages"), null).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/packages/" + box + "/scan"), Map.of("barcode", eanA, "qty", 1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Chia hàng")));

        // 6 of A: slot 1 takes its 5, slot 2 the rest
        JsonNode s1 = body(call(post("/api/v1/waves/" + wave + "/sort"), Map.of("barcode", eanA, "qty", 6)).andExpect(status().isOk()));
        assertThat(s1.get("placements")).hasSize(2);
        assertThat(s1.get("placements").get(0).get("slot").asInt()).isEqualTo(1);
        assertThat(s1.get("placements").get(0).get("qty").decimalValue()).isEqualByComparingTo("5");
        assertThat(s1.get("placements").get(0).get("orderSorted").asBoolean()).isTrue();
        assertThat(s1.get("placements").get(1).get("slot").asInt()).isEqualTo(2);
        call(post("/api/v1/waves/" + wave + "/sort"), Map.of("barcode", eanA, "qty", 10)).andExpect(status().isConflict());
        call(post("/api/v1/waves/" + wave + "/sort"), Map.of("barcode", eanA, "qty", 4)).andExpect(status().isOk());
        JsonNode s3 = body(call(post("/api/v1/waves/" + wave + "/sort"), Map.of("barcode", eanB, "qty", 2)).andExpect(status().isOk()));
        assertThat(s3.get("waveLeft").decimalValue()).isEqualByComparingTo("0");
        assertThat(body(call(get("/api/v1/waves/" + wave + "/sort"), null)).get("slots").findValues("complete"))
                .allMatch(JsonNode::asBoolean);

        call(post("/api/v1/packages/" + box + "/scan"), Map.of("barcode", eanA, "qty", 5)).andExpect(status().isOk());

        // Taking goods back out of a slot: what is packed cannot leave; the rest waits to be sorted again
        String slot = "/api/v1/waves/" + wave + "/sort/";
        call(post(slot + o1 + "/remove"), Map.of("barcode", eanA, "qty", 1)).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(post(slot + o3 + "/remove"), Map.of("barcode", eanA, "qty", 3)).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        JsonNode out = body(call(post(slot + o3 + "/remove"), Map.of("barcode", eanA, "qty", 1)).andExpect(status().isOk()));
        assertThat(out.get("placements").get(0).get("qty").decimalValue()).isEqualByComparingTo("-1");
        assertThat(out.get("placements").get(0).get("orderSorted").asBoolean()).isFalse();
        assertThat(out.get("waveLeft").decimalValue()).isEqualByComparingTo("1");
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'SORT_REMOVE' and entity_id = ?", Long.class, o3))
                .isEqualTo(1);
        JsonNode again = body(call(post("/api/v1/waves/" + wave + "/sort"), Map.of("barcode", eanA)).andExpect(status().isOk()));
        assertThat(again.get("placements").get(0).get("slot").asInt()).isEqualTo(3);
        byte[] pickList = call(get("/api/v1/waves/" + wave + "/pick-list"), null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new PdfTextExtractor(new PdfReader(pickList)).getTextFromPage(1)).contains("× 3");
    }

    /**
     * Two clients' identical items with one barcode in one batch wave (design doc 8.32): picking reads the code as the
     * task's product; sorting as the product still waiting, and asks whose item it is while both wait.
     */
    @Test
    void batchWaveOfTwoOwnersSortsASharedBarcode() throws Exception {
        long other = jdbc.queryForObject("insert into owners (code, name) values (?, ?) returning id", Long.class, "SO" + n, "Chủ hàng " + n);
        try {
            String ean = ean13("8930103" + String.format("%05d", Math.abs(n.hashCode()) % 100000));
            long a = product("SA", false, false, ean);
            long b = jdbc.queryForObject("""
                    insert into products (owner_id, sku, name, base_uom_id, barcode) values (?, ?, ?, ?, ?) returning id""",
                    Long.class, other, "SA-" + n, "Hàng " + n, ea, ean);
            stock(pickBin, a, null, 5);
            stock(storageBin, b, null, 5);
            long o1 = allocated(Map.of(a, 3));
            long o2 = allocated(Map.of(b, 2));
            assertThat(jdbc.queryForObject("select owner_id from outbound_orders where id = ?", Long.class, o2)).isEqualTo(other);
            long wave = batchWave(o1, o2);
            call(post("/api/v1/waves/" + wave + "/release"), null).andExpect(status().isOk());
            for (Object[] t : jdbc.query("select id, product_id from tasks where task_type = 'PICK' and ref_type = 'OUTBOUND_ORDER' and ref_id in (?, ?)",
                    (rs, i) -> new Object[] {rs.getLong(1), rs.getLong(2)}, o1, o2)) {
                boolean mine = ((Long) t[1]) == a;
                confirm((Long) t[0], mine ? "P-" + n : "S-" + n, ean, null, mine ? 3 : 2).andExpect(status().isOk());
            }
            assertThat(orderStatus(o1)).isEqualTo("PICKED");
            assertThat(orderStatus(o2)).isEqualTo("PICKED");

            // Both clients' goods wait: the sorter must say whose item it is
            String sort = "/api/v1/waves/" + wave + "/sort";
            call(post(sort), Map.of("barcode", ean, "qty", 1)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("BARCODE_AMBIGUOUS"));
            JsonNode wall = body(call(get(sort), null));
            assertThat(wall.get("slots").findValuesAsText("ownerCode")).contains("SO" + n);
            JsonNode s1 = body(call(post(sort + "?ownerId=" + other), Map.of("barcode", ean, "qty", 2)).andExpect(status().isOk()));
            assertThat(s1.at("/placements/0/orderId").asLong()).isEqualTo(o2);
            // Only the first client's goods wait now: no question asked
            JsonNode s2 = body(call(post(sort), Map.of("barcode", ean, "qty", 3)).andExpect(status().isOk()));
            assertThat(s2.at("/placements/0/orderId").asLong()).isEqualTo(o1);
            // Taking an item out of a slot reads the code as that order's client
            call(post(sort + "/" + o2 + "/remove"), Map.of("barcode", ean, "qty", 1)).andExpect(status().isOk());
        } finally {
            jdbc.update("update owners set is_active = false where id = ?", other);
        }
    }

    @Test
    void clusterWaveIsPickedOnOneCartIntoOrderSlots() throws Exception {
        String eanA = ean13("8930103" + String.format("%05d", Math.abs(n.hashCode()) % 100000));
        String eanB = ean13("8930104" + String.format("%05d", Math.abs(n.hashCode()) % 100000));
        long a = product("CA", false, false, eanA);
        long b = product("CB", false, false, eanB);
        stock(pickBin, a, null, 12);
        stock(storageBin, b, null, 10);
        long o1 = allocated(Map.of(a, 5));
        long o2 = allocated(Map.of(a, 3, b, 2));
        long o3 = allocated(Map.of(a, 4));

        // The cart has as many slots as the setting says
        jdbc.update("insert into settings (setting_key, warehouse_id, value) values ('wave.clusterMaxOrders', ?, '2'::jsonb)", wh);
        call(post("/api/v1/waves"), Map.of("warehouseId", wh, "orderIds", List.of(o1, o2, o3), "pickMethod", "CLUSTER"))
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        jdbc.update("delete from settings where setting_key = 'wave.clusterMaxOrders' and warehouse_id = ?", wh);
        long wave = body(call(post("/api/v1/waves"), Map.of("warehouseId", wh, "orderIds", List.of(o1, o2, o3), "pickMethod", "CLUSTER"))
                .andExpect(status().isCreated())).get("id").asLong();
        JsonNode rel = body(call(post("/api/v1/waves/" + wave + "/release"), null).andExpect(status().isOk()));
        assertThat(rel.get("tasksCreated").asInt()).isEqualTo(2);
        long parent = jdbc.queryForObject("select id from tasks where ref_type = 'WAVE' and ref_id = ?", Long.class, wave);
        long taskB = jdbc.queryForObject("select id from tasks where ref_type = 'OUTBOUND_ORDER' and ref_id = ? and product_id = ?",
                Long.class, o2, b);

        // ---- one cart, one picker: taking the first pick takes the whole wave
        JsonNode first = body(call(post("/api/v1/tasks/next").param("warehouseId", String.valueOf(wh)).param("taskType", "PICK"), null)
                .andExpect(status().isOk()));
        assertThat(first.get("id").asLong()).isEqualTo(parent);
        assertThat(jdbc.queryForObject("select assigned_to from tasks where id = ?", Long.class, taskB)).isEqualTo(data.adminId());
        JsonNode puts = first.get("cartPuts");
        assertThat(puts.findValues("slot")).extracting(JsonNode::asInt).containsExactly(1, 2, 3);
        assertThat(puts.findValues("qty")).extracting(JsonNode::decimalValue).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("5"), new BigDecimal("3"), new BigDecimal("4"));
        // A manager moves the cart to someone else, then back
        long other = jdbc.queryForObject("""
                insert into users (username, password_hash, full_name) values (?, 'x', 'Người soạn khác') returning id""", Long.class,
                "picker-" + n.toLowerCase());
        long v = body(call(get("/api/v1/tasks/" + parent), null)).get("version").asLong();
        call(post("/api/v1/tasks/" + parent + "/assign"), Map.of("userId", other, "version", v)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select assigned_to from tasks where id = ?", Long.class, taskB)).isEqualTo(other);
        // Nobody else is handed a task of that cart
        call(post("/api/v1/tasks/next").param("warehouseId", String.valueOf(wh)).param("taskType", "PICK"), null)
                .andExpect(status().isNoContent());
        v = body(call(get("/api/v1/tasks/" + parent), null)).get("version").asLong();
        call(post("/api/v1/tasks/" + parent + "/assign"), Map.of("userId", data.adminId(), "version", v)).andExpect(status().isOk());

        // ---- picking puts straight into the slots: no sort station
        confirm(parent, "P-" + n, eanA, null, 12).andExpect(status().isOk());
        JsonNode done = body(call(get("/api/v1/tasks/" + parent), null));
        assertThat(done.get("cartPuts").findValues("doneQty")).extracting(JsonNode::decimalValue).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("5"), new BigDecimal("3"), new BigDecimal("4"));
        JsonNode next = body(call(post("/api/v1/tasks/next").param("warehouseId", String.valueOf(wh)).param("taskType", "PICK"), null)
                .andExpect(status().isOk()));
        assertThat(next.get("id").asLong()).isEqualTo(taskB);
        assertThat(next.get("cartPuts").get(0).get("slot").asInt()).isEqualTo(2);
        confirm(taskB, "S-" + n, eanB, null, 2).andExpect(status().isOk());
        assertThat(orderStatus(o2)).isEqualTo("PICKED");
        call(get("/api/v1/waves/" + wave + "/sort"), null).andExpect(status().isOk());
        call(post("/api/v1/waves/" + wave + "/sort"), Map.of("barcode", eanA)).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        long box = body(call(post("/api/v1/outbound-orders/" + o1 + "/packages"), null).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/packages/" + box + "/scan"), Map.of("barcode", eanA, "qty", 5)).andExpect(status().isOk());

        // ---- documents: tote labels per slot, the pick list says which slot gets how much
        String no1 = jdbc.queryForObject("select order_no from outbound_orders where id = ?", String.class, o1);
        byte[] labels = call(get("/api/v1/waves/" + wave + "/cart-labels"), null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new PdfReader(labels).getNumberOfPages()).isEqualTo(3);
        assertThat(new PdfTextExtractor(new PdfReader(labels)).getTextFromPage(1)).contains("1", no1);
        byte[] list = call(get("/api/v1/waves/" + wave + "/pick-list"), null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new PdfTextExtractor(new PdfReader(list)).getTextFromPage(1)).contains("#1 ×5", "#3 ×4");
    }

    @Test
    void cancellingAnOrderShrinksTheBatchAndCancellingTheBatchSplitsIt() throws Exception {
        String ean = ean13("8930103" + String.format("%05d", Math.abs(n.hashCode()) % 100000));
        long a = product("BC", false, false, ean);
        stock(pickBin, a, null, 20);
        long o1 = allocated(Map.of(a, 4));
        long o2 = allocated(Map.of(a, 6));
        long wave = batchWave(o1, o2);
        call(post("/api/v1/waves/" + wave + "/release"), null).andExpect(status().isOk());
        long parent = jdbc.queryForObject("select id from tasks where ref_type = 'WAVE' and ref_id = ?", Long.class, wave);

        call(post("/api/v1/outbound-orders/" + o1 + "/cancel"), null).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select qty from tasks where id = ?", BigDecimal.class, parent)).isEqualByComparingTo("6");

        call(post("/api/v1/tasks/" + parent + "/cancel"), null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        long child = jdbc.queryForObject("select id from tasks where ref_type = 'OUTBOUND_ORDER' and ref_id = ? and status = 'PENDING'",
                Long.class, o2);
        assertThat(jdbc.queryForObject("select parent_task_id from tasks where id = ?", Long.class, child)).isNull();
        confirm(child, "P-" + n, ean, null, 6).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"));
        assertThat(orderStatus(o2)).isEqualTo("PICKED");
    }

    long allocated(Map<Long, Integer> lines) throws Exception {
        Map<String, Object> o = new HashMap<>();
        o.put("warehouseId", wh);
        o.put("shipToName", "Nguyễn Văn An");
        o.put("shipToAddress", "12 Lê Lợi, Quận 1, TP. Hồ Chí Minh");
        List<Map<String, Object>> ls = new ArrayList<>();
        new java.util.TreeMap<>(lines).forEach((p, q) -> ls.add(Map.of("productId", p, "uomId", ea, "orderedQty", q)));
        o.put("lines", ls);
        long id = body(call(post("/api/v1/outbound-orders"), o).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/outbound-orders/" + id + "/confirm"), null).andExpect(status().isOk());
        call(post("/api/v1/outbound-orders/" + id + "/allocate"), Map.of("allowPartial", false)).andExpect(status().isOk());
        return id;
    }

    long batchWave(Long... orders) throws Exception {
        return body(call(post("/api/v1/waves"), Map.of("warehouseId", wh, "orderIds", List.of(orders), "pickMethod", "BATCH"))
                .andExpect(status().isCreated())).get("id").asLong();
    }

    BigDecimal picked(long order, long product) {
        return jdbc.queryForObject("select picked_qty from outbound_order_lines where outbound_order_id = ? and product_id = ?",
                BigDecimal.class, order, product);
    }

    long taskFor(JsonNode release, long lotId) throws Exception {
        for (JsonNode id : release.get("taskIds")) {
            if (body(call(get("/api/v1/tasks/" + id.asLong()), null)).get("lotId").asLong() == lotId) {
                return id.asLong();
            }
        }
        throw new AssertionError("no task for lot " + lotId);
    }

    long confirmedOrder(long productId, int qty) throws Exception {
        Map<String, Object> o = new HashMap<>();
        o.put("warehouseId", wh);
        o.put("shipToName", "Nguyễn Văn An");
        o.put("shipToPhone", "0901234567");
        o.put("shipToAddress", "12 Lê Lợi, Quận 1, TP. Hồ Chí Minh");
        o.put("lines", List.of(Map.of("productId", productId, "uomId", ea, "orderedQty", qty)));
        long id = body(call(post("/api/v1/outbound-orders"), o).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/outbound-orders/" + id + "/confirm"), null).andExpect(status().isOk());
        return id;
    }

    String orderStatus(long id) {
        return jdbc.queryForObject("select status from outbound_orders where id = ?", String.class, id);
    }

    BigDecimal onHand(long location, long product, Long lot) {
        return sum("qty_on_hand", location, product, lot);
    }

    BigDecimal reserved(long location, long product, Long lot) {
        return sum("qty_reserved", location, product, lot);
    }

    BigDecimal sum(String col, long location, long product, Long lot) {
        return jdbc.queryForObject("select coalesce(sum(" + col + "), 0) from inventory_balances where location_id = ? and product_id = ? "
                + "and lot_id is not distinct from ? and status = 'AVAILABLE'", BigDecimal.class, location, product, lot);
    }

    void stock(long location, long product, Long lot, int qty) {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, lot_id, status, qty_on_hand) values (?, ?, ?, ?, 'AVAILABLE', ?)",
                wh, location, product, lot, qty);
    }

    long lot(long productId, String lotNo, int daysToExpiry) {
        return jdbc.queryForObject("insert into lots (product_id, lot_no, expiry_date) values (?, ?, current_date + ?) returning id",
                Long.class, productId, lotNo, daysToExpiry);
    }

    long zone(String type, String prefix) {
        return jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, ?) returning id",
                Long.class, wh, prefix + n, type);
    }

    long location(long zoneId, String code, Integer seq) {
        return jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code, pick_sequence) values (?, ?, ?, ?) returning id",
                Long.class, wh, zoneId, code, seq);
    }

    long product(String sku, boolean trackLot, boolean trackExpiry, String barcode) {
        return jdbc.queryForObject("""
                insert into products (owner_id, sku, name, base_uom_id, track_lot, track_expiry, barcode)
                values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?, ?, ?) returning id""", Long.class, sku + "-" + n, "Hàng " + sku, ea, trackLot, trackExpiry, barcode);
    }

    String barcode(long productId) {
        String b = jdbc.queryForObject("select barcode from products where id = ?", String.class, productId);
        return b != null ? b : data.sku(productId);
    }

    static String ean13(String first12) {
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            sum += (first12.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        return first12 + (10 - sum % 10) % 10;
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

    @SuppressWarnings("unused")
    private static List<Long> ids(JsonNode arr) {
        List<Long> out = new ArrayList<>();
        arr.forEach(x -> out.add(x.asLong()));
        return out;
    }
}

package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/** Customer returns: request against a shipped order, receiving into quarantine, inspection and disposition. */
@IntegrationTest
class ReturnApiTest {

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
    long dock2;
    long storageBin;
    long milk;
    long soap;
    long l1;
    long l2;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        ea = data.uom();
        long rcv = zone("RECEIVING", "RCV");
        dock = location(rcv, "RT-" + n);
        dock2 = location(rcv, "RT2-" + n);
        storageBin = location(zone("STORAGE", "STO"), "S-" + n);
        milk = product("MILK", true);
        soap = product("SOAP", false);
        l1 = lot(milk, "L1-" + n);
        l2 = lot(milk, "L2-" + n);
    }

    @Test
    void returnAgainstShippedOrderIsReceivedInspectedAndDisposed() throws Exception {
        long order = shippedOrder();
        long milkLine = orderLine(order, 1);
        long soapLine = orderLine(order, 2);

        // What can still come back: per lot shipped in the cartons
        JsonNode returnable = body(call(get("/api/v1/return-orders/returnable?outboundOrderId=" + order), null).andExpect(status().isOk()));
        assertThat(returnable).hasSize(3);
        assertThat(find(returnable, "lotId", l1).get("returnableQty").decimalValue()).isEqualByComparingTo("6");

        call(post("/api/v1/return-orders"), request(order, List.of(line(milkLine, milk, l1, 7))))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("RETURN_EXCEEDS_SHIPPED"));
        JsonNode rma = body(call(post("/api/v1/return-orders"), request(order, List.of(line(milkLine, milk, l1, 3), line(soapLine, soap, null, 2))))
                .andExpect(status().isCreated()));
        long id = rma.get("id").asLong();
        assertThat(rma.get("returnNo").asText()).startsWith("TR-");
        assertThat(rma.get("status").asText()).isEqualTo("REQUESTED");
        assertThat(rma.get("orderNo").asText()).isEqualTo("SO-" + n);
        // A second return cannot claim what the first one already claims
        call(post("/api/v1/return-orders"), request(order, List.of(line(milkLine, milk, l1, 4))))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("RETURN_EXCEEDS_SHIPPED"));

        // Receiving: only at a receiving / quarantine location, lot required, one location per return
        receive(id, storageBin, milk, "L1-" + n, 3).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        receive(id, dock, milk, null, 3).andExpect(jsonPath("$.code").value("LOT_REQUIRED"));
        JsonNode r1 = body(receive(id, dock, milk, "l1-" + n, 3).andExpect(status().isOk()));
        assertThat(r1.get("warnings")).isEmpty();
        assertThat(qty(dock, milk, l1, "QUARANTINE")).isEqualByComparingTo("3");
        assertThat(qty(dock, milk, l1, "AVAILABLE")).isEqualByComparingTo("0");
        JsonNode r2 = body(receive(id, dock, soap, null, 3).andExpect(status().isOk()));
        assertThat(r2.get("warnings").toString()).contains("OVER_REQUESTED");
        JsonNode r3 = body(receive(id, dock, milk, "L2-" + n, 1).andExpect(status().isOk()));
        assertThat(r3.get("warnings").toString()).contains("UNPLANNED");
        assertThat(r3.get("line").get("qty").decimalValue()).isEqualByComparingTo("0");
        receive(id, dock, soap, null, 3).andExpect(jsonPath("$.code").value("RETURN_EXCEEDS_SHIPPED"));
        receive(id, dock, product("OTHER", false), null, 1).andExpect(jsonPath("$.code").value("WRONG_PRODUCT"));
        receive(id, dock2, soap, null, 1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(returnStatus(id)).isEqualTo("RECEIVING");

        // A mis-scan is taken back off the books
        long unplanned = r3.get("line").get("id").asLong();
        JsonNode afterReset = body(call(post("/api/v1/return-orders/" + id + "/lines/" + unplanned + "/reset"), null).andExpect(status().isOk()));
        assertThat(afterReset.get("lines")).hasSize(2);
        assertThat(qty(dock, milk, l2, "QUARANTINE")).isEqualByComparingTo("0");

        JsonNode received = body(call(post("/api/v1/return-orders/" + id + "/finish-receiving"), Map.of()).andExpect(status().isOk()));
        assertThat(received.get("status").asText()).isEqualTo("RECEIVED");
        assertThat(received.get("receiveLocationCode").asText()).isEqualTo("RT-" + n);
        long milkRet = lineId(received, milk);
        long soapRet = lineId(received, soap);

        // Inspection: parts must add up to what was received; closing waits for every line
        inspect(id, milkRet, List.of(result(2, "GOOD", "RESTOCK"))).andExpect(status().isConflict());
        inspect(id, milkRet, List.of(result(2, "GOOD", "RESTOCK"), result(1, "DAMAGED", "SCRAP"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        call(post("/api/v1/return-orders/" + id + "/close"), Map.of()).andExpect(status().isConflict());
        inspect(id, soapRet, List.of(result(3, "DAMAGED", "RESTOCK"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INSPECTED"));

        JsonNode closed = body(call(post("/api/v1/return-orders/" + id + "/close"), Map.of()).andExpect(status().isOk()));
        assertThat(closed.get("status").asText()).isEqualTo("CLOSED");
        assertThat(qty(dock, milk, l1, "QUARANTINE")).isEqualByComparingTo("0");
        assertThat(qty(dock, milk, l1, "AVAILABLE")).isEqualByComparingTo("2");
        assertThat(qty(dock, soap, null, "DAMAGED")).isEqualByComparingTo("3");
        assertThat(jdbc.queryForObject("select count(*) from inventory_transactions where ref_type = 'RETURN_ORDER' and ref_id = ? "
                + "and txn_type = 'ADJUST_OUT' and reason_code = 'SCRAP'", Integer.class, id)).isEqualTo(1);
        // Restocked goods get putaway tasks: AVAILABLE milk and DAMAGED soap
        JsonNode restock = find(lineOf(closed, milk).get("results"), "disposition", "RESTOCK");
        assertThat(restock.hasNonNull("taskNo")).isTrue();
        assertThat(restock.get("taskNo").asText()).startsWith("TS-");
        assertThat(jdbc.queryForList("select stock_status from tasks where ref_type = 'RETURN_RESULT' and task_type = 'PUTAWAY' "
                + "and ref_id in (select x.id from return_line_results x join return_order_lines l on l.id = x.return_order_line_id "
                + "where l.return_order_id = ?) order by stock_status", String.class, id)).containsExactly("AVAILABLE", "DAMAGED");

        // The returned quantities now count against the order
        JsonNode left = body(call(get("/api/v1/return-orders/returnable?outboundOrderId=" + order), null));
        assertThat(find(left, "lotId", l1).get("returnableQty").decimalValue()).isEqualByComparingTo("3");
    }

    @Test
    void returnWithoutOrderAcceptsUnplannedGoodsAndCanBeCancelledBeforeReceiving() throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("warehouseId", wh);
        req.put("reason", "Khách đổi ý");
        req.put("lines", List.of(line(null, soap, null, 2)));
        long id = body(call(post("/api/v1/return-orders"), req).andExpect(status().isCreated())).get("id").asLong();
        JsonNode r = body(receive(id, dock, milk, "L2-" + n, 4).andExpect(status().isOk()));
        assertThat(r.get("warnings").toString()).contains("UNPLANNED");
        call(post("/api/v1/return-orders/" + id + "/cancel"), Map.of()).andExpect(status().isConflict());

        long other = body(call(post("/api/v1/return-orders"), req).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/return-orders/" + other + "/cancel"), Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        call(post("/api/v1/return-orders/" + other + "/finish-receiving"), Map.of()).andExpect(status().isConflict());
        JsonNode list = body(call(get("/api/v1/return-orders?warehouseId=" + wh + "&status=CANCELLED"), null).andExpect(status().isOk()));
        assertThat(list.get("content")).hasSize(1);
    }

    // ---------- fixtures

    /** An order shipped directly in SQL: 10 milk in two lots (6 + 4) and 5 soap. */
    long shippedOrder() {
        long o = jdbc.queryForObject("insert into outbound_orders (owner_id, order_no, warehouse_id, status) values ((select id from owners where code = 'DEFAULT'), ?, ?, 'SHIPPED') returning id",
                Long.class, "SO-" + n, wh);
        long a = jdbc.queryForObject("""
                insert into outbound_order_lines (outbound_order_id, line_no, product_id, uom_id, ordered_qty, allocated_qty, picked_qty, shipped_qty)
                values (?, 1, ?, ?, 10, 10, 10, 10) returning id""", Long.class, o, milk, ea);
        long b = jdbc.queryForObject("""
                insert into outbound_order_lines (outbound_order_id, line_no, product_id, uom_id, ordered_qty, allocated_qty, picked_qty, shipped_qty)
                values (?, 2, ?, ?, 5, 5, 5, 5) returning id""", Long.class, o, soap, ea);
        long box = jdbc.queryForObject("insert into packages (package_no, outbound_order_id) values (?, ?) returning id", Long.class, "BOX-" + n, o);
        String item = "insert into package_items (package_id, outbound_order_line_id, product_id, lot_id, qty) values (?, ?, ?, ?, ?)";
        jdbc.update(item, box, a, milk, l1, 6);
        jdbc.update(item, box, a, milk, l2, 4);
        jdbc.update(item, box, b, soap, null, 5);
        return o;
    }

    long orderLine(long order, int lineNo) {
        return jdbc.queryForObject("select id from outbound_order_lines where outbound_order_id = ? and line_no = ?", Long.class, order, lineNo);
    }

    Map<String, Object> request(long order, List<Map<String, Object>> lines) {
        return Map.of("warehouseId", wh, "outboundOrderId", order, "reason", "Hàng lỗi", "lines", lines);
    }

    static Map<String, Object> line(Long orderLine, long product, Long lot, int qty) {
        Map<String, Object> m = new HashMap<>();
        m.put("outboundOrderLineId", orderLine);
        m.put("productId", product);
        m.put("lotId", lot);
        m.put("qty", qty);
        return m;
    }

    static Map<String, Object> result(int qty, String condition, String disposition) {
        return Map.of("qty", qty, "condition", condition, "disposition", disposition);
    }

    ResultActions receive(long id, long location, long product, String lotNo, int qty) throws Exception {
        Map<String, Object> m = new HashMap<>();
        m.put("locationId", location);
        m.put("productId", product);
        m.put("lotNo", lotNo);
        m.put("qty", qty);
        return call(post("/api/v1/return-orders/" + id + "/receive"), m);
    }

    ResultActions inspect(long id, long lineId, List<Map<String, Object>> results) throws Exception {
        return call(post("/api/v1/return-orders/" + id + "/lines/" + lineId + "/inspect"), Map.of("results", results));
    }

    static JsonNode find(JsonNode arr, String field, Object value) {
        for (JsonNode x : arr) {
            if (x.hasNonNull(field) && x.get(field).asText().equals(String.valueOf(value))) {
                return x;
            }
        }
        throw new AssertionError("no element with " + field + " = " + value + " in " + arr);
    }

    static JsonNode lineOf(JsonNode view, long product) {
        return find(view.get("lines"), "productId", product);
    }

    static long lineId(JsonNode view, long product) {
        return lineOf(view, product).get("id").asLong();
    }

    String returnStatus(long id) {
        return jdbc.queryForObject("select status from return_orders where id = ?", String.class, id);
    }

    BigDecimal qty(long location, long product, Long lot, String status) {
        return jdbc.queryForObject("select coalesce(sum(qty_on_hand), 0) from inventory_balances where location_id = ? and product_id = ? "
                + "and lot_id is not distinct from ? and status = ?", BigDecimal.class, location, product, lot, status);
    }

    long lot(long productId, String lotNo) {
        return jdbc.queryForObject("insert into lots (product_id, lot_no, expiry_date) values (?, ?, current_date + 200) returning id",
                Long.class, productId, lotNo);
    }

    long zone(String type, String prefix) {
        return jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, ?) returning id",
                Long.class, wh, prefix + n, type);
    }

    long location(long zoneId, String code) {
        return jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code) values (?, ?, ?) returning id",
                Long.class, wh, zoneId, code);
    }

    long product(String sku, boolean trackLot) {
        return jdbc.queryForObject("insert into products (owner_id, sku, name, base_uom_id, track_lot) values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?) returning id",
                Long.class, sku + "-" + n, "Hàng " + sku, ea, trackLot);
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
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req.header("Accept-Language", "vi"));
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}

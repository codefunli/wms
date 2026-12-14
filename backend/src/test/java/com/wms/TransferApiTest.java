package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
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

/** Warehouse transfer (INV-04): outbound at the source, in transit, inbound with the shipped lots at the destination. */
@IntegrationTest
class TransferApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    TestData data;
    String admin;
    String n;
    long src;
    long dst;
    long ea;
    long storage;
    long dock;
    String ean;
    long milk;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        src = data.warehouse();
        dst = data.warehouse();
        ea = data.uom();
        storage = location(src, zone(src, "STORAGE", "STO"), "S-" + n);
        String packCode = "PACK-" + n;
        location(src, zone(src, "STAGING", "PAK"), packCode);
        jdbc.update("insert into settings (setting_key, warehouse_id, value) values ('outbound.packingLocationCode', ?, to_jsonb(?::text))",
                src, packCode);
        dock = location(dst, zone(dst, "RECEIVING", "RCV"), "RCV-" + n);
        ean = OutboundFlowApiTest.ean13("8931177" + String.format("%05d", Math.abs(n.hashCode()) % 100000));
        milk = jdbc.queryForObject("""
                insert into products (owner_id, sku, name, base_uom_id, track_lot, track_expiry, barcode)
                values ((select id from owners where code = 'DEFAULT'), ?, 'Sữa chuyển kho', ?, true, true, ?) returning id""", Long.class, "TRF-" + n, ea, ean);
    }

    @Test
    void shipsLotsInTransitAndClosesWithTransitLoss() throws Exception {
        long l1 = lot("A-" + n, 200);
        long l2 = lot("B-" + n, 300);
        stock(l1, 30);
        stock(l2, 100);

        // Validation: same warehouse, the same product twice
        call(post("/api/v1/transfers"), request(src, src, line(milk, 5))).andExpect(status().isBadRequest());
        call(post("/api/v1/transfers"), request(src, dst, line(milk, 5), line(milk, 6)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));

        long id = body(call(post("/api/v1/transfers"), request(src, dst, line(milk, 120))).andExpect(status().isCreated())).get("id").asLong();
        JsonNode t = body(call(post("/api/v1/transfers/" + id + "/confirm"), null).andExpect(status().isOk()));
        assertThat(t.get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(t.get("allowedActions")).hasSize(1);
        long order = t.get("outboundOrderId").asLong();
        assertThat(jdbc.queryForObject("select order_type || ':' || status || ':' || external_ref from outbound_orders where id = ?",
                String.class, order)).isEqualTo("TRANSFER:CONFIRMED:" + t.get("transferNo").asText());

        ship(order);
        t = body(call(get("/api/v1/transfers/" + id), null));
        assertThat(t.get("status").asText()).isEqualTo("IN_TRANSIT");
        assertThat(t.get("shippedAt").isNull()).isFalse();
        JsonNode ln = t.get("lines").get(0);
        assertThat(ln.get("shippedQty").decimalValue()).isEqualByComparingTo("120");
        assertThat(ln.get("inTransitQty").decimalValue()).isEqualByComparingTo("120");
        assertThat(onHand(src)).isEqualByComparingTo("10");
        // Cancelling is no longer possible once the goods left
        call(post("/api/v1/transfers/" + id + "/cancel"), null).andExpect(status().isConflict());

        // The destination expects exactly the shipped lots with their expiry
        long in = t.get("inboundOrderId").asLong();
        List<Map<String, Object>> expected = jdbc.queryForList(
                "select lot_no, expected_qty, expiry_date from inbound_order_lines where inbound_order_id = ? order by lot_no", in);
        assertThat(expected).hasSize(2);
        assertThat(jdbc.queryForObject("select order_type || ':' || status || ':' || warehouse_id from inbound_orders where id = ?",
                String.class, in)).isEqualTo("TRANSFER:CONFIRMED:" + dst);
        BigDecimal total = expected.stream().map(r -> (BigDecimal) r.get("expected_qty")).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(total).isEqualByComparingTo("120");
        call(post("/api/v1/inbound-orders/" + in + "/cancel"), null).andExpect(status().isConflict());

        // Receive everything but 2 units of the first lot, then close: those 2 are the transit loss
        long receipt = body(call(post("/api/v1/inbound-orders/" + in + "/receipts"), Map.of("dockLocationId", dock))
                .andExpect(status().isCreated())).get("id").asLong();
        for (int i = 0; i < expected.size(); i++) {
            int qty = ((BigDecimal) expected.get(i).get("expected_qty")).intValue() - (i == 0 ? 2 : 0);
            call(post("/api/v1/receipts/" + receipt + "/scan"), Map.of("barcode", ean, "qty", qty,
                    "lotNo", expected.get(i).get("lot_no"))).andExpect(status().isOk());
        }
        call(post("/api/v1/receipts/" + receipt + "/complete"), null).andExpect(status().isOk());
        t = body(call(get("/api/v1/transfers/" + id), null));
        assertThat(t.get("status").asText()).isEqualTo("IN_TRANSIT");
        assertThat(t.get("lines").get(0).get("inTransitQty").decimalValue()).isEqualByComparingTo("2");

        call(post("/api/v1/inbound-orders/" + in + "/close"), null).andExpect(status().isOk());
        t = body(call(get("/api/v1/transfers/" + id), null));
        assertThat(t.get("status").asText()).isEqualTo("COMPLETED");
        ln = t.get("lines").get(0);
        assertThat(ln.get("receivedQty").decimalValue()).isEqualByComparingTo("118");
        assertThat(ln.get("inTransitQty").decimalValue()).isEqualByComparingTo("0");
        assertThat(ln.get("lostQty").decimalValue()).isEqualByComparingTo("2");
        assertThat(jdbc.queryForObject("select coalesce(sum(qty_on_hand), 0) from inventory_balances where location_id = ?",
                BigDecimal.class, dock)).isEqualByComparingTo("118");

        // Listed from either side
        assertThat(body(call(get("/api/v1/transfers?warehouseId=" + dst), null)).get("content").get(0).get("id").asLong()).isEqualTo(id);
        assertThat(body(call(get("/api/v1/transfers?warehouseId=" + src), null)).get("content").get(0).get("id").asLong()).isEqualTo(id);
    }

    @Test
    void singleLotIsDefaultedOnReceiptAndFullReceiptCompletes() throws Exception {
        long l1 = lot("C-" + n, 250);
        stock(l1, 50);
        long id = body(call(post("/api/v1/transfers"), request(src, dst, line(milk, 20)))).get("id").asLong();
        long order = body(call(post("/api/v1/transfers/" + id + "/confirm"), null)).get("outboundOrderId").asLong();
        ship(order);
        long in = body(call(get("/api/v1/transfers/" + id), null)).get("inboundOrderId").asLong();
        long receipt = body(call(post("/api/v1/inbound-orders/" + in + "/receipts"), Map.of("dockLocationId", dock))).get("id").asLong();
        // No lot scanned: the only lot announced on the order is used
        call(post("/api/v1/receipts/" + receipt + "/scan"), Map.of("barcode", ean, "qty", 20)).andExpect(status().isOk());
        call(post("/api/v1/receipts/" + receipt + "/complete"), null).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select lot_id from inventory_balances where location_id = ?", Long.class, dock)).isEqualTo(l1);
        JsonNode t = body(call(get("/api/v1/transfers/" + id), null));
        assertThat(t.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(t.get("receivedAt").isNull()).isFalse();
    }

    @Test
    void cancelReleasesTheSourceAndOutboundCancelFollows() throws Exception {
        long l1 = lot("D-" + n, 250);
        stock(l1, 50);
        long id = body(call(post("/api/v1/transfers"), request(src, dst, line(milk, 20)))).get("id").asLong();
        long order = body(call(post("/api/v1/transfers/" + id + "/confirm"), null)).get("outboundOrderId").asLong();
        call(post("/api/v1/outbound-orders/" + order + "/allocate"), Map.of("allowPartial", false)).andExpect(status().isOk());
        assertThat(reserved()).isEqualByComparingTo("20");
        JsonNode t = body(call(post("/api/v1/transfers/" + id + "/cancel"), null).andExpect(status().isOk()));
        assertThat(t.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(t.get("outboundStatus").asText()).isEqualTo("CANCELLED");
        assertThat(reserved()).isEqualByComparingTo("0");

        // Cancelling the outbound order from the outbound screen cancels the transfer too
        long id2 = body(call(post("/api/v1/transfers"), request(src, dst, line(milk, 5)))).get("id").asLong();
        long order2 = body(call(post("/api/v1/transfers/" + id2 + "/confirm"), null)).get("outboundOrderId").asLong();
        call(post("/api/v1/outbound-orders/" + order2 + "/cancel"), null).andExpect(status().isOk());
        assertThat(body(call(get("/api/v1/transfers/" + id2), null)).get("status").asText()).isEqualTo("CANCELLED");

        // Drafts are edited and deleted; confirmed ones are not
        long id3 = body(call(post("/api/v1/transfers"), request(src, dst, line(milk, 5)))).get("id").asLong();
        call(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/transfers/" + id3), null)
                .andExpect(status().isNoContent());
    }

    // ---- helpers

    /** Allocates, picks every task, packs everything in one box and ships it. */
    void ship(long order) throws Exception {
        call(post("/api/v1/outbound-orders/" + order + "/allocate"), Map.of("allowPartial", false)).andExpect(status().isOk());
        JsonNode rel = body(call(post("/api/v1/outbound-orders/" + order + "/release"), null).andExpect(status().isOk()));
        int total = 0;
        for (JsonNode taskId : rel.get("taskIds")) {
            Map<String, Object> task = jdbc.queryForMap("""
                    select l.code, t.lot_id, t.qty, t.version from tasks t join locations l on l.id = t.from_location_id where t.id = ?""",
                    taskId.asLong());
            String lotNo = jdbc.queryForObject("select lot_no from lots where id = ?", String.class, task.get("lot_id"));
            int qty = ((BigDecimal) task.get("qty")).intValue();
            total += qty;
            call(post("/api/v1/tasks/" + taskId.asLong() + "/confirm"), Map.of("version", task.get("version"),
                    "scannedLocation", task.get("code"), "scannedBarcode", ean, "lotNo", lotNo, "qty", qty))
                    .andExpect(status().isOk());
        }
        long box = body(call(post("/api/v1/outbound-orders/" + order + "/packages"), null).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/packages/" + box + "/scan"), Map.of("barcode", ean, "qty", total)).andExpect(status().isOk());
        String boxNo = body(call(post("/api/v1/packages/" + box + "/close"), null).andExpect(status().isOk())).get("packageNo").asText();
        long shipment = body(call(post("/api/v1/shipments"), Map.of("warehouseId", src))).get("id").asLong();
        call(post("/api/v1/shipments/" + shipment + "/packages"), Map.of("packageNos", List.of(boxNo))).andExpect(status().isOk());
        call(post("/api/v1/shipments/" + shipment + "/ship"), null).andExpect(status().isOk());
    }

    Map<String, Object> request(long from, long to, Map<?, ?>... lines) {
        Map<String, Object> r = new HashMap<>();
        r.put("fromWarehouseId", from);
        r.put("toWarehouseId", to);
        r.put("note", "Điều chuyển " + n);
        r.put("lines", List.of(lines));
        return r;
    }

    Map<String, Object> line(long product, int qty) {
        return Map.of("productId", product, "uomId", ea, "qty", qty);
    }

    BigDecimal onHand(long warehouse) {
        return jdbc.queryForObject("select coalesce(sum(qty_on_hand), 0) from inventory_balances where warehouse_id = ? and product_id = ?",
                BigDecimal.class, warehouse, milk);
    }

    BigDecimal reserved() {
        return jdbc.queryForObject("select coalesce(sum(qty_reserved), 0) from inventory_balances where warehouse_id = ? and product_id = ?",
                BigDecimal.class, src, milk);
    }

    void stock(long lot, int qty) {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, lot_id, status, qty_on_hand) values (?, ?, ?, ?, 'AVAILABLE', ?)",
                src, storage, milk, lot, qty);
    }

    long lot(String lotNo, int daysToExpiry) {
        return jdbc.queryForObject("insert into lots (product_id, lot_no, expiry_date) values (?, ?, current_date + ?) returning id",
                Long.class, milk, lotNo, daysToExpiry);
    }

    long zone(long wh, String type, String prefix) {
        return jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, ?) returning id",
                Long.class, wh, prefix + n, type);
    }

    long location(long wh, long zoneId, String code) {
        return jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code) values (?, ?, ?) returning id",
                Long.class, wh, zoneId, code);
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
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }
}

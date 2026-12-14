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
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Several owners (clients) in one warehouse (design doc 8.32): SKUs, barcodes and partner codes are unique per owner,
 * a document holds one owner's goods, scans pick the right owner's product, settings and API clients are per owner.
 */
@IntegrationTest
class OwnerApiTest {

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
    final List<Long> created = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase().replace("_", "");
        wh = data.warehouse();
        ea = data.uom();
        long rz = jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, 'RECEIVING') returning id",
                Long.class, wh, "R" + n);
        dock = data.location(wh, rz, "DOCK-" + n);
    }

    /** Other tests leave ownerId out, which needs a single active owner: the owners made here are deactivated. */
    @AfterEach
    void tearDown() {
        created.forEach(id -> jdbc.update("update owners set is_active = false where id = ?", id));
    }

    @Test
    void ownersKeepTheirOwnCodesAndDocumentsStayWithinOneOwner() throws Exception {
        long a = owner("A" + n);
        long b = owner("B" + n);
        // Code is uppercased, unique and fixed
        call(post("/api/v1/owners"), Map.of("code", "a" + n, "name", "Trùng")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));
        JsonNode oa = body(call(get("/api/v1/owners/" + a), null));
        call(put("/api/v1/owners/" + a), Map.of("code", "X" + n, "name", "Đổi", "version", oa.get("version").asLong()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));

        // The same SKU and barcode for two owners; twice for one owner is refused
        String sku = "SKU-" + n;
        String ean = "893" + String.format("%010d", Math.abs(n.hashCode()) % 1_000_000_000L);
        long pa = product(a, sku, ean).get("id").asLong();
        long pb = product(b, sku, ean).get("id").asLong();
        assertThat(pa).isNotEqualTo(pb);
        call(post("/api/v1/products"), productBody(a, sku, null)).andExpect(status().isConflict());
        call(post("/api/v1/products"), productBody(a, sku + "-2", ean)).andExpect(status().isConflict());
        // With several owners, a product must name its owner; the owner never changes afterwards
        call(post("/api/v1/products"), productBody(null, sku + "-3", null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(put("/api/v1/products/" + pa), productBody(b, sku, ean)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        // Product list by owner
        JsonNode listA = body(call(get("/api/v1/products?q=" + sku + "&ownerId=" + a), null));
        assertThat(listA.get("totalElements").asInt()).isEqualTo(1);
        assertThat(listA.get("content").get(0).get("ownerId").asLong()).isEqualTo(a);

        // Partners: a supplier code per owner, carriers shared
        long supA = partner(a, "NCC" + n, "SUPPLIER");
        long supB = partner(b, "NCC" + n, "SUPPLIER");
        assertThat(supA).isNotEqualTo(supB);
        call(post("/api/v1/partners"), Map.of("ownerId", a, "code", "NCC" + n, "name", "Trùng", "type", "SUPPLIER"))
                .andExpect(status().isConflict());
        long carrier = partner(null, "VC" + n, "CARRIER");
        assertThat(jdbc.queryForObject("select owner_id from partners where id = ?", Long.class, carrier)).isNull();
        JsonNode partnersA = body(call(get("/api/v1/partners?q=" + n + "&ownerId=" + a), null));
        List<Long> ids = new ArrayList<>();
        partnersA.get("content").forEach(p -> ids.add(p.get("id").asLong()));
        assertThat(ids).contains(supA, carrier).doesNotContain(supB);

        // A document takes its owner from the products; goods of two owners or another owner's supplier are refused
        JsonNode order = body(call(post("/api/v1/inbound-orders"), inbound(null, supA, pa)).andExpect(status().isCreated()));
        assertThat(order.get("ownerId").asLong()).isEqualTo(a);
        assertThat(order.get("ownerCode").asText()).isEqualTo("A" + n);
        call(post("/api/v1/inbound-orders"), inbound(null, null, pa, pb)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(post("/api/v1/inbound-orders"), inbound(b, null, pa)).andExpect(status().isConflict());
        call(post("/api/v1/inbound-orders"), inbound(null, supB, pa)).andExpect(status().isConflict());
        JsonNode list = body(call(get("/api/v1/inbound-orders?warehouseId=" + wh + "&ownerId=" + b), null));
        assertThat(list.get("totalElements").asInt()).isZero();

        // Receiving scans the shared barcode as the order owner's product
        long orderId = order.get("id").asLong();
        call(post("/api/v1/inbound-orders/" + orderId + "/confirm"), Map.of("version", order.get("version").asLong()))
                .andExpect(status().isOk());
        long receipt = body(call(post("/api/v1/inbound-orders/" + orderId + "/receipts"), Map.of("dockLocationId", dock))
                .andExpect(status().isCreated())).get("id").asLong();
        JsonNode scan = body(call(post("/api/v1/receipts/" + receipt + "/scan"), Map.of("barcode", ean, "qty", 3))
                .andExpect(status().isOk()));
        assertThat(scan.get("receiptLine").get("productId").asLong()).isEqualTo(pa);

        // A lookup without context cannot tell the owners apart; with the owner it can
        call(get("/api/v1/barcodes/resolve?code=" + ean), null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BARCODE_AMBIGUOUS"));
        JsonNode r = body(call(get("/api/v1/barcodes/resolve?code=" + ean + "&ownerId=" + b), null).andExpect(status().isOk()));
        assertThat(r.get("productId").asLong()).isEqualTo(pb);
        assertThat(r.get("ownerCode").asText()).isEqualTo("B" + n);

        // An owner in use cannot be deleted, an unused one can
        call(delete("/api/v1/owners/" + a), null).andExpect(status().isConflict());
        long unused = owner("C" + n);
        call(delete("/api/v1/owners/" + unused), null).andExpect(status().isNoContent());
        created.remove(unused);
    }

    @Test
    void settingsAndApiClientsArePerOwner() throws Exception {
        long a = owner("A" + n);
        long b = owner("B" + n);
        // Owner > warehouse > global
        call(put("/api/v1/settings"), Map.of("warehouseId", wh, "values", Map.of("inbound.overReceiptPercent", 5)))
                .andExpect(status().isOk());
        JsonNode s = body(call(put("/api/v1/settings"), Map.of("ownerId", a, "values", Map.of("inbound.overReceiptPercent", 20)))
                .andExpect(status().isOk()));
        assertThat(setting(s, "inbound.overReceiptPercent").get("ownerValue").asInt()).isEqualTo(20);
        call(put("/api/v1/settings"), Map.of("ownerId", a, "values", Map.of("auth.maxFailedLogins", 3)))
                .andExpect(status().isConflict());
        call(put("/api/v1/settings"), Map.of("ownerId", a, "warehouseId", wh, "values", Map.of("inbound.overReceiptPercent", 1)))
                .andExpect(status().isBadRequest());
        JsonNode eff = body(call(get("/api/v1/settings?warehouseId=" + wh + "&ownerId=" + b), null));
        assertThat(setting(eff, "inbound.overReceiptPercent").get("effectiveValue").asInt()).isEqualTo(5);
        eff = body(call(get("/api/v1/settings?warehouseId=" + wh + "&ownerId=" + a), null));
        assertThat(setting(eff, "inbound.overReceiptPercent").get("effectiveValue").asInt()).isEqualTo(20);

        // Receiving over the order: 10 % over passes for owner A (20 %), not for owner B (5 %)
        String ean = "894" + String.format("%010d", Math.abs(n.hashCode()) % 1_000_000_000L);
        long pa = product(a, "S-" + n, ean).get("id").asLong();
        long pb = product(b, "S-" + n, ean).get("id").asLong();
        long ra = receipt(pa);
        call(post("/api/v1/receipts/" + ra + "/scan"), Map.of("barcode", ean, "qty", 11)).andExpect(status().isOk());
        long rb = receipt(pb);
        call(post("/api/v1/receipts/" + rb + "/scan"), Map.of("barcode", ean, "qty", 11)).andExpect(status().is4xxClientError());

        // An API client bound to owner B pushes by SKU as B's product, and sees only B's stock and documents
        String whCode = jdbc.queryForObject("select code from warehouses where id = ?", String.class, wh);
        JsonNode client = body(call(post("/api/v1/api-clients"), Map.of("code", "C" + n, "name", "Hệ thống B",
                "scopes", List.of("inbound:write", "inventory:read"), "warehouseIds", List.of(wh), "ownerId", b))
                .andExpect(status().isCreated()));
        assertThat(client.get("client").get("ownerCode").asText()).isEqualTo("B" + n);
        String key = client.get("apiKey").asText();
        JsonNode pushed = body(key(key, post("/api/v1/integrations/inbound-orders"), Map.of("warehouseCode", whCode,
                "externalRef", "PO-" + n, "lines", List.of(Map.of("sku", "S-" + n, "qty", 4)))).andExpect(status().isCreated()));
        long pushedId = pushed.get("id").asLong();
        assertThat(jdbc.queryForObject("select owner_id from inbound_orders where id = ?", Long.class, pushedId)).isEqualTo(b);
        assertThat(jdbc.queryForObject("select product_id from inbound_order_lines where inbound_order_id = ?", Long.class, pushedId))
                .isEqualTo(pb);
        // Naming another owner looks like an unknown owner
        key(key, post("/api/v1/integrations/inbound-orders"), Map.of("warehouseCode", whCode, "ownerCode", "A" + n,
                "externalRef", "PO2-" + n, "lines", List.of(Map.of("sku", "S-" + n, "qty", 4))))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CODE_NOT_FOUND"));
        // Owner A's order with the same external reference is not B's
        jdbc.update("update inbound_orders set external_ref = ? where id = (select max(id) from inbound_orders where owner_id = ?)",
                "PO-A-" + n, a);
        key(key, get("/api/v1/integrations/inbound-orders/PO-A-" + n + "?warehouseCode=" + whCode), null)
                .andExpect(status().isNotFound());
        JsonNode stock = body(key(key, get("/api/v1/integrations/inventory?warehouseCode=" + whCode), null).andExpect(status().isOk()));
        stock.get("items").forEach(i -> assertThat(i.get("sku").asText()).isEqualTo("S-" + n));
    }

    @Test
    void countDifferencesAreSplitPerOwner() throws Exception {
        long a = owner("A" + n);
        long b = owner("B" + n);
        long pa = product(a, "CA-" + n, null).get("id").asLong();
        long pb = product(b, "CB-" + n, null).get("id").asLong();
        long bin = data.location(wh, data.zone(wh), "BIN-" + n);
        // Both owners' goods share one bin
        for (long p : new long[]{pa, pb}) {
            jdbc.update("""
                    insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand, qty_reserved)
                    values (?, ?, ?, 'AVAILABLE', 10, 0)""", wh, bin, p);
        }
        // A count filtered on owner A still counts the whole shared bin
        JsonNode count = body(call(post("/api/v1/cycle-counts"), Map.of("warehouseId", wh, "countType", "CYCLE", "blind", false,
                "ownerId", a)).andExpect(status().isCreated()));
        assertThat(count.get("ownerId").asLong()).isEqualTo(a);
        long countId = count.get("id").asLong();
        JsonNode started = body(call(post("/api/v1/cycle-counts/" + countId + "/start"), null).andExpect(status().isOk()));
        assertThat(started.get("locations")).hasSize(1);
        call(post("/api/v1/cycle-counts/" + countId + "/count"), Map.of("locationId", bin, "productId", pa, "qty", 8)).andExpect(status().isOk());
        call(post("/api/v1/cycle-counts/" + countId + "/count"), Map.of("locationId", bin, "productId", pb, "qty", 13)).andExpect(status().isOk());
        call(post("/api/v1/cycle-counts/" + countId + "/locations/" + bin + "/close"), null).andExpect(status().isOk());
        call(post("/api/v1/cycle-counts/" + countId + "/submit"), null).andExpect(status().isOk());
        call(post("/api/v1/cycle-counts/" + countId + "/complete"), null).andExpect(status().isOk());
        List<Long> adjOwners = jdbc.queryForList("select owner_id from stock_adjustments where cycle_count_id = ? order by owner_id",
                Long.class, countId);
        assertThat(adjOwners).containsExactly(Math.min(a, b), Math.max(a, b));
    }

    // ---------- helpers

    long owner(String code) throws Exception {
        long id = body(call(post("/api/v1/owners"), Map.of("code", code.toLowerCase(), "name", "Chủ hàng " + code))
                .andExpect(status().isCreated())).get("id").asLong();
        created.add(id);
        return id;
    }

    Map<String, Object> productBody(Long owner, String sku, String barcode) {
        Map<String, Object> m = new HashMap<>();
        m.put("ownerId", owner);
        m.put("sku", sku);
        m.put("name", "Hàng " + sku);
        m.put("baseUomId", ea);
        m.put("barcode", barcode);
        return m;
    }

    JsonNode product(long owner, String sku, String barcode) throws Exception {
        return body(call(post("/api/v1/products"), productBody(owner, sku, barcode)).andExpect(status().isCreated()));
    }

    long partner(Long owner, String code, String type) throws Exception {
        Map<String, Object> m = new HashMap<>(Map.of("code", code, "name", "Đối tác " + code, "type", type));
        m.put("ownerId", owner);
        return body(call(post("/api/v1/partners"), m).andExpect(status().isCreated())).get("id").asLong();
    }

    Map<String, Object> inbound(Long owner, Long supplier, long... products) {
        List<Map<String, Object>> lines = new ArrayList<>();
        for (long p : products) {
            lines.add(Map.of("productId", p, "uomId", ea, "expectedQty", 10));
        }
        Map<String, Object> m = new HashMap<>(Map.of("warehouseId", wh, "lines", lines));
        m.put("ownerId", owner);
        m.put("supplierId", supplier);
        return m;
    }

    long receipt(long product) throws Exception {
        JsonNode o = body(call(post("/api/v1/inbound-orders"), inbound(null, null, product)).andExpect(status().isCreated()));
        call(post("/api/v1/inbound-orders/" + o.get("id").asLong() + "/confirm"), Map.of("version", o.get("version").asLong()))
                .andExpect(status().isOk());
        return body(call(post("/api/v1/inbound-orders/" + o.get("id").asLong() + "/receipts"), Map.of("dockLocationId", dock))
                .andExpect(status().isCreated())).get("id").asLong();
    }

    static JsonNode setting(JsonNode list, String key) {
        for (JsonNode s : list) {
            if (s.get("key").asText().equals(key)) {
                return s;
            }
        }
        throw new AssertionError(key);
    }

    String login() throws Exception {
        String b = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", "admin", "password", "admin-test-pass"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(b).get("accessToken").asText();
    }

    ResultActions call(MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("Authorization", "Bearer " + admin);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    ResultActions key(String apiKey, MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("X-API-Key", apiKey);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    JsonNode body(ResultActions r) throws IOException {
        try {
            return json.readTree(r.andReturn().getResponse().getContentAsString());
        } catch (Exception e) {
            throw new IOException(e);
        }
    }
}

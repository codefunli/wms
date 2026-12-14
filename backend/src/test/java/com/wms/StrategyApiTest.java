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

/** Configurable putaway and allocation strategies (design doc 8.4, 8.5). */
@IntegrationTest
class StrategyApiTest {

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
    long pickZone;
    long storageZone;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        ea = data.uom();
        pickZone = zone("PICKING", "PCK");
        storageZone = zone("STORAGE", "STO");
    }

    // ---------- putaway

    @Test
    void putawayRulesAreTriedInSequenceWithFixedLocationsFirstThenOverflow() throws Exception {
        long parent = category("FOOD");
        long child = category("MILK", parent);
        long milk = product("MILK", child, null);
        long face = location(pickZone, "F-" + n, 1, null);
        long full = location(storageZone, "S1-" + n, 1, null);
        long empty1 = location(storageZone, "S2-" + n, 2, null);
        location(storageZone, "S3-" + n, 3, null);
        stock(full, milk, 10);
        call(post("/api/v1/pick-faces"), Map.of("warehouseId", wh, "productId", milk, "locationId", face, "maxQty", 50))
                .andExpect(status().isCreated());

        // Rule on the parent category also covers products of sub-categories
        rule("Hàng mát vào vị trí cố định", 10, "FIXED_LOCATION", Map.of("categoryId", parent));
        rule("Gộp với hàng cùng mã", 20, "CONSOLIDATE", Map.of());
        rule("Vị trí trống ở kho kệ", 30, "EMPTY_LOCATION", Map.of("targetZoneId", storageZone));

        JsonNode sim = simulate(milk, 20);
        assertThat(sim.get("matchedRules")).hasSize(3);
        JsonNode first = sim.get("suggestions").get(0);
        assertThat(first.get("locationId").asLong()).isEqualTo(face);
        assertThat(first.get("rule").asText()).isEqualTo("Hàng mát vào vị trí cố định");
        assertThat(first.get("reasons").get(0).asText()).isEqualTo("FIXED");
        assertThat(sim.get("suggestions").get(1).get("locationId").asLong()).isEqualTo(full);
        assertThat(sim.get("suggestions").get(2).get("locationId").asLong()).isEqualTo(empty1);

        // 60 does not fit the fixed location's max of 50: overflow goes to the next rules
        JsonNode big = simulate(milk, 60);
        assertThat(ids(big.get("suggestions"))).doesNotContain(face).startsWith(full, empty1);

        // The receiving flow uses the same engine for the putaway task destination
        assertThat(jdbcSuggest(milk, 20)).isEqualTo(face);
    }

    @Test
    void putawayRuleConditionsFillLimitAndZoneChecks() throws Exception {
        long item = product("ITEM", null, "1.0");
        long a = location(storageZone, "A-" + n, 1, "100");
        long b = location(storageZone, "B-" + n, 2, "1000");
        rule("Lấp tối đa 90%", 10, "NEXT_AVAILABLE", Map.of("maxFillPercent", 90));

        // 95 kg would fill A to 95 % > 90 %: only B qualifies
        assertThat(ids(simulate(item, 95).get("suggestions"))).containsExactly(b);
        assertThat(ids(simulate(item, 50).get("suggestions"))).containsExactly(a, b);

        // Damaged goods cannot be sent to a storage zone
        Map<String, Object> bad = ruleBody("Hàng hỏng", 20, "NEXT_AVAILABLE");
        bad.put("stockStatus", "DAMAGED");
        bad.put("targetZoneId", storageZone);
        call(post("/api/v1/putaway-rules"), bad).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));

        // A rule for another status does not match AVAILABLE goods; an inactive rule is ignored
        Map<String, Object> q = ruleBody("Cách ly", 5, "EMPTY_LOCATION");
        q.put("stockStatus", "QUARANTINE");
        call(post("/api/v1/putaway-rules"), q).andExpect(status().isCreated());
        JsonNode off = body(call(post("/api/v1/putaway-rules"), withActive(ruleBody("Tắt", 1, "EMPTY_LOCATION"), false)));
        assertThat(simulate(item, 50).get("matchedRules")).hasSize(1);

        // Optimistic lock on edit, then delete
        Map<String, Object> edit = withActive(ruleBody("Tắt", 1, "EMPTY_LOCATION"), true);
        edit.put("version", 99);
        call(put("/api/v1/putaway-rules/" + off.get("id").asLong()), edit).andExpect(status().isConflict());
        call(delete("/api/v1/putaway-rules/" + off.get("id").asLong()), null).andExpect(status().isNoContent());
        assertThat(body(call(get("/api/v1/putaway-rules?warehouseId=" + wh), null))).hasSize(2);
    }

    // ---------- allocation

    @Test
    void customerShelfLifeRuleAndSingleLot() throws Exception {
        long bin = location(storageZone, "S-" + n, 1, null);
        long milk = product("MILK", null, null);
        jdbc.update("update products set track_lot = true, track_expiry = true, shelf_life_days = 200 where id = ?", milk);
        long soon = lot(milk, "L1-" + n, 60);
        long later = lot(milk, "L2-" + n, 150);
        stock(bin, milk, soon, 30);
        stock(bin, milk, later, 100);
        long retailer = customer("SIEUTHI");
        long shop = customer("TAPHOA");
        // Retailer accepts only goods with at least 2/3 of the shelf life left (133 of 200 days)
        allocationRule("Siêu thị: còn 2/3 hạn", 10, Map.of("customerId", retailer, "rotation", "FEFO", "minShelfLifePercent", 67));
        allocationRule("Một lô cho mỗi dòng", 20, Map.of("rotation", "FEFO", "singleLot", true));

        JsonNode pr = body(call(get("/api/v1/allocation-rules/preview?warehouseId=" + wh + "&productId=" + milk + "&customerId=" + retailer + "&qty=20"), null));
        assertThat(pr.get("ruleName").asText()).isEqualTo("Siêu thị: còn 2/3 hạn");
        assertThat(pr.get("rows").get(0).get("lotId").asLong()).isEqualTo(later);

        long o1 = order(retailer, milk, 20);
        JsonNode a1 = body(call(post("/api/v1/outbound-orders/" + o1 + "/allocate"), Map.of()).andExpect(status().isOk()));
        assertThat(a1.get("lines").get(0).get("ruleName").asText()).isEqualTo("Siêu thị: còn 2/3 hạn");
        assertThat(a1.get("lines").get(0).get("reservations").get(0).get("lotId").asLong()).isEqualTo(later);

        // Other customers: plain FEFO would split 30 of L1 + 10 of L2; single-lot takes all 40 from L2
        long o2 = order(shop, milk, 40);
        JsonNode a2 = body(call(post("/api/v1/outbound-orders/" + o2 + "/allocate"), Map.of()).andExpect(status().isOk()));
        JsonNode rs = a2.get("lines").get(0).get("reservations");
        assertThat(rs).hasSize(1);
        assertThat(rs.get(0).get("lotId").asLong()).isEqualTo(later);
        assertThat(rs.get(0).get("qty").decimalValue()).isEqualByComparingTo("40");

        // Needs that fit in the first-expiring lot still follow FEFO
        long o3 = order(shop, milk, 25);
        JsonNode a3 = body(call(post("/api/v1/outbound-orders/" + o3 + "/allocate"), Map.of()).andExpect(status().isOk()));
        assertThat(a3.get("lines").get(0).get("reservations").get(0).get("lotId").asLong()).isEqualTo(soon);
    }

    @Test
    void locationOrderSourceZoneAndRequestOverride() throws Exception {
        long water = product("WATER", null, null);
        long face = location(pickZone, "P-" + n, 1, null);
        long small = location(storageZone, "S1-" + n, 2, null);
        long large = location(storageZone, "S2-" + n, 1, null);
        stock(face, water, null, 20);
        stock(small, water, null, 5);
        stock(large, water, null, 50);

        // Default: pick face first
        assertThat(firstLocation(water, 4)).isEqualTo(face);

        // Clean-up: smallest remainder first, to free bins
        long r = allocationRule("Dọn vị trí lẻ", 10, Map.of("rotation", "FIFO", "locationOrder", "CLEAN_UP")).get("id").asLong();
        assertThat(firstLocation(water, 4)).isEqualTo(small);

        // Restrict to the storage zone, fewest picks: the bin that covers the whole need in one pick
        JsonNode v = body(call(get("/api/v1/allocation-rules?warehouseId=" + wh), null)).get(0);
        Map<String, Object> upd = new HashMap<>(Map.of("warehouseId", wh, "seq", 10, "name", "Kho kệ, ít lần lấy",
                "rotation", "FIFO", "locationOrder", "FEWEST_PICKS", "sourceZoneId", storageZone, "version", v.get("version").asLong()));
        call(put("/api/v1/allocation-rules/" + r), upd).andExpect(status().isOk());
        JsonNode pr = preview(water, 30);
        assertThat(pr.get("rows").get(0).get("locationId").asLong()).isEqualTo(large);
        assertThat(ids(pr.get("rows"), "locationId")).doesNotContain(face);

        long o = order(null, water, 30);
        JsonNode a = body(call(post("/api/v1/outbound-orders/" + o + "/allocate"), Map.of()).andExpect(status().isOk()));
        assertThat(a.get("lines").get(0).get("reservations")).hasSize(1);
        assertThat(a.get("lines").get(0).get("reservations").get(0).get("locationId").asLong()).isEqualTo(large);

        // A rule only for transfers does not apply to a sales order; source zone must be in this warehouse
        Map<String, Object> other = new HashMap<>(Map.of("warehouseId", wh, "seq", 1, "name", "Chuyển kho",
                "rotation", "LIFO", "orderType", "TRANSFER"));
        call(post("/api/v1/allocation-rules"), other).andExpect(status().isCreated());
        assertThat(preview(water, 1).get("ruleName").asText()).isEqualTo("Kho kệ, ít lần lấy");
        other.put("sourceZoneId", zone("STORAGE", "X", data.warehouse()));
        call(post("/api/v1/allocation-rules"), other).andExpect(status().isConflict());
    }

    // ---------- helpers

    long firstLocation(long product, int qty) throws Exception {
        return preview(product, qty).get("rows").get(0).get("locationId").asLong();
    }

    JsonNode preview(long product, int qty) throws Exception {
        return body(call(get("/api/v1/allocation-rules/preview?warehouseId=" + wh + "&productId=" + product + "&qty=" + qty), null)
                .andExpect(status().isOk()));
    }

    JsonNode allocationRule(String name, int seq, Map<String, Object> extra) throws Exception {
        Map<String, Object> b = new HashMap<>(Map.of("warehouseId", wh, "seq", seq, "name", name));
        b.putAll(extra);
        return body(call(post("/api/v1/allocation-rules"), b).andExpect(status().isCreated()));
    }

    long order(Long customerId, long productId, int qty) throws Exception {
        Map<String, Object> o = new HashMap<>();
        o.put("warehouseId", wh);
        o.put("customerId", customerId);
        o.put("lines", List.of(Map.of("productId", productId, "uomId", ea, "orderedQty", qty)));
        long id = body(call(post("/api/v1/outbound-orders"), o).andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/outbound-orders/" + id + "/confirm"), null).andExpect(status().isOk());
        return id;
    }

    JsonNode simulate(long product, int qty) throws Exception {
        return body(call(get("/api/v1/putaway-rules/simulate?warehouseId=" + wh + "&productId=" + product + "&qty=" + qty), null)
                .andExpect(status().isOk()));
    }

    long jdbcSuggest(long product, int qty) throws Exception {
        JsonNode s = body(call(get("/api/v1/putaway/suggestions?warehouseId=" + wh + "&productId=" + product + "&qty=" + qty
                + "&status=AVAILABLE"), null).andExpect(status().isOk()));
        return s.get(0).get("locationId").asLong();
    }

    void rule(String name, int seq, String method, Map<String, Object> extra) throws Exception {
        Map<String, Object> b = ruleBody(name, seq, method);
        b.putAll(extra);
        call(post("/api/v1/putaway-rules"), b).andExpect(status().isCreated());
    }

    Map<String, Object> ruleBody(String name, int seq, String method) {
        return new HashMap<>(Map.of("warehouseId", wh, "seq", seq, "name", name, "method", method));
    }

    static Map<String, Object> withActive(Map<String, Object> b, boolean active) {
        b.put("active", active);
        return b;
    }

    static List<Long> ids(JsonNode arr) {
        return ids(arr, "locationId");
    }

    static List<Long> ids(JsonNode arr, String field) {
        List<Long> out = new ArrayList<>();
        arr.forEach(x -> out.add(x.get(field).asLong()));
        return out;
    }

    long category(String code) {
        return category(code, null);
    }

    long category(String code, Long parent) {
        return jdbc.queryForObject("insert into categories (code, name, parent_id) values (?, ?, ?) returning id",
                Long.class, code + "-" + n, "Danh mục " + code, parent);
    }

    long customer(String code) {
        return jdbc.queryForObject("insert into partners (owner_id, code, name, type) values ((select id from owners where code = 'DEFAULT'), ?, ?, 'CUSTOMER') returning id",
                Long.class, code + "-" + n, "Khách " + code);
    }

    long zone(String type, String prefix) {
        return zone(type, prefix, wh);
    }

    long zone(String type, String prefix, long warehouse) {
        return jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, ?) returning id",
                Long.class, warehouse, prefix + n + "_" + System.nanoTime() % 10000, type);
    }

    long location(long zoneId, String code, Integer seq, String maxWeight) {
        return jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code, pick_sequence, max_weight_kg) "
                + "values (?, ?, ?, ?, ?::numeric) returning id", Long.class, wh, zoneId, code, seq, maxWeight);
    }

    long product(String sku, Long categoryId, String weight) {
        return jdbc.queryForObject("insert into products (owner_id, sku, name, base_uom_id, category_id, weight_kg) values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?, ?::numeric) returning id",
                Long.class, sku + "-" + n, "Hàng " + sku, ea, categoryId, weight);
    }

    long lot(long productId, String lotNo, int days) {
        return jdbc.queryForObject("insert into lots (product_id, lot_no, expiry_date) values (?, ?, current_date + ?) returning id",
                Long.class, productId, lotNo, days);
    }

    void stock(long location, long product, int qty) {
        stock(location, product, null, qty);
    }

    void stock(long location, long product, Long lot, int qty) {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, lot_id, status, qty_on_hand) values (?, ?, ?, ?, 'AVAILABLE', ?)",
                wh, location, product, lot, qty);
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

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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Stock counting, adjustments with approval and stock alerts (design doc 8.10, INV-06…INV-08). */
@IntegrationTest
class CountAdjustmentApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PasswordEncoder encoder;

    TestData data;
    String admin;
    String manager;
    String n;
    long wh;
    long zone;
    long ea;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login("admin", "admin-test-pass");
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        zone = data.zone(wh);
        ea = data.uom();
        long userId = jdbc.queryForObject("insert into users (username, password_hash, full_name) values (?, ?, 'Quản lý kho') returning id",
                Long.class, "mgr" + data.tag, encoder.encode("pw-123456"));
        jdbc.update("insert into user_roles (user_id, role_id) select ?, id from roles where code = 'WH_MANAGER'", userId);
        jdbc.update("insert into user_warehouses (user_id, warehouse_id) values (?, ?)", userId, wh);
        manager = login("mgr" + data.tag, "pw-123456");
    }

    @Test
    void blindCountWithMovementsRecountAndApprovedAdjustment() throws Exception {
        long a = bin("A", 1);
        long b = bin("B", 2);
        long c = bin("C", 3);
        long water = product("WATER", false);
        long cookie = product("COOKIE", false);
        stock(a, water, null, "AVAILABLE", 100);
        stock(b, water, null, "AVAILABLE", 50);

        JsonNode count = body(call(post("/api/v1/cycle-counts"), admin, Map.of("warehouseId", wh, "countType", "CYCLE", "zoneId", zone))
                .andExpect(status().isCreated()));
        long id = count.get("id").asLong();
        assertThat(count.get("blind").asBoolean()).isTrue();
        JsonNode started = body(call(post("/api/v1/cycle-counts/" + id + "/start"), admin, null).andExpect(status().isOk()));
        assertThat(started.get("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(started.get("locations")).hasSize(3); // the empty bin C is counted too
        assertThat(started.get("lines")).hasSize(2);
        assertThat(jdbc.queryForObject("select count(*) from tasks where ref_type = 'CYCLE_COUNT' and ref_id = ? and task_type = 'COUNT'",
                Long.class, id)).isEqualTo(3);

        // The warehouse keeps running: 10 leave bin A after the snapshot
        call(post("/api/v1/inventory/moves"), admin, Map.of("warehouseId", wh, "productId", water, "fromLocationId", a,
                "toLocationId", c, "qty", 10)).andExpect(status().isCreated());

        // Blind: the counting screen does not show the books
        JsonNode lineA = body(call(post("/api/v1/cycle-counts/" + id + "/count"), manager,
                Map.of("locationId", a, "productId", water, "qty", 80)).andExpect(status().isOk()));
        assertThat(lineA.hasNonNull("systemQty")).isFalse();
        call(post("/api/v1/cycle-counts/" + id + "/count"), manager, Map.of("locationId", a, "productId", water, "qty", 8, "mode", "ADD"))
                .andExpect(status().isOk());
        // Goods nobody expected at B
        call(post("/api/v1/cycle-counts/" + id + "/count"), manager, Map.of("locationId", b, "productId", cookie, "qty", 5))
                .andExpect(status().isOk());
        call(post("/api/v1/cycle-counts/" + id + "/submit"), admin, null).andExpect(status().isConflict());
        for (long bin : List.of(a, b, c)) {
            call(post("/api/v1/cycle-counts/" + id + "/locations/" + bin + "/close"), manager, null).andExpect(status().isOk());
        }
        JsonNode review = body(call(post("/api/v1/cycle-counts/" + id + "/submit"), admin, null).andExpect(status().isOk()));
        assertThat(review.get("status").asText()).isEqualTo("REVIEW");
        Map<String, JsonNode> lines = byKey(review.get("lines"));
        // A: books 100 − 10 moved = 90 expected, counted 88
        assertThat(lines.get(a + "/" + water).get("expectedQty").decimalValue()).isEqualByComparingTo("90");
        assertThat(lines.get(a + "/" + water).get("diffQty").decimalValue()).isEqualByComparingTo("-2");
        // B water was not scanned: closing the bin recorded 0
        assertThat(lines.get(b + "/" + water).get("diffQty").decimalValue()).isEqualByComparingTo("-50");
        assertThat(lines.get(b + "/" + water).get("needsRecount").asBoolean()).isTrue();
        assertThat(lines.get(b + "/" + cookie).get("diffQty").decimalValue()).isEqualByComparingTo("5");

        // Recount B water: back to IN_PROGRESS with a new task for B
        long lineB = lines.get(b + "/" + water).get("id").asLong();
        JsonNode rc = body(call(post("/api/v1/cycle-counts/" + id + "/recount"), admin, Map.of("lineIds", List.of(lineB))).andExpect(status().isOk()));
        assertThat(rc.get("status").asText()).isEqualTo("IN_PROGRESS");
        call(post("/api/v1/cycle-counts/" + id + "/count"), manager, Map.of("locationId", b, "productId", water, "qty", 50)).andExpect(status().isOk());
        call(post("/api/v1/cycle-counts/" + id + "/locations/" + b + "/close"), manager, null).andExpect(status().isOk());
        call(post("/api/v1/cycle-counts/" + id + "/submit"), admin, null).andExpect(status().isOk());
        JsonNode done = body(call(post("/api/v1/cycle-counts/" + id + "/complete"), admin, null).andExpect(status().isOk()));
        assertThat(done.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.get("adjustments")).hasSize(1);
        long adjId = done.get("adjustments").get(0).get("id").asLong();

        // Nothing posted yet; the author (admin completed the count) may not approve
        assertThat(onHand(a, water, "AVAILABLE")).isEqualByComparingTo("90");
        JsonNode adj = body(call(get("/api/v1/stock-adjustments/" + adjId), admin, null));
        assertThat(adj.get("reasonCode").asText()).isEqualTo("COUNT_DIFF");
        assertThat(adj.get("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(adj.get("lines")).hasSize(2);
        call(post("/api/v1/stock-adjustments/" + adjId + "/approve"), admin, null)
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("APPROVAL_SELF"));
        call(post("/api/v1/stock-adjustments/" + adjId + "/approve"), manager, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        assertThat(onHand(a, water, "AVAILABLE")).isEqualByComparingTo("88");
        assertThat(onHand(b, cookie, "AVAILABLE")).isEqualByComparingTo("5");
        assertThat(jdbc.queryForObject("select count(*) from inventory_transactions where ref_type = 'STOCK_ADJUSTMENT' and ref_id = ?",
                Long.class, adjId)).isEqualTo(2);
    }

    @Test
    void spotCountReleasesHeldStockAndAutoApprovesSmallDifferences() throws Exception {
        long a = bin("A", 1);
        long milk = product("MILK", true);
        long lot = data.lot(milk, "L-" + n);
        stock(a, milk, lot, "AVAILABLE", 20);
        stock(a, milk, lot, "HOLD", 10); // 7 put on hold by a short pick, 3 by hand (say, a suspected quality problem)
        jdbc.update("""
                insert into inventory_transactions (txn_no, txn_type, warehouse_id, product_id, lot_id, from_location_id, to_location_id,
                  from_status, to_status, qty, ref_type, reason_code, performed_by)
                values (?, 'STATUS_CHANGE', ?, ?, ?, ?, ?, 'AVAILABLE', 'HOLD', 7, 'TASK', 'SHORT_PICK', 1)""", "GD-SP-" + n, wh, milk, lot, a, a);
        jdbc.update("insert into settings (setting_key, warehouse_id, value) values ('count.autoApproveQty', ?, '2'::jsonb)", wh);

        long id = body(call(post("/api/v1/cycle-counts"), admin, Map.of("warehouseId", wh, "countType", "SPOT", "locationId", a, "blind", false)))
                .get("id").asLong();
        call(post("/api/v1/cycle-counts/" + id + "/start"), admin, null).andExpect(status().isOk());
        // Lot-tracked: the lot is required
        call(post("/api/v1/cycle-counts/" + id + "/count"), manager, Map.of("locationId", a, "productId", milk, "qty", 29))
                .andExpect(jsonPath("$.code").value("LOT_REQUIRED"));
        JsonNode line = body(call(post("/api/v1/cycle-counts/" + id + "/count"), manager,
                Map.of("locationId", a, "productId", milk, "lotNo", "L-" + n, "qty", 29)).andExpect(status().isOk()));
        assertThat(line.get("systemQty").decimalValue()).isEqualByComparingTo("30"); // not blind
        call(post("/api/v1/cycle-counts/" + id + "/locations/" + a + "/close"), manager, null).andExpect(status().isOk());
        call(post("/api/v1/cycle-counts/" + id + "/submit"), admin, null).andExpect(status().isOk());
        JsonNode done = body(call(post("/api/v1/cycle-counts/" + id + "/complete"), admin, null).andExpect(status().isOk()));
        assertThat(done.get("adjustments").get(0).get("status").asText()).isEqualTo("APPROVED");
        // 1 missing came out of the short pick's HOLD; its other 6 were seen, so they are sellable again; the 3 held by
        // hand stay held
        assertThat(onHand(a, milk, "HOLD")).isEqualByComparingTo("3");
        assertThat(onHand(a, milk, "AVAILABLE")).isEqualByComparingTo("26");
    }

    @Test
    void manualAdjustmentRulesAndAlerts() throws Exception {
        long a = bin("A", 1);
        long item = product("ITEM", false);
        stock(a, item, null, "AVAILABLE", 40);
        jdbc.update("update products set min_stock = 100 where id = ?", item);

        Map<String, Object> req = new HashMap<>(Map.of("warehouseId", wh, "reasonCode", "COUNT_DIFF",
                "lines", List.of(Map.of("locationId", a, "productId", item, "qtyAfter", 35))));
        call(post("/api/v1/stock-adjustments"), admin, req).andExpect(status().isConflict());
        req.put("reasonCode", "DAMAGE");
        JsonNode adj = body(call(post("/api/v1/stock-adjustments"), manager, req).andExpect(status().isCreated()));
        long id = adj.get("id").asLong();
        assertThat(adj.get("lines").get(0).get("qtyDiff").decimalValue()).isEqualByComparingTo("-5");
        call(post("/api/v1/stock-adjustments/" + id + "/submit"), manager, null).andExpect(status().isOk());
        call(post("/api/v1/stock-adjustments/" + id + "/reject"), admin, Map.of("reason", "")).andExpect(status().isBadRequest());
        call(post("/api/v1/stock-adjustments/" + id + "/reject"), admin, Map.of("reason", "Ảnh chụp không rõ"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        assertThat(onHand(a, item, "AVAILABLE")).isEqualByComparingTo("40");

        JsonNode low = body(call(get("/api/v1/inventory/alerts?warehouseId=" + wh + "&type=LOW_STOCK"), admin, null).andExpect(status().isOk()));
        assertThat(low.findValuesAsText("sku")).contains("ITEM-" + n);
        JsonNode slow = body(call(get("/api/v1/inventory/alerts?warehouseId=" + wh + "&type=SLOW_MOVING"), admin, null).andExpect(status().isOk()));
        assertThat(slow.findValuesAsText("sku")).contains("ITEM-" + n);
    }

    // ---------- helpers

    Map<String, JsonNode> byKey(JsonNode lines) {
        Map<String, JsonNode> m = new HashMap<>();
        lines.forEach(l -> m.put(l.get("locationId").asLong() + "/" + l.get("productId").asLong(), l));
        return m;
    }

    BigDecimal onHand(long location, long product, String status) {
        return jdbc.queryForObject("select coalesce(sum(qty_on_hand), 0) from inventory_balances where location_id = ? and product_id = ? and status = ?",
                BigDecimal.class, location, product, status);
    }

    long bin(String code, int seq) {
        return jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code, pick_sequence) values (?, ?, ?, ?) returning id",
                Long.class, wh, zone, code + "-" + n, seq);
    }

    long product(String sku, boolean trackLot) {
        return jdbc.queryForObject("insert into products (owner_id, sku, name, base_uom_id, track_lot) values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?) returning id",
                Long.class, sku + "-" + n, "Hàng " + sku, ea, trackLot);
    }

    void stock(long location, long product, Long lot, String status, int qty) {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, lot_id, status, qty_on_hand) values (?, ?, ?, ?, ?, ?)",
                wh, location, product, lot, status, qty);
    }

    String login(String user, String password) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", user, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }

    ResultActions call(MockHttpServletRequestBuilder req, String token, Object body) throws Exception {
        req.header("Authorization", "Bearer " + token);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req.header("Accept-Language", "vi"));
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}

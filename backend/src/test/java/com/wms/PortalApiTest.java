package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
 * Client portal (design doc 8.33): a user bound to an owner holds portal rights only, sees only that owner's stock,
 * orders and reports in its own warehouses, and sends orders that reach the warehouse confirmed.
 */
@IntegrationTest
class PortalApiTest {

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
    long bin;
    final List<Long> owners = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = token(login("admin", "admin-test-pass").andExpect(status().isOk()));
        n = data.tag.toUpperCase().replace("_", "");
        wh = data.warehouse();
        ea = data.uom();
        bin = data.location(wh, data.zone(wh), "B-" + n);
    }

    /** Other tests leave ownerId out, which needs a single active owner. */
    @AfterEach
    void tearDown() {
        owners.forEach(id -> jdbc.update("update owners set is_active = false where id = ?", id));
    }

    @Test
    void clientSeesAndOrdersOnlyItsOwnGoods() throws Exception {
        long a = owner("PA" + n);
        long b = owner("PB" + n);
        String sku = "P-" + n;
        long pa = product(a, sku);
        long pb = product(b, sku);
        stock(pa, 30);
        stock(pb, 70);
        long client = roleId("CLIENT");

        // Portal roles need an owner; a client account holds portal roles only
        as(admin, post("/api/v1/users"), user("x" + n, List.of(client), null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        as(admin, post("/api/v1/users"), user("y" + n, List.of(client, roleId("PICKER")), a)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        JsonNode created = body(as(admin, post("/api/v1/users"), user("c" + n, List.of(client), a)).andExpect(status().isCreated()));
        assertThat(created.at("/user/ownerId").asLong()).isEqualTo(a);
        String c = signIn("c" + n, created.get("temporaryPassword").asText());

        JsonNode me = body(as(c, get("/api/v1/auth/me"), null).andExpect(status().isOk()));
        assertThat(me.at("/owner/code").asText()).isEqualTo("PA" + n);
        List<String> perms = new ArrayList<>();
        me.get("permissions").forEach(p -> perms.add(p.asText()));
        assertThat(perms).containsExactlyInAnyOrder("PORTAL_VIEW", "PORTAL_ORDER");

        // Staff screens are closed; the portal is closed to staff
        as(c, get("/api/v1/outbound-orders?warehouseId=" + wh), null).andExpect(status().isForbidden());
        as(c, get("/api/v1/products"), null).andExpect(status().isForbidden());
        as(admin, get("/api/v1/portal/summary?warehouseId=" + wh), null).andExpect(status().isForbidden());

        // Stock: only the client's product, by lot; another warehouse or another owner's product is refused
        JsonNode stock = body(as(c, get("/api/v1/portal/stock?warehouseId=" + wh + "&q=" + sku), null).andExpect(status().isOk()));
        assertThat(stock.get("totalElements").asInt()).isEqualTo(1);
        assertThat(stock.at("/content/0/productId").asLong()).isEqualTo(pa);
        assertThat(stock.at("/content/0/onHand").decimalValue()).isEqualByComparingTo("30");
        assertThat(stock.at("/content/0/available").decimalValue()).isEqualByComparingTo("30");
        assertThat(body(as(c, get("/api/v1/portal/stock/" + pa + "/lots?warehouseId=" + wh), null)).size()).isEqualTo(1);
        as(c, get("/api/v1/portal/stock/" + pb + "/lots?warehouseId=" + wh), null).andExpect(status().isNotFound());
        as(c, get("/api/v1/portal/stock?warehouseId=" + data.warehouse()), null).andExpect(status().isForbidden());
        JsonNode products = body(as(c, get("/api/v1/portal/products?q=" + sku), null));
        assertThat(products.size()).isEqualTo(1);
        assertThat(products.at("/0/units/0/uomId").asLong()).isEqualTo(ea);
        JsonNode summary = body(as(c, get("/api/v1/portal/summary?warehouseId=" + wh), null).andExpect(status().isOk()));
        assertThat(summary.get("skusInStock").asLong()).isEqualTo(1);

        // An order goes to the warehouse confirmed, and the people who allocate are told
        JsonNode order = body(as(c, post("/api/v1/portal/outbound-orders"), outbound(pa, 5)).andExpect(status().isCreated()));
        assertThat(order.get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(order.get("ownerId").asLong()).isEqualTo(a);
        assertThat(jdbc.queryForObject("select count(*) from notifications where code = 'CLIENT_OUTBOUND' and link = ?",
                Long.class, "/outbound/orders/" + order.get("id").asLong())).isPositive();
        as(c, post("/api/v1/portal/outbound-orders"), outbound(pb, 5)).andExpect(status().isConflict());
        JsonNode mine = body(as(c, get("/api/v1/portal/outbound-orders?warehouseId=" + wh), null));
        assertThat(mine.get("totalElements").asInt()).isEqualTo(1);

        // Another owner's order is not found; a cancel works until the warehouse has started
        JsonNode other = body(as(admin, post("/api/v1/outbound-orders"),
                Map.of("warehouseId", wh, "lines", List.of(Map.of("productId", pb, "uomId", ea, "orderedQty", 1))))
                .andExpect(status().isCreated()));
        as(c, get("/api/v1/portal/outbound-orders/" + other.get("id").asLong()), null).andExpect(status().isNotFound());
        as(c, post("/api/v1/portal/outbound-orders/" + other.get("id").asLong() + "/cancel"), Map.of()).andExpect(status().isNotFound());
        JsonNode second = body(as(c, post("/api/v1/portal/outbound-orders"), outbound(pa, 2)).andExpect(status().isCreated()));
        jdbc.update("update outbound_orders set status = 'ALLOCATED' where id = ?", second.get("id").asLong());
        as(c, post("/api/v1/portal/outbound-orders/" + second.get("id").asLong() + "/cancel"), Map.of())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        JsonNode cancelled = body(as(c, post("/api/v1/portal/outbound-orders/" + order.get("id").asLong() + "/cancel"),
                Map.of("version", order.get("version").asLong())).andExpect(status().isOk()));
        assertThat(cancelled.get("status").asText()).isEqualTo("CANCELLED");

        // Inbound notice: confirmed at once, cancelled before receiving
        Map<String, Object> asn = Map.of("warehouseId", wh, "externalRef", "ASN-" + n,
                "lines", List.of(Map.of("productId", pa, "uomId", ea, "qty", 12, "lotNo", "L-" + n)));
        JsonNode in = body(as(c, post("/api/v1/portal/inbound-orders"), asn).andExpect(status().isCreated()));
        assertThat(in.get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(in.get("ownerId").asLong()).isEqualTo(a);
        assertThat(body(as(c, get("/api/v1/portal/inbound-orders?warehouseId=" + wh), null)).get("totalElements").asInt()).isEqualTo(1);
        assertThat(body(as(c, post("/api/v1/portal/inbound-orders/" + in.get("id").asLong() + "/cancel"),
                Map.of("version", in.get("version").asLong())).andExpect(status().isOk())).get("status").asText()).isEqualTo("CANCELLED");

        // Reports: the owner-limited ones only, as a file too
        assertThat(body(as(c, get("/api/v1/portal/reports"), null)).size()).isEqualTo(4);
        as(c, get("/api/v1/portal/reports/stock-movement?warehouseId=" + wh), null).andExpect(status().isOk());
        as(c, get("/api/v1/portal/reports/abc?warehouseId=" + wh), null).andExpect(status().isNotFound());
        as(c, get("/api/v1/portal/reports/expiring?warehouseId=" + wh + "&format=pdf"), null).andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF));

        // A client the warehouse no longer serves cannot sign in
        jdbc.update("update owners set is_active = false where id = ?", a);
        login("c" + n, "Kho2026moi").andExpect(status().isUnauthorized());
    }

    // ---------- helpers

    long owner(String code) throws Exception {
        long id = body(as(admin, post("/api/v1/owners"), Map.of("code", code, "name", "Chủ hàng " + code))
                .andExpect(status().isCreated())).get("id").asLong();
        owners.add(id);
        return id;
    }

    long product(long owner, String sku) throws Exception {
        return body(as(admin, post("/api/v1/products"), Map.of("ownerId", owner, "sku", sku, "name", "Hàng " + sku, "baseUomId", ea))
                .andExpect(status().isCreated())).get("id").asLong();
    }

    void stock(long product, int qty) {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', ?)",
                wh, bin, product, qty);
    }

    Map<String, Object> user(String username, List<Long> roles, Long owner) {
        Map<String, Object> m = new HashMap<>();
        m.put("username", username);
        m.put("fullName", "Khách " + username);
        m.put("locale", "vi");
        m.put("roleIds", roles);
        m.put("warehouseIds", List.of(wh));
        m.put("ownerId", owner);
        return m;
    }

    Map<String, Object> outbound(long product, int qty) {
        return Map.of("warehouseId", wh, "shipToName", "Người nhận", "shipToAddress", "1 Đường A",
                "lines", List.of(Map.of("productId", product, "uomId", ea, "qty", qty)));
    }

    long roleId(String code) {
        return jdbc.queryForObject("select id from roles where code = ?", Long.class, code);
    }

    String signIn(String username, String temp) throws Exception {
        String t = token(login(username, temp).andExpect(status().isOk()));
        return token(as(t, put("/api/v1/auth/me/password"), Map.of("currentPassword", temp, "newPassword", "Kho2026moi"))
                .andExpect(status().isOk()));
    }

    ResultActions login(String user, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", user, "password", password))));
    }

    String token(ResultActions r) throws Exception {
        return body(r).get("accessToken").asText();
    }

    ResultActions as(String token, MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("Authorization", "Bearer " + token);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    JsonNode body(ResultActions r) throws IOException {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }
}

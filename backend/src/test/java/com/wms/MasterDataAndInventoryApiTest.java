package com.wms;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@IntegrationTest
class MasterDataAndInventoryApiTest {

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

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login("admin", "admin-test-pass");
    }

    String login(String user, String pass) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("username", user, "password", pass))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }

    ResultActions call(MockHttpServletRequestBuilder req, String token, Object body) throws Exception {
        req.header("Authorization", "Bearer " + token).header("Accept-Language", "en");
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(body instanceof String s ? s : json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    long idOf(ResultActions r) throws Exception {
        JsonNode n = json.readTree(r.andReturn().getResponse().getContentAsString());
        return n.get("id").asLong();
    }

    @Test
    void warehousesZonesAndBulkLocations() throws Exception {
        String code = "WH" + data.tag.toUpperCase();
        long wh = idOf(call(post("/api/v1/warehouses"), admin, "{\"code\":\"%s\",\"name\":\"Kho Hà Nội\"}".formatted(code))
                .andExpect(status().isCreated()));
        call(post("/api/v1/warehouses"), admin, "{\"code\":\"%s\",\"name\":\"x\"}".formatted(code))
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));
        call(post("/api/v1/warehouses"), admin, "{\"code\":\"bad code\",\"name\":\"x\"}")
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].message").value("Invalid format"));

        long zone = idOf(call(post("/api/v1/warehouses/" + wh + "/zones"), admin, "{\"code\":\"STO\",\"zoneType\":\"STORAGE\"}")
                .andExpect(status().isCreated()));
        call(get("/api/v1/warehouses/" + wh + "/zones"), admin, null).andExpect(jsonPath("$", hasSize(1)));

        String bulk = """
                {"warehouseId":%d,"zoneId":%d,"aisleFrom":"A","aisleTo":"B","rackFrom":1,"rackTo":2,
                 "levelFrom":1,"levelTo":2,"binFrom":1,"binTo":3}""".formatted(wh, zone);
        call(post("/api/v1/locations/bulk"), admin, bulk).andExpect(status().isCreated())
                .andExpect(jsonPath("$.created").value(24)).andExpect(jsonPath("$.skipped").value(0));
        call(post("/api/v1/locations/bulk"), admin, bulk)
                .andExpect(jsonPath("$.created").value(0)).andExpect(jsonPath("$.skipped").value(24));
        call(post("/api/v1/locations/bulk"), admin, bulk.replace("\"aisleTo\":\"B\"", "\"aisleTo\":\"Z\"").replace("\"rackTo\":2", "\"rackTo\":99"))
                .andExpect(jsonPath("$.code").value("BULK_LIMIT_EXCEEDED"));

        call(get("/api/v1/locations").param("warehouseId", "" + wh).param("q", "b-02"), admin, null)
                .andExpect(jsonPath("$.totalElements").value(6))
                .andExpect(jsonPath("$.content[0].code").value("B-02-01-01"));
        long loc = idOf(call(get("/api/v1/locations/lookup").param("warehouseId", "" + wh).param("code", "a-01-02-03"), admin, null)
                .andExpect(jsonPath("$.pickSequence").value(6)));
        call(get("/api/v1/locations/lookup").param("warehouseId", "" + wh).param("code", "NOPE"), admin, null)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BARCODE_NOT_FOUND"));
        call(post("/api/v1/locations/" + loc + "/block"), admin, null).andExpect(jsonPath("$.status").value("BLOCKED"));

        // A zone of another warehouse cannot be used
        long otherWh = data.warehouse();
        call(post("/api/v1/locations"), admin, "{\"warehouseId\":%d,\"zoneId\":%d,\"code\":\"X-1\"}".formatted(otherWh, zone))
                .andExpect(status().isNotFound());
        // A zone that still has locations cannot be deleted
        call(delete("/api/v1/warehouses/" + wh + "/zones/" + zone), admin, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IN_USE"));
    }

    @Test
    void catalogs() throws Exception {
        String t = data.tag.toUpperCase();
        long sup = idOf(call(post("/api/v1/partners"), admin, "{\"code\":\"S%s\",\"name\":\"Công ty CP Sữa ABC\",\"type\":\"SUPPLIER\"}".formatted(t))
                .andExpect(status().isCreated()));
        call(post("/api/v1/partners"), admin, "{\"code\":\"C%s\",\"name\":\"Cửa hàng\",\"type\":\"CUSTOMER\",\"email\":\"nope\"}".formatted(t))
                .andExpect(jsonPath("$.errors[0].field").value("email"));
        call(get("/api/v1/partners").param("type", "SUPPLIER").param("q", "s" + t.toLowerCase()), admin, null)
                .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.content[0].id").value(sup));

        long root = idOf(call(post("/api/v1/categories"), admin, "{\"code\":\"R%s\",\"name\":\"Đồ uống\"}".formatted(t)));
        long child = idOf(call(post("/api/v1/categories"), admin, "{\"code\":\"K%s\",\"name\":\"Sữa\",\"parentId\":%d}".formatted(t, root)));
        call(put("/api/v1/categories/" + root), admin, "{\"code\":\"R%s\",\"name\":\"Đồ uống\",\"parentId\":%d}".formatted(t, child))
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.detail").value("The parent category would create a cycle."));
        call(get("/api/v1/categories/tree"), admin, null)
                .andExpect(jsonPath("$[?(@.id==%d)].children[0].id".formatted(root)).value((int) child));

        long pcs = idOf(call(post("/api/v1/uoms"), admin, "{\"code\":\"P%s\",\"name\":\"Cái\"}".formatted(t)));
        long ctn = idOf(call(post("/api/v1/uoms"), admin, "{\"code\":\"C%s\",\"name\":\"Thùng\"}".formatted(t)));
        long product = idOf(call(post("/api/v1/products"), admin, "{\"sku\":\"SKU%s\",\"name\":\"Sữa hộp\",\"baseUomId\":%d}".formatted(t, pcs)));
        call(put("/api/v1/products/" + product + "/uoms"), admin,
                "{\"items\":[{\"uomId\":%d,\"conversionFactor\":2}]}".formatted(pcs))
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(put("/api/v1/products/" + product + "/uoms"), admin,
                "{\"items\":[{\"uomId\":%d,\"conversionFactor\":1},{\"uomId\":%d,\"conversionFactor\":48,\"barcode\":\"CTN%s\"}]}".formatted(pcs, ctn, t))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)));
        call(get("/api/v1/products/" + product + "/uoms"), admin, null)
                .andExpect(jsonPath("$[1].conversionFactor").value(48));
        // The unit is used by a product, so it cannot be deleted
        call(delete("/api/v1/uoms/" + pcs), admin, null).andExpect(jsonPath("$.code").value("IN_USE"));
    }

    @Test
    void inventoryEndpointsAndWarehouseScope() throws Exception {
        long wh = data.warehouse();
        long zone = data.zone(wh);
        long a = data.location(wh, zone, "A-" + data.tag);
        long b = data.location(wh, zone, "B-" + data.tag);
        long product = data.product(false);
        String sku = data.sku(product);
        // Seed stock through the service, as receiving would
        TestData.signIn(data.adminId(), true);
        jdbc.update("""
                insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand)
                values (?, ?, ?, 'AVAILABLE', 1234.5)""", wh, a, product);
        org.springframework.security.core.context.SecurityContextHolder.clearContext();

        String move = "{\"warehouseId\":%d,\"productId\":%d,\"fromLocationId\":%d,\"toLocationId\":%d,\"qty\":%s}";
        call(post("/api/v1/inventory/moves"), admin, move.formatted(wh, product, a, b, "234.5"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.txnType").value("MOVE"));
        call(post("/api/v1/inventory/moves"), admin, move.formatted(wh, product, a, b, "5000"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"))
                .andExpect(jsonPath("$.detail").value("SKU %s needs 5,000, available 1,000.".formatted(sku)));
        mvc.perform(post("/api/v1/inventory/moves").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(move.formatted(wh, product, a, b, "5000")))
                .andExpect(jsonPath("$.detail").value("SKU %s cần 5.000, khả dụng 1.000.".formatted(sku)));
        call(post("/api/v1/inventory/status-changes"), admin, """
                {"warehouseId":%d,"locationId":%d,"productId":%d,"fromStatus":"AVAILABLE","toStatus":"HOLD","qty":10,"reasonCode":"DAMAGE_SUSPECTED"}"""
                .formatted(wh, b, product)).andExpect(status().isCreated());

        call(get("/api/v1/inventory/balances").param("productId", "" + product), admin, null)
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].sku").value(sku));
        call(get("/api/v1/inventory/balances").param("productId", "" + product).param("availableOnly", "true"), admin, null)
                .andExpect(jsonPath("$.totalElements").value(2));
        call(get("/api/v1/inventory/summary").param("warehouseId", "" + wh), admin, null)
                .andExpect(jsonPath("$.content[0].qtyOnHand").value(1234.5))
                .andExpect(jsonPath("$.content[0].qtyAvailable").value(1224.5))
                .andExpect(jsonPath("$.content[0].locationCount").value(2));
        call(get("/api/v1/inventory/by-location/" + b), admin, null).andExpect(jsonPath("$", hasSize(2)));
        call(get("/api/v1/inventory/transactions").param("productId", "" + product).param("locationId", "" + b), admin, null)
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].txnType").value("STATUS_CHANGE"))
                .andExpect(jsonPath("$.content[1].fromLocationCode").value("A-" + data.tag));

        // A storekeeper assigned to another warehouse sees nothing here and cannot move stock
        long otherWh = data.warehouse();
        long userId = jdbc.queryForObject("insert into users (username, password_hash, full_name) values (?, ?, 'Thủ kho') returning id",
                Long.class, "sk" + data.tag, encoder.encode("pw-123456"));
        jdbc.update("insert into user_roles (user_id, role_id) select ?, id from roles where code = 'STOREKEEPER'", userId);
        jdbc.update("insert into user_warehouses (user_id, warehouse_id) values (?, ?)", userId, otherWh);
        String keeper = login("sk" + data.tag, "pw-123456");
        call(get("/api/v1/inventory/balances").param("productId", "" + product), keeper, null)
                .andExpect(jsonPath("$.totalElements").value(0));
        call(get("/api/v1/inventory/balances").param("warehouseId", "" + wh), keeper, null)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("WAREHOUSE_FORBIDDEN"));
        call(post("/api/v1/inventory/moves"), keeper, move.formatted(wh, product, a, b, "1"))
                .andExpect(jsonPath("$.code").value("WAREHOUSE_FORBIDDEN"));
        // STOREKEEPER lacks WAREHOUSE_MANAGE
        call(get("/api/v1/warehouses"), keeper, null).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }
}

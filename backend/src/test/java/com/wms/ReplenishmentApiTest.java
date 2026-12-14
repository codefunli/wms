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
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Replenishment of pick faces from storage (TSK-04, design doc 8.11). */
@IntegrationTest
class ReplenishmentApiTest {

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
    long storage;
    long picking;
    long s1;
    long s2;
    long face;
    long product;
    long early;
    long late;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        storage = zone("STORAGE", "S");
        picking = zone("PICKING", "P");
        s1 = data.location(wh, storage, "S1-" + n);
        s2 = data.location(wh, storage, "S2-" + n);
        face = data.location(wh, picking, "PF-" + n);
        long pcs = data.uom();
        product = jdbc.queryForObject("insert into products (owner_id, sku, name, base_uom_id, track_lot, track_expiry) values ((select id from owners where code = 'DEFAULT'), ?, 'Sữa', ?, true, true) returning id",
                Long.class, "MILK-" + n, pcs);
        jdbc.update("insert into product_uoms (product_id, uom_id, conversion_factor, barcode) values (?, ?, 12, ?)", product, data.uom(), "CASE" + n);
        early = jdbc.queryForObject("insert into lots (product_id, lot_no, expiry_date) values (?, ?, current_date + 60) returning id", Long.class, product, "E-" + n);
        late = jdbc.queryForObject("insert into lots (product_id, lot_no, expiry_date) values (?, ?, current_date + 200) returning id", Long.class, product, "L-" + n);
        stock(s1, late, 100);
        stock(s2, early, 50);
        stock(face, early, 5);
        jdbc.update("insert into pick_faces (warehouse_id, product_id, location_id, min_qty, max_qty) values (?, ?, ?, 20, 60)", wh, product, face);
    }

    @Test
    void lowPickFaceGetsWholeCasesFromEarliestExpiryAndIsFilledByScanning() throws Exception {
        JsonNode levels = body(call(get("/api/v1/tasks/replenishment").param("warehouseId", String.valueOf(wh)), null).andExpect(status().isOk()));
        assertThat(levels).hasSize(1);
        assertThat(levels.get(0).get("belowMin").asBoolean()).isTrue();

        // 60 - 5 = 55, rounded down to whole cases of 12 = 48, all from the lot expiring first (S2)
        JsonNode r = generate();
        assertThat(r.get("created")).hasSize(1);
        JsonNode created = r.get("created").get(0);
        assertThat(created.get("qty").decimalValue()).isEqualByComparingTo("48");
        assertThat(created.get("fromCode").asText()).isEqualTo("S2-" + n);
        assertThat(created.get("lotId").asLong()).isEqualTo(early);
        assertThat(created.get("priority").asInt()).isEqualTo(4);
        assertThat(reserved(s2, early)).isEqualByComparingTo("48");
        long task = created.get("taskId").asLong();

        // Stock already on its way counts: nothing more is created
        assertThat(generate().get("created")).isEmpty();
        JsonNode after = body(call(get("/api/v1/tasks/replenishment").param("warehouseId", String.valueOf(wh)), null));
        assertThat(after.get(0).get("inbound").decimalValue()).isEqualByComparingTo("48");
        assertThat(after.get(0).get("belowMin").asBoolean()).isFalse();

        // The destination must be the pick face, and the lot the task's lot
        confirm(task, "S1-" + n, null, null, 24).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("WRONG_LOCATION"));
        confirm(task, "PF-" + n, "CASE" + n, "L-" + n, 24).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("WRONG_LOT"));
        confirm(task, "PF-" + n, "CASE" + n, "E-" + n, 24).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        assertThat(onHand(face, early)).isEqualByComparingTo("29");
        assertThat(onHand(s2, early)).isEqualByComparingTo("26");
        assertThat(reserved(s2, early)).isEqualByComparingTo("24");
        confirm(task, "pf-" + n, null, null, 24).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"));
        assertThat(onHand(face, early)).isEqualByComparingTo("53");
        assertThat(reserved(s2, early)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select count(*) from inventory_transactions where ref_type = 'TASK' and ref_id = ? and txn_type = 'MOVE'", Long.class, task)).isEqualTo(2);
    }

    @Test
    void emptyFaceIsUrgentSpansSourcesAndCancelReleasesTheReservation() throws Exception {
        jdbc.update("update inventory_balances set qty_on_hand = 0 where location_id = ?", face);
        jdbc.update("update inventory_balances set qty_on_hand = 10 where location_id = ?", s2);
        jdbc.update("update pick_faces set min_qty = 30, max_qty = 40 where location_id = ?", face);

        // 40 needed: 36 in whole cases, 10 from the early lot then 26 from the late one
        JsonNode r = generate();
        assertThat(r.get("created")).hasSize(2);
        assertThat(r.get("created").get(0).get("priority").asInt()).isEqualTo(2);
        assertThat(r.get("created").get(0).get("qty").decimalValue()).isEqualByComparingTo("10");
        assertThat(r.get("created").get(1).get("qty").decimalValue()).isEqualByComparingTo("26");
        assertThat(r.get("created").get(1).get("lotId").asLong()).isEqualTo(late);
        assertThat(reserved(s1, late)).isEqualByComparingTo("26");

        long second = r.get("created").get(1).get("taskId").asLong();
        long v = body(call(get("/api/v1/tasks/" + second), null)).get("version").asLong();
        call(post("/api/v1/tasks/" + second + "/cancel"), Map.of("version", v)).andExpect(status().isOk());
        assertThat(reserved(s1, late)).isEqualByComparingTo("0");

        // Without storage stock the face is reported short instead
        jdbc.update("update inventory_balances set qty_on_hand = qty_reserved where location_id in (?, ?)", s1, s2);
        JsonNode again = generate();
        assertThat(again.get("created")).isEmpty();
        assertThat(again.get("shortfalls")).hasSize(1);
        assertThat(again.get("shortfalls").get(0).get("toCode").asText()).isEqualTo("PF-" + n);
    }

    @Test
    void heldOrExpiredLotsAndBlockedSourcesAreNotUsed() throws Exception {
        jdbc.update("update lots set status = 'HOLD' where id = ?", early);
        jdbc.update("update locations set status = 'BLOCKED' where id = ?", s1);
        JsonNode r = generate();
        assertThat(r.get("created")).isEmpty();
        assertThat(r.get("shortfalls")).hasSize(1);
        jdbc.update("update locations set status = 'AVAILABLE' where id = ?", s1);
        JsonNode ok = generate();
        assertThat(ok.get("created")).hasSize(1);
        assertThat(ok.get("created").get(0).get("lotId").asLong()).isEqualTo(late);
    }

    // ---------- helpers

    long zone(String type, String prefix) {
        return jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, ?) returning id", Long.class, wh, prefix + n, type);
    }

    void stock(long location, long lot, int qty) {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, lot_id, qty_on_hand) values (?, ?, ?, ?, ?)",
                wh, location, product, lot, qty);
    }

    BigDecimal onHand(long location, long lot) {
        return jdbc.queryForObject("select qty_on_hand from inventory_balances where location_id = ? and lot_id = ? and status = 'AVAILABLE'",
                BigDecimal.class, location, lot);
    }

    BigDecimal reserved(long location, long lot) {
        return jdbc.queryForObject("select qty_reserved from inventory_balances where location_id = ? and lot_id = ? and status = 'AVAILABLE'",
                BigDecimal.class, location, lot);
    }

    JsonNode generate() throws Exception {
        return body(call(post("/api/v1/tasks/replenishment/generate").param("warehouseId", String.valueOf(wh)), null).andExpect(status().isOk()));
    }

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

    String login() throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", "admin", "password", "admin-test-pass"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }

    ResultActions call(MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("Authorization", "Bearer " + admin).header("Accept-Language", "vi");
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}

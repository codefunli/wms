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

/** Counting by pallet and by serial (design doc 8.10): whole pallets, misplaced pallets, found and missing serials. */
@IntegrationTest
class CountLpnSerialApiTest {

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
    long sto;
    long s1;
    long s2;
    long s3;
    long a;
    long b;
    long t;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        ea = data.uom();
        sto = zone("STORAGE", "STO");
        s1 = location(sto, "S1-" + n, 1);
        s2 = location(sto, "S2-" + n, 2);
        s3 = location(sto, "S3-" + n, 3);
        a = product("A", false);
        b = product("B", false);
        t = product("T", true);
    }

    @Test
    void palletsAndSerialsAreCountedAndTheBooksFollowWhatWasFound() throws Exception {
        stock(s1, a, 10);
        stock(s2, b, 5);
        stock(s1, t, 3);
        String p1 = lpn(s1, Map.of(a, 10));
        String p2 = lpn(s2, Map.of(b, 5)); // physically in S3
        String fresh = lpn(null, Map.of());
        for (String s : List.of("T1", "T2", "T3")) {
            serial(t, s, "IN_STOCK");
        }
        serial(t, "T9", "SHIPPED"); // came back without a document

        long id = body(call(post("/api/v1/cycle-counts"), Map.of("warehouseId", wh, "countType", "CYCLE", "zoneId", sto, "blind", false))
                .andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/cycle-counts/" + id + "/start"), null).andExpect(status().isOk());
        String base = "/api/v1/cycle-counts/" + id;

        // ---- S1: a pallet confirmed as labelled, serials one per unit
        JsonNode v1 = body(call(post(base + "/lpns"), Map.of("locationId", s1, "lpnCode", p1.toLowerCase(), "intact", true))
                .andExpect(status().isOk()));
        assertThat(v1.get("matches").asBoolean()).isTrue();
        assertThat(v1.get("moved").asBoolean()).isFalse();
        assertThat(line(id, s1, a).get("counted_qty")).isEqualTo(new BigDecimal("10.000"));
        call(post(base + "/lpns"), Map.of("locationId", s1, "lpnCode", fresh, "intact", true)).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(post(base + "/count"), Map.of("locationId", s1, "productId", t, "qty", 3, "serials", List.of("T1", "T2")))
                .andExpect(jsonPath("$.code").value("SERIAL_COUNT_MISMATCH"));
        call(post(base + "/count"), Map.of("locationId", s1, "productId", a, "qty", 1, "mode", "ADD", "serials", List.of("X1")))
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        call(post(base + "/count"), Map.of("locationId", s1, "productId", t, "qty", 3, "serials", List.of("t1", "T2", "T9")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.countedQty").value(3)).andExpect(jsonPath("$.diffQty").value(0));
        call(post(base + "/count"), Map.of("locationId", s1, "productId", t, "qty", 1, "mode", "ADD", "serials", List.of("T2")))
                .andExpect(jsonPath("$.code").value("SERIAL_ALREADY_COUNTED"));
        call(post(base + "/locations/" + s1 + "/close"), null).andExpect(status().isOk());

        // ---- S2 is empty: counted before the pallet turns up elsewhere
        call(post(base + "/locations/" + s2 + "/close"), null).andExpect(status().isOk());
        assertThat(line(id, s2, b).get("diff_qty")).isEqualTo(new BigDecimal("-5.000"));

        // ---- S3: the pallet the books put in S2 is moved on the books, so neither bin shows a difference
        JsonNode v2 = body(call(post(base + "/lpns"), Map.of("locationId", s3, "lpnCode", p2, "intact", true)).andExpect(status().isOk()));
        assertThat(v2.get("moved").asBoolean()).isTrue();
        assertThat(v2.get("bookLocationCode").asText()).isEqualTo("S2-" + n);
        assertThat(line(id, s2, b).get("diff_qty")).isEqualTo(new BigDecimal("0.000"));
        assertThat(line(id, s3, b).get("diff_qty")).isEqualTo(new BigDecimal("0.000"));
        assertThat(onHand(s3, b)).isEqualByComparingTo("5");
        assertThat(jdbc.queryForObject("select location_id from lpns where lpn_no = ?", Long.class, p2)).isEqualTo(s3);
        // Opened after all: 4 found, the second count replaces the first and the pallet holds what was found
        JsonNode v3 = body(call(post(base + "/lpns"), Map.of("locationId", s3, "lpnCode", p2, "intact", false,
                "items", List.of(Map.of("productId", b, "qty", 4)))).andExpect(status().isOk()));
        assertThat(v3.get("moved").asBoolean()).isTrue();
        assertThat(v3.get("matches").asBoolean()).isFalse();
        assertThat(line(id, s3, b).get("counted_qty")).isEqualTo(new BigDecimal("4.000"));
        assertThat(line(id, s3, b).get("diff_qty")).isEqualTo(new BigDecimal("-1.000"));
        assertThat(jdbc.queryForObject("select c.qty from lpn_contents c join lpns l on l.id = c.lpn_id where l.lpn_no = ?",
                BigDecimal.class, p2)).isEqualByComparingTo("4");
        call(post(base + "/locations/" + s3 + "/close"), null).andExpect(status().isOk());

        // ---- review: what the count changes besides quantities
        JsonNode review = body(call(post(base + "/submit"), Map.of()).andExpect(status().isOk()));
        review = body(call(get(base), null).andExpect(status().isOk()));
        assertThat(review.get("lpns")).hasSize(2);
        assertThat(review.get("serials")).hasSize(2);
        assertThat(finding(review, "T9").get("finding").asText()).isEqualTo("FOUND");
        assertThat(finding(review, "T9").get("bookStatus").asText()).isEqualTo("SHIPPED");
        assertThat(finding(review, "T3").get("finding").asText()).isEqualTo("MISSING");

        JsonNode done = body(call(post(base + "/complete"), Map.of("version", review.get("version").asLong())).andExpect(status().isOk()));
        assertThat(done.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(serialStatus("T9")).isEqualTo("IN_STOCK");
        assertThat(serialStatus("T3")).isEqualTo("MISSING");
        assertThat(serialStatus("T1")).isEqualTo("IN_STOCK");
        JsonNode after = body(call(get(base), null));
        assertThat(after.get("serials")).hasSize(2);
        assertThat(finding(after, "T3").get("finding").asText()).isEqualTo("MISSING");
        // The one real difference waits for approval
        assertThat(jdbc.queryForObject("select count(*) from stock_adjustments where cycle_count_id = ?", Integer.class, id)).isEqualTo(1);
    }

    @Test
    void serialsAreNotMissingWhileTheProductHasStockOutsideTheCount() throws Exception {
        long other = location(zone("STORAGE", "OTH"), "O1-" + n, 9);
        stock(s1, t, 1);
        stock(other, t, 1);
        serial(t, "U1", "IN_STOCK");
        serial(t, "U2", "IN_STOCK");
        long id = body(call(post("/api/v1/cycle-counts"), Map.of("warehouseId", wh, "countType", "CYCLE", "zoneId", sto, "blind", false))
                .andExpect(status().isCreated())).get("id").asLong();
        call(post("/api/v1/cycle-counts/" + id + "/start"), null).andExpect(status().isOk());
        String base = "/api/v1/cycle-counts/" + id;
        call(post(base + "/count"), Map.of("locationId", s1, "productId", t, "qty", 1, "serials", List.of("U1"))).andExpect(status().isOk());
        for (long bin : List.of(s1, s2, s3)) {
            call(post(base + "/locations/" + bin + "/close"), null).andExpect(status().isOk());
        }
        call(post(base + "/submit"), Map.of()).andExpect(status().isOk());
        JsonNode review = body(call(get(base), null));
        assertThat(review.get("serials")).isEmpty();
        call(post(base + "/complete"), Map.of("version", review.get("version").asLong())).andExpect(status().isOk());
        assertThat(serialStatus("U2")).isEqualTo("IN_STOCK");
    }

    // ---------- helpers

    JsonNode finding(JsonNode view, String serial) {
        for (JsonNode s : view.get("serials")) {
            if (s.get("serialNo").asText().equals(serial)) {
                return s;
            }
        }
        throw new AssertionError("no finding for " + serial);
    }

    Map<String, Object> line(long count, long location, long product) {
        return jdbc.queryForMap("select counted_qty, diff_qty from cycle_count_lines where cycle_count_id = ? and location_id = ? and product_id = ?",
                count, location, product);
    }

    String serialStatus(String serial) {
        return jdbc.queryForObject("select status from serial_numbers where product_id = ? and serial_no = ?", String.class, t, serial);
    }

    void serial(long product, String serial, String status) {
        jdbc.update("insert into serial_numbers (product_id, serial_no, status, warehouse_id) values (?, ?, ?, ?)", product, serial, status, wh);
    }

    String lpn(Long location, Map<Long, Integer> contents) {
        String no = "LP-" + n + "-" + jdbc.queryForObject("select count(*) + 1 from lpns", Long.class);
        long id = jdbc.queryForObject("insert into lpns (lpn_no, warehouse_id, location_id, status) values (?, ?, ?, ?) returning id", Long.class,
                no, wh, location, contents.isEmpty() ? "NEW" : "ACTIVE");
        contents.forEach((p, q) -> jdbc.update("insert into lpn_contents (lpn_id, product_id, qty) values (?, ?, ?)", id, p, q));
        return no;
    }

    void stock(long location, long product, int qty) {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', ?)",
                wh, location, product, qty);
    }

    BigDecimal onHand(long location, long product) {
        return jdbc.queryForObject("select coalesce(sum(qty_on_hand), 0) from inventory_balances where location_id = ? and product_id = ?",
                BigDecimal.class, location, product);
    }

    long product(String sku, boolean serial) {
        return jdbc.queryForObject("insert into products (owner_id, sku, name, base_uom_id, track_serial) values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?) returning id",
                Long.class, sku + "-" + n, "Hàng " + sku, ea, serial);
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

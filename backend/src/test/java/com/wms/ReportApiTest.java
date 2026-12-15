package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Reports and dashboard over ledger and documents written directly in SQL with controlled dates. */
@IntegrationTest
class ReportApiTest {

    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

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
    long pack;
    long a;
    long b;
    long adminId;
    final AtomicInteger seq = new AtomicInteger();
    final LocalDate today = LocalDate.now(ZONE);

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = login();
        n = data.tag.toUpperCase();
        wh = data.warehouse();
        ea = data.uom();
        adminId = data.adminId();
        long storage = jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, 'STORAGE') returning id", Long.class, wh, "S" + n);
        long staging = jdbc.queryForObject("insert into zones (warehouse_id, code, zone_type) values (?, ?, 'STAGING') returning id", Long.class, wh, "P" + n);
        bin = jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code) values (?, ?, ?) returning id", Long.class, wh, storage, "B-" + n);
        jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code) values (?, ?, ?) returning id", Long.class, wh, storage, "E-" + n);
        pack = jdbc.queryForObject("insert into locations (warehouse_id, zone_id, code) values (?, ?, ?) returning id", Long.class, wh, staging, "K-" + n);
        long cat = jdbc.queryForObject("insert into categories (code, name) values (?, ?) returning id", Long.class, "C" + n, "Sữa " + n);
        a = jdbc.queryForObject("insert into products (owner_id, sku, name, base_uom_id, category_id) values ((select id from owners where code = 'DEFAULT'), ?, 'Hàng A', ?, ?) returning id", Long.class, "A-" + n, ea, cat);
        b = jdbc.queryForObject("insert into products (owner_id, sku, name, base_uom_id) values ((select id from owners where code = 'DEFAULT'), ?, 'Hàng B', ?) returning id", Long.class, "B-" + n, ea);
    }

    @Test
    void stockMovementCountsOnlyFlowsAcrossTheWarehouseAndExports() throws Exception {
        txn("RECEIPT", a, null, bin, 100, -40);
        txn("RECEIPT", a, null, bin, 50, -5);
        txn("PICK", a, bin, pack, 30, -5);
        txn("SHIP", a, pack, null, 30, -5);
        txn("RETURN", a, null, bin, 5, -4);
        txn("ADJUST_OUT", a, bin, null, 2, -3);
        txn("RECEIPT", b, null, bin, 20, -2);
        txn("RECEIPT", b, null, bin, 7, 0);
        String period = "&fromDate=" + today.minusDays(10) + "&toDate=" + today.minusDays(1);

        JsonNode r = body(call(get("/api/v1/reports/stock-movement?warehouseId=" + wh + period)).andExpect(status().isOk()));
        assertThat(r.get("title").asText()).isEqualTo("Nhập – xuất – tồn");
        assertThat(r.get("columns").get(4).get("label").asText()).isEqualTo("Tồn đầu kỳ");
        assertThat(r.get("rows")).hasSize(2);
        JsonNode rowA = r.get("rows").get(0);
        assertThat(rowA.get(0).asText()).isEqualTo("A-" + n);
        // opening, received, returned, adjusted in, shipped, adjusted out, closing; the pick inside the warehouse is not a flow
        assertThat(nums(rowA, 4, 11)).containsExactly(100.0, 50.0, 5.0, 0.0, 30.0, 2.0, 123.0);
        assertThat(nums(r.get("rows").get(1), 4, 11)).containsExactly(0.0, 20.0, 0.0, 0.0, 0.0, 0.0, 20.0); // today's 7 is after the period
        assertThat(r.get("summary").get(6).get("value").asDouble()).isEqualTo(143.0);

        JsonNode byCat = body(call(get("/api/v1/reports/stock-movement?warehouseId=" + wh + period + "&groupBy=category")));
        assertThat(byCat.get("rows").get(0).get(0).asText()).isEqualTo("Sữa " + n);
        assertThat(byCat.get("rows").get(1).get(0).asText()).isEqualTo("(Chưa phân loại)");

        // English labels follow Accept-Language
        JsonNode en = body(mvc.perform(get("/api/v1/reports/stock-movement?warehouseId=" + wh + period)
                .header("Authorization", "Bearer " + admin).header("Accept-Language", "en")));
        assertThat(en.get("title").asText()).isEqualTo("Stock movement");

        byte[] xlsx = call(get("/api/v1/reports/stock-movement?format=xlsx&warehouseId=" + wh + period)).andExpect(status().isOk())
                .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sh = wb.getSheetAt(0);
            assertThat(sh.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Nhập – xuất – tồn");
            Row header = null;
            for (Row row : sh) {
                if (row.getCell(0) != null && "SKU".equals(row.getCell(0).toString())) {
                    header = row;
                }
            }
            assertThat(header).isNotNull();
            assertThat(header.getCell(10).getStringCellValue()).isEqualTo("Tồn cuối kỳ");
            Row first = sh.getRow(header.getRowNum() + 1);
            assertThat(first.getCell(10).getNumericCellValue()).isEqualTo(123.0);
        }
        byte[] pdf = call(get("/api/v1/reports/stock-movement?format=pdf&warehouseId=" + wh + period)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new PdfTextExtractor(new PdfReader(pdf)).getTextFromPage(1)).contains("A-" + n).contains("Tồn cuối kỳ");

        call(get("/api/v1/reports/stock-movement?warehouseId=" + wh + "&fromDate=" + today + "&toDate=" + today.minusDays(1)))
                .andExpect(status().isConflict());
        call(get("/api/v1/reports/nope?warehouseId=" + wh)).andExpect(status().isNotFound());
    }

    /** Two clients may share a SKU: the warehouse-wide report says whose each row is; one client's report does not need to. */
    @Test
    void reportOfEveryOwnerShowsTheOwnerColumn() throws Exception {
        long other = jdbc.queryForObject("insert into owners (code, name) values (?, ?) returning id", Long.class, "RO" + n, "Chủ hàng " + n);
        try {
            long a2 = jdbc.queryForObject("insert into products (owner_id, sku, name, base_uom_id) values (?, ?, 'Hàng A', ?) returning id",
                    Long.class, other, "A-" + n, ea);
            txn("RECEIPT", a, null, bin, 10, -2);
            txn("RECEIPT", a2, null, bin, 4, -2);
            JsonNode all = body(call(get("/api/v1/reports/stock-movement?warehouseId=" + wh)).andExpect(status().isOk()));
            assertThat(all.at("/columns/0/key").asText()).isEqualTo("owner");
            assertThat(all.at("/columns/0/label").asText()).isEqualTo("Chủ hàng");
            List<String> mine = new ArrayList<>();
            all.get("rows").forEach(r -> {
                if (r.get(1).asText().equals("A-" + n)) {
                    mine.add(r.get(0).asText() + "=" + r.get(11).asDouble());
                }
            });
            assertThat(mine).containsExactly("DEFAULT=10.0", "RO" + n + "=4.0");

            JsonNode one = body(call(get("/api/v1/reports/stock-movement?warehouseId=" + wh + "&ownerId=" + other)));
            assertThat(one.at("/columns/0/key").asText()).isEqualTo("sku");
            assertThat(one.get("rows")).hasSize(1);
            assertThat(one.at("/rows/0").size()).isEqualTo(11);
            byte[] pdf = call(get("/api/v1/reports/stock-movement?format=pdf&warehouseId=" + wh)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            assertThat(new PdfTextExtractor(new PdfReader(pdf)).getTextFromPage(1)).contains("Chủ hàng");
        } finally {
            jdbc.update("update owners set is_active = false where id = ?", other);
        }
    }

    @Test
    void accuracyOnTimeShippingAndProductivity() throws Exception {
        // Count: two lines, one exact, one 2 short of 10 → 50 % of lines, 90 % of quantity
        long count = jdbc.queryForObject("""
                insert into cycle_counts (count_no, warehouse_id, count_type, status, completed_at)
                values (?, ?, 'CYCLE', 'COMPLETED', ?) returning id""", Long.class, "KK-" + n, wh, ts(-1));
        jdbc.update("insert into cycle_count_lines (cycle_count_id, location_id, product_id, system_qty, counted_qty, diff_qty, status) values (?, ?, ?, 10, 10, 0, 'COUNTED')", count, bin, a);
        jdbc.update("insert into cycle_count_lines (cycle_count_id, location_id, product_id, system_qty, counted_qty, diff_qty, status) values (?, ?, ?, 10, 8, -2, 'COUNTED')", count, bin, b);
        JsonNode acc = body(call(get("/api/v1/reports/inventory-accuracy?warehouseId=" + wh)).andExpect(status().isOk()));
        assertThat(acc.get("rows")).hasSize(1);
        assertThat(nums(acc.get("rows").get(0), 3, 9)).containsExactly(2.0, 1.0, 50.0, 20.0, 2.0, 90.0);

        // Shipping: one on time, one late, one without a required date
        long customer = jdbc.queryForObject("insert into partners (owner_id, code, name, type) values ((select id from owners where code = 'DEFAULT'), ?, ?, 'CUSTOMER') returning id", Long.class, "K" + n, "Khách " + n);
        order("O1", customer, today.minusDays(2), -2, 10, 10);
        order("O2", customer, today.minusDays(5), -3, 10, 8);
        order("O3", customer, null, -1, 5, 5);
        // O4: one carton of 10 ordered, 10 pieces shipped (ordered_qty is in the order's unit, shipped_qty in base units)
        long carton = jdbc.queryForObject("insert into uoms (code, name) values (?, 'Thùng') returning id", Long.class, "T" + n);
        jdbc.update("insert into product_uoms (product_id, uom_id, conversion_factor) values (?, ?, 10)", a, carton);
        order("O4", customer, null, -1, 1, 10);
        jdbc.update("update outbound_order_lines set uom_id = ? where outbound_order_id = (select id from outbound_orders where order_no = ?)", carton, "O4-" + n);
        JsonNode ship = body(call(get("/api/v1/reports/on-time-shipping?warehouseId=" + wh)).andExpect(status().isOk()));
        JsonNode row = ship.get("rows").get(0);
        assertThat(row.get(0).asText()).isEqualTo("Khách " + n);
        assertThat(nums(row, 1, 9)).containsExactly(4.0, 2.0, 1.0, 1.0, 50.0, 35.0, 33.0, 94.3);

        // Productivity: two picks of 30 minutes each by admin → 1 hour, 2 tasks per hour
        task("PICK", -1, 30);
        task("PICK", -1, 30);
        task("PUTAWAY", -40, 10); // outside the default 30-day period
        JsonNode prod = body(call(get("/api/v1/reports/productivity?warehouseId=" + wh)).andExpect(status().isOk()));
        assertThat(prod.get("rows")).hasSize(1);
        assertThat(prod.get("rows").get(0).get(1).asText()).isEqualTo("Soạn hàng");
        assertThat(nums(prod.get("rows").get(0), 2, 7)).containsExactly(2.0, 6.0, 30.0, 1.0, 2.0);

        JsonNode catalog = body(call(get("/api/v1/reports")).andExpect(status().isOk()));
        assertThat(catalog).hasSize(7);
    }

    @Test
    void dashboardShowsStockSpaceAndTrend() throws Exception {
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 40)", wh, bin, a);
        txn("RECEIPT", a, null, bin, 40, 0);
        txn("SHIP", b, pack, null, 3, -1);
        call(get("/api/v1/dashboard/summary?warehouseId=" + wh)).andExpect(status().isOk())
                .andExpect(jsonPath("$.stock.skus").value(1))
                .andExpect(jsonPath("$.stock.onHand").value(40))
                .andExpect(jsonPath("$.occupancy.used").value(1))
                .andExpect(jsonPath("$.occupancy.total").value(2))
                .andExpect(jsonPath("$.occupancy.percent").value(50.0))
                .andExpect(jsonPath("$.inbound.receivedToday").value(40))
                .andExpect(jsonPath("$.trend.length()").value(14))
                .andExpect(jsonPath("$.trend[13].in").value(40))
                .andExpect(jsonPath("$.trend[12].out").value(3))
                .andExpect(jsonPath("$.openTasks.PICK").value(0));
    }

    // ---------- fixtures

    void txn(String type, long product, Long from, Long to, int qty, int dayOffset) {
        jdbc.update("""
                insert into inventory_transactions (txn_no, txn_type, warehouse_id, product_id, from_location_id, to_location_id, qty, performed_by, performed_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)""", "GD-" + n + "-" + seq.incrementAndGet(), type, wh, product, from, to, qty, adminId, ts(dayOffset));
    }

    void order(String no, long customer, LocalDate required, int shippedDayOffset, int ordered, int shipped) {
        long o = jdbc.queryForObject("insert into outbound_orders (owner_id, order_no, warehouse_id, customer_id, required_date, status) values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?, 'SHIPPED') returning id",
                Long.class, no + "-" + n, wh, customer, required);
        jdbc.update("insert into outbound_order_lines (outbound_order_id, line_no, product_id, uom_id, ordered_qty, shipped_qty) values (?, 1, ?, ?, ?, ?)",
                o, a, ea, ordered, shipped);
        long s = jdbc.queryForObject("insert into shipments (shipment_no, warehouse_id, status, shipped_at) values (?, ?, 'SHIPPED', ?) returning id",
                Long.class, "GH-" + no + "-" + n, wh, ts(shippedDayOffset));
        jdbc.update("insert into packages (package_no, outbound_order_id, shipment_id) values (?, ?, ?)", "TH-" + no + "-" + n, o, s);
    }

    void task(String type, int dayOffset, int minutes) {
        Timestamp done = ts(dayOffset);
        jdbc.update("""
                insert into tasks (task_no, warehouse_id, task_type, status, qty, done_qty, assigned_to, started_at, completed_at)
                values (?, ?, ?, 'DONE', 3, 3, ?, ?, ?)""", "TS-" + n + "-" + seq.incrementAndGet(), wh, type, adminId,
                new Timestamp(done.getTime() - minutes * 60_000L), done);
    }

    /** Noon of a business day relative to today, so the day is unambiguous in any server time zone. */
    Timestamp ts(int dayOffset) {
        return Timestamp.from(today.plusDays(dayOffset).atTime(12, 0).atZone(ZONE).toInstant());
    }

    static double[] nums(JsonNode row, int from, int to) {
        double[] out = new double[to - from];
        for (int i = from; i < to; i++) {
            out[i - from] = row.get(i).asDouble();
        }
        return out;
    }

    String login() throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", "admin", "password", "admin-test-pass"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }

    ResultActions call(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer " + admin).header("Accept-Language", "vi"));
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}

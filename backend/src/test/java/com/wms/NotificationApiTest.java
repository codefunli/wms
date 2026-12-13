package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.realtime.StockAlertJob;
import com.wms.task.service.TaskService;
import com.wms.inventory.domain.StockStatus;
import java.math.BigDecimal;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Personal notifications (SYS-05): who is told what, reading them, and the morning stock alerts. */
@IntegrationTest
class NotificationApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PasswordEncoder encoder;
    @Autowired
    TaskService tasks;
    @Autowired
    StockAlertJob alertJob;
    @Autowired
    PlatformTransactionManager txManager;

    TestData data;
    long wh;
    long keeperId;
    String admin;
    String keeper;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        wh = data.warehouse();
        String username = "kp" + data.tag.toLowerCase();
        keeperId = jdbc.queryForObject("""
                insert into users (username, password_hash, full_name) values (?, ?, 'Thủ kho thử') returning id""",
                Long.class, username, encoder.encode("Keeper-pass-1"));
        jdbc.update("insert into user_roles (user_id, role_id) select ?, id from roles where code = 'STOREKEEPER'", keeperId);
        jdbc.update("insert into user_warehouses (user_id, warehouse_id) values (?, ?)", keeperId, wh);
        admin = login("admin", "admin-test-pass");
        keeper = login(username, "Keeper-pass-1");
    }

    @Test
    void assigningATaskNotifiesTheAssigneeWhoReadsIt() throws Exception {
        long zone = data.zone(wh);
        long bin = data.location(wh, zone, "N-" + data.tag);
        long product = data.product(false);
        long taskId = new TransactionTemplate(txManager).execute(s -> tasks.createPutaway(wh, product, null,
                StockStatus.AVAILABLE, bin, BigDecimal.ONE, "TEST", 1L).getId());
        long version = body(call(admin, get("/api/v1/tasks/" + taskId), null)).get("version").asLong();
        call(admin, post("/api/v1/tasks/" + taskId + "/assign"), Map.of("userId", keeperId, "version", version))
                .andExpect(status().isOk());

        JsonNode page = body(call(keeper, get("/api/v1/notifications"), null).andExpect(status().isOk()));
        assertThat(page.get("unread").asInt()).isEqualTo(1);
        JsonNode n = page.get("items").get(0);
        assertThat(n.get("code").asText()).isEqualTo("TASK_ASSIGNED");
        assertThat(n.get("params").get("taskType").asText()).isEqualTo("PUTAWAY");
        assertThat(n.get("link").asText()).isEqualTo("/pda/tasks/" + taskId);

        // Somebody else's notification cannot be touched
        call(admin, post("/api/v1/notifications/" + n.get("id").asLong() + "/read"), null).andExpect(status().isNotFound());
        assertThat(body(call(keeper, post("/api/v1/notifications/" + n.get("id").asLong() + "/read"), null)).get("unread").asInt()).isZero();
        assertThat(body(call(keeper, get("/api/v1/notifications?unreadOnly=true"), null)).get("items")).isEmpty();
    }

    @Test
    void adjustmentsAskApproversAndTellTheAuthorTheOutcome() throws Exception {
        long zone = data.zone(wh);
        long bin = data.location(wh, zone, "A-" + data.tag);
        long product = data.product(false);
        int adminUnread = unread(admin);
        Map<String, Object> req = Map.of("warehouseId", wh, "reasonCode", "FOUND",
                "lines", List.of(Map.of("locationId", bin, "productId", product, "qtyAfter", 5)));
        long id = body(call(keeper, post("/api/v1/stock-adjustments"), req).andExpect(status().isCreated())).get("id").asLong();
        call(keeper, post("/api/v1/stock-adjustments/" + id + "/submit"), null).andExpect(status().isOk());

        // The approver (admin) is told; the author is not told about their own submission
        assertThat(unread(admin)).isEqualTo(adminUnread + 1);
        JsonNode pending = body(call(admin, get("/api/v1/notifications?limit=1"), null)).get("items").get(0);
        assertThat(pending.get("code").asText()).isEqualTo("ADJUSTMENT_PENDING");
        assertThat(pending.get("link").asText()).isEqualTo("/inventory/adjustments/" + id);
        assertThat(unread(keeper)).isZero();

        call(admin, post("/api/v1/stock-adjustments/" + id + "/approve"), null).andExpect(status().isOk());
        JsonNode done = body(call(keeper, get("/api/v1/notifications"), null)).get("items").get(0);
        assertThat(done.get("code").asText()).isEqualTo("ADJUSTMENT_APPROVED");

        call(admin, post("/api/v1/notifications/read-all"), null).andExpect(status().isOk());
        assertThat(unread(admin)).isZero();
    }

    @Test
    void morningAlertsReachInventoryViewers() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        // Products are shared by every test, so other tests' low-stock products may already count here
        Map<String, Integer> before = tx.execute(s -> alertJob.runFor(wh));
        int lowBefore = before.getOrDefault("LOW_STOCK", 0);
        int unreadBefore = unread(keeper);
        assertThat(unreadBefore).isEqualTo(before.isEmpty() ? 0 : 1);

        long zone = data.zone(wh);
        long bin = data.location(wh, zone, "L-" + data.tag);
        long product = data.product(false);
        jdbc.update("update products set min_stock = 50 where id = ?", product);
        jdbc.update("insert into inventory_balances (warehouse_id, location_id, product_id, status, qty_on_hand) values (?, ?, ?, 'AVAILABLE', 3)",
                wh, bin, product);
        Map<String, Integer> counts = tx.execute(s -> alertJob.runFor(wh));
        assertThat(counts).containsEntry("LOW_STOCK", lowBefore + 1);
        assertThat(unread(keeper)).isEqualTo(unreadBefore + 1);
        JsonNode n = body(call(keeper, get("/api/v1/notifications"), null)).get("items").get(0);
        assertThat(n.get("code").asText()).isEqualTo("STOCK_ALERTS");
        assertThat(n.get("params").get("LOW_STOCK").asInt()).isEqualTo(lowBefore + 1);
    }

    int unread(String token) throws Exception {
        return body(call(token, get("/api/v1/notifications?limit=1"), null)).get("unread").asInt();
    }

    String login(String username, String password) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }

    ResultActions call(String token, MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("Authorization", "Bearer " + token);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }
}

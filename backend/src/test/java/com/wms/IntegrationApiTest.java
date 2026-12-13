package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.wms.common.tx.TxRetry;
import com.wms.integration.RateLimiter;
import com.wms.integration.WebhookDispatcher;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.service.DocRef;
import com.wms.inventory.service.InventoryService;
import com.wms.inventory.service.StockKey;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Integration API and webhooks (SYS-06): API keys, idempotent document pushes, stock, signed deliveries. */
@IntegrationTest
class IntegrationApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    WebhookDispatcher dispatcher;
    @Autowired
    InventoryService inventory;
    @Autowired
    TxRetry tx;

    record Received(String event, String signature, String body) {
    }

    TestData data;
    long wh;
    long other;
    String whCode;
    String admin;
    long clientId;
    String apiKey;
    String sku;
    long product;
    long bin;
    HttpServer server;
    @Autowired
    RateLimiter rateLimiter;
    final List<Received> received = new CopyOnWriteArrayList<>();
    final AtomicInteger answer = new AtomicInteger(200);

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        wh = data.warehouse();
        other = data.warehouse();
        whCode = jdbc.queryForObject("select code from warehouses where id = ?", String.class, wh);
        product = data.product(false);
        sku = jdbc.queryForObject("select sku from products where id = ?", String.class, product);
        bin = data.location(wh, data.zone(wh), "I-" + data.tag);
        admin = login();
        JsonNode created = body(call(admin, post("/api/v1/api-clients"), Map.of("code", "ERP" + data.tag.replace("_", ""),
                "name", "ERP thử", "scopes", List.of("inbound:write", "outbound:write", "inventory:read"),
                "warehouseIds", List.of(wh))).andExpect(status().isCreated()));
        clientId = created.get("client").get("id").asLong();
        apiKey = created.get("apiKey").asText();
        assertThat(apiKey).startsWith(created.get("client").get("keyPrefix").asText());

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", ex -> {
            byte[] b = ex.getRequestBody().readAllBytes();
            received.add(new Received(ex.getRequestHeaders().getFirst("X-WMS-Event"),
                    ex.getRequestHeaders().getFirst("X-WMS-Signature"), new String(b, StandardCharsets.UTF_8)));
            ex.sendResponseHeaders(answer.get(), -1);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        SecurityContextHolder.clearContext();
    }

    @Test
    void keysAuthenticateOnlyTheIntegrationApiWithinTheirWarehouses() throws Exception {
        mvc.perform(get("/api/v1/integrations/inventory").param("warehouseCode", whCode)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/integrations/inventory").param("warehouseCode", whCode).header("X-API-Key", "wms_WRONGKEY_xxxxxxxxxxxxxxxxxxxx"))
                .andExpect(status().isUnauthorized());
        // A user's token has no integration scopes
        call(admin, get("/api/v1/integrations/inventory?warehouseCode=" + whCode), null).andExpect(status().isForbidden());
        // ...and an API key is no user session
        mvc.perform(get("/api/v1/tasks").header("X-API-Key", apiKey)).andExpect(status().isUnauthorized());
        key(get("/api/v1/integrations/inventory?warehouseCode=" + whCode)).andExpect(status().isOk());
        String otherCode = jdbc.queryForObject("select code from warehouses where id = ?", String.class, other);
        key(get("/api/v1/integrations/inventory?warehouseCode=" + otherCode)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CODE_NOT_FOUND"));

        // The service account cannot sign in and is not listed among users
        String username = "api." + body(call(admin, get("/api/v1/api-clients/" + clientId), null)).get("code").asText().toLowerCase();
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", username, "password", "!")))).andExpect(status().isUnauthorized());
        assertThat(body(call(admin, get("/api/v1/users?q=" + username), null)).get("content")).isEmpty();

        // Deactivated (or rotated) keys stop working at once
        long version = body(call(admin, get("/api/v1/api-clients/" + clientId), null)).get("version").asLong();
        JsonNode rotated = body(call(admin, post("/api/v1/api-clients/" + clientId + "/rotate-key"), Map.of("version", version)));
        key(get("/api/v1/integrations/inventory?warehouseCode=" + whCode)).andExpect(status().isUnauthorized());
        apiKey = rotated.get("apiKey").asText();
        key(get("/api/v1/integrations/inventory?warehouseCode=" + whCode)).andExpect(status().isOk());
    }

    @Test
    void inboundPushesAreIdempotentByExternalRef() throws Exception {
        Map<String, Object> order = Map.of("warehouseCode", whCode, "externalRef", "PO-" + data.tag,
                "lines", List.of(Map.of("sku", sku, "qty", 10)));
        JsonNode first = body(key(post("/api/v1/integrations/inbound-orders"), order).andExpect(status().isCreated()));
        assertThat(first.get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(first.get("created").asBoolean()).isTrue();
        // A resend after a timeout is accepted without a second order
        JsonNode again = body(key(post("/api/v1/integrations/inbound-orders"), order).andExpect(status().isOk()));
        assertThat(again.get("id").asLong()).isEqualTo(first.get("id").asLong());
        assertThat(again.get("changed").asBoolean()).isFalse();
        // A changed document is refused once the warehouse has it
        key(post("/api/v1/integrations/inbound-orders"), Map.of("warehouseCode", whCode, "externalRef", "PO-" + data.tag,
                "lines", List.of(Map.of("sku", sku, "qty", 12)))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EXTERNAL_REF_LOCKED"));
        key(post("/api/v1/integrations/inbound-orders"), Map.of("warehouseCode", whCode, "externalRef", "PO2-" + data.tag,
                "lines", List.of(Map.of("sku", "NO-SUCH-SKU", "qty", 1)))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CODE_NOT_FOUND"));

        JsonNode st = body(key(get("/api/v1/integrations/inbound-orders/PO-" + data.tag + "?warehouseCode=" + whCode)));
        assertThat(st.get("lines").get(0).get("sku").asText()).isEqualTo(sku);
        // Created by the client's service account
        String creator = jdbc.queryForObject("select u.username from inbound_orders o join users u on u.id = o.created_by where o.id = ?",
                String.class, first.get("id").asLong());
        assertThat(creator).startsWith("api.");

        assertThat(body(key(post("/api/v1/integrations/inbound-orders/PO-" + data.tag + "/cancel?warehouseCode=" + whCode), null))
                .get("status").asText()).isEqualTo("CANCELLED");
        // After a cancel the same reference starts a new document
        JsonNode fresh = body(key(post("/api/v1/integrations/inbound-orders"), order).andExpect(status().isCreated()));
        assertThat(fresh.get("id").asLong()).isNotEqualTo(first.get("id").asLong());
    }

    @Test
    void stockAndOrderEventsReachSubscribedWebhooksSigned() throws Exception {
        JsonNode hook = body(call(admin, post("/api/v1/webhooks"), Map.of("clientId", clientId,
                "url", "http://127.0.0.1:" + server.getAddress().getPort() + "/hook",
                "events", List.of("inventory.changed", "outbound.cancelled"))).andExpect(status().isCreated()));
        long hookId = hook.get("webhook").get("id").asLong();
        String secret = hook.get("secret").asText();

        TestData.signIn(data.adminId(), true);
        tx.run(() -> inventory.receive(new StockKey(wh, bin, product, null, StockStatus.AVAILABLE), new BigDecimal("40"),
                TxnType.RECEIPT, DocRef.NONE));
        SecurityContextHolder.clearContext();
        JsonNode stock = body(key(get("/api/v1/integrations/inventory?warehouseCode=" + whCode + "&sku=" + sku)));
        assertThat(stock.get("items").get(0).get("available").decimalValue()).isEqualByComparingTo("40");

        Map<String, Object> order = Map.of("warehouseCode", whCode, "externalRef", "SO-" + data.tag,
                "shipTo", Map.of("name", "Khách lẻ", "address", "Hà Nội"), "lines", List.of(Map.of("sku", sku, "qty", 3)));
        key(post("/api/v1/integrations/outbound-orders"), order).andExpect(status().isCreated());
        key(post("/api/v1/integrations/outbound-orders/SO-" + data.tag + "/cancel?warehouseCode=" + whCode), null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));

        dispatcher.dispatchDue();
        assertThat(received).extracting(Received::event).containsExactly("inventory.changed", "outbound.cancelled");
        Received stockEvent = received.get(0);
        JsonNode payload = json.readTree(stockEvent.body());
        assertThat(payload.get("warehouseCode").asText()).isEqualTo(whCode);
        assertThat(payload.get("data").get("items").get(0).get("onHand").decimalValue()).isEqualByComparingTo("40");
        // Receivers check X-WMS-Signature: t=<unix time>,v1=HMAC-SHA256(secret, "t.body")
        String[] sig = stockEvent.signature().split(",");
        long ts = Long.parseLong(sig[0].substring(2));
        assertThat(sig[1]).isEqualTo("v1=" + WebhookDispatcher.sign(secret, ts, stockEvent.body()));
        assertThat(json.readTree(received.get(1).body()).get("data").get("externalRef").asText()).isEqualTo("SO-" + data.tag);

        // A failing receiver is retried later; the log shows why, and it can be resent by hand
        answer.set(500);
        call(admin, post("/api/v1/webhooks/" + hookId + "/test"), null).andExpect(status().isOk());
        dispatcher.dispatchDue();
        JsonNode failed = body(call(admin, get("/api/v1/webhooks/" + hookId + "/deliveries?status=FAILED"), null)).get("content").get(0);
        assertThat(failed.get("event").asText()).isEqualTo("ping");
        assertThat(failed.get("attempts").asInt()).isEqualTo(1);
        assertThat(failed.get("responseCode").asInt()).isEqualTo(500);
        answer.set(204);
        call(admin, post("/api/v1/webhook-deliveries/" + failed.get("id").asLong() + "/retry"), null).andExpect(status().isNoContent());
        dispatcher.dispatchDue();
        assertThat(received).hasSize(4);
        assertThat(body(call(admin, get("/api/v1/webhooks/" + hookId), null)).get("pending").asLong()).isZero();
    }

    @Test
    void requestsAboveTheClientLimitAreRefusedUntilTheWindowSlides() throws Exception {
        long version = body(call(admin, get("/api/v1/api-clients/" + clientId), null)).get("version").asLong();
        call(admin, put("/api/v1/api-clients/" + clientId), Map.of("code", "ERP" + data.tag.replace("_", ""), "name", "ERP thử",
                "scopes", List.of("inventory:read"), "warehouseIds", List.of(wh), "rateLimitPerMinute", 3, "version", version))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rateLimitPerMinute").value(3));
        ((RateLimiter.Memory) rateLimiter).clear();
        for (int i = 0; i < 3; i++) {
            key(get("/api/v1/integrations/inventory").param("warehouseCode", whCode)).andExpect(status().isOk())
                    .andExpect(header().string("X-RateLimit-Limit", "3"))
                    .andExpect(header().string("X-RateLimit-Remaining", String.valueOf(2 - i)));
        }
        key(get("/api/v1/integrations/inventory").param("warehouseCode", whCode))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(header().exists("Retry-After"));
        // Refused calls are not counted, and the user API is never limited by a client's budget
        call(admin, get("/api/v1/api-clients/" + clientId), null).andExpect(status().isOk());

        // The window slides: a minute later only part of the previous minute still counts
        RateLimiter.Memory m = new RateLimiter.Memory();
        java.time.Instant t0 = java.time.Instant.parse("2026-01-01T00:00:00Z");
        for (int i = 0; i < 4; i++) {
            m.acquire(1, 4, t0.plusSeconds(50));
        }
        assertThat(m.acquire(1, 4, t0.plusSeconds(55)).allowed()).isFalse();
        // At 0:01:30 the 4 calls of minute 0 weigh 2, so 2 more fit
        assertThat(m.acquire(1, 4, t0.plusSeconds(90)).allowed()).isTrue();
        assertThat(m.acquire(1, 4, t0.plusSeconds(90)).allowed()).isTrue();
        RateLimiter.Decision refused = m.acquire(1, 4, t0.plusSeconds(90));
        assertThat(refused.allowed()).isFalse();
        assertThat(refused.retryAfterSeconds()).isBetween(1L, 30L);
    }

    @Test
    void webhookUrlsMustBeValid() throws Exception {
        call(admin, post("/api/v1/webhooks"), Map.of("clientId", clientId, "url", "ftp://example.com/x",
                "events", List.of("inventory.changed"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEBHOOK_URL_INVALID"));
    }

    String login() throws Exception {
        String b = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", "admin", "password", "admin-test-pass"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(b).get("accessToken").asText();
    }

    ResultActions key(MockHttpServletRequestBuilder req) throws Exception {
        return key(req, null);
    }

    ResultActions key(MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("X-API-Key", apiKey);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    ResultActions call(String token, MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("Authorization", "Bearer " + token);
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

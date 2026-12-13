package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.wms.realtime.NotificationService;
import com.wms.realtime.push.WebPushCrypto;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Web Push (design doc 8.28): a local HTTP server plays the browser's push service, decrypts what it receives as
 * a browser would (RFC 8291) and checks the VAPID signature (RFC 8292).
 */
@IntegrationTest
class WebPushApiTest {

    record Received(String path, Map<String, String> headers, byte[] body) {
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    NotificationService notifications;
    @Autowired
    TransactionTemplate tx;

    HttpServer server;
    final LinkedBlockingQueue<Received> inbox = new LinkedBlockingQueue<>();
    String admin;
    String base;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            byte[] body = ex.getRequestBody().readAllBytes();
            Map<String, String> h = new java.util.HashMap<>();
            ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(), v.get(0)));
            inbox.add(new Received(ex.getRequestURI().getPath(), h, body));
            // "gone" plays an expired subscription
            ex.sendResponseHeaders(ex.getRequestURI().getPath().contains("gone") ? 410 : 201, -1);
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        admin = login();
        jdbc.update("delete from push_subscriptions");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        jdbc.update("update users set locale = 'vi' where username = 'admin'");
    }

    @Test
    void notificationsArePushedEncryptedAndSignedAndExpiredSubscriptionsRemoved() throws Exception {
        String serverKey = body(call(get("/api/v1/push/public-key"), null)).get("publicKey").asText();
        assertThat(Base64.getUrlDecoder().decode(serverKey)).hasSize(65);
        // Stored once: the same key again
        assertThat(body(call(get("/api/v1/push/public-key"), null)).get("publicKey").asText()).isEqualTo(serverKey);

        KeyPair browser = WebPushCrypto.newKeyPair();
        byte[] auth = new byte[16];
        new java.security.SecureRandom().nextBytes(auth);
        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
        String p256dh = b64.encodeToString(WebPushCrypto.encode(browser.getPublic()));
        call(post("/api/v1/push/subscriptions"), Map.of("endpoint", base + "/send/one", "p256dh", p256dh, "auth", "short"))
                .andExpect(jsonPath("$.code").value("PUSH_SUBSCRIPTION_INVALID"));
        call(post("/api/v1/push/subscriptions"), Map.of("endpoint", base + "/send/one", "p256dh", p256dh, "auth", b64.encodeToString(auth),
                "codes", List.of("NOPE"))).andExpect(jsonPath("$.code").value("PUSH_SUBSCRIPTION_INVALID"));
        call(post("/api/v1/push/subscriptions"), Map.of("endpoint", base + "/send/one", "p256dh", p256dh, "auth", b64.encodeToString(auth)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.codes.length()").value(6));

        // Test notification: decrypted and verified as a browser and its push service would
        call(post("/api/v1/push/test"), null).andExpect(jsonPath("$.devices").value(1));
        Received r = inbox.poll(10, TimeUnit.SECONDS);
        assertThat(r).isNotNull();
        assertThat(r.headers()).containsEntry("content-encoding", "aes128gcm").containsKey("ttl");
        verifyVapid(r.headers().get("authorization"), serverKey, base);
        JsonNode msg = json.readTree(decrypt(r.body(), browser, auth));
        assertThat(msg.get("body").asText()).isEqualTo("Thông báo đẩy đang hoạt động trên máy này.");
        assertThat(msg.get("link").asText()).isEqualTo("/pda");

        // A real notification, in the user's language, only after commit
        jdbc.update("update users set locale = 'en' where username = 'admin'");
        Long me = jdbc.queryForObject("select id from users where username = 'admin'", Long.class);
        tx.executeWithoutResult(s -> notifications.notify(me, null, NotificationService.TASK_ASSIGNED,
                Map.of("taskNo", "TS-1", "taskType", "PUTAWAY"), "/pda/tasks/1"));
        JsonNode task = json.readTree(decrypt(inbox.poll(10, TimeUnit.SECONDS).body(), browser, auth));
        assertThat(task.get("title").asText()).isEqualTo("New task");
        assertThat(task.get("body").asText()).isEqualTo("You were assigned Putaway task TS-1");
        assertThat(task.get("link").asText()).isEqualTo("/pda/tasks/1");
        // Rolled back: nothing sent
        tx.executeWithoutResult(s -> {
            notifications.notify(me, null, NotificationService.TASK_ASSIGNED, Map.of("taskNo", "TS-2", "taskType", "PICK"), "/pda/tasks/2");
            s.setRollbackOnly();
        });
        // A device that only wants stock alerts does not get task notifications
        call(post("/api/v1/push/subscriptions"), Map.of("endpoint", base + "/send/one", "p256dh", p256dh, "auth", b64.encodeToString(auth),
                "codes", List.of("STOCK_ALERTS"))).andExpect(jsonPath("$.codes[0]").value("STOCK_ALERTS"));
        tx.executeWithoutResult(s -> notifications.notify(me, null, NotificationService.TASK_ASSIGNED,
                Map.of("taskNo", "TS-3", "taskType", "PICK"), "/pda/tasks/3"));
        assertThat(inbox.poll(2, TimeUnit.SECONDS)).isNull();

        // The push service says the subscription is gone: it is removed
        call(post("/api/v1/push/subscriptions"), Map.of("endpoint", base + "/send/gone", "p256dh", p256dh, "auth", b64.encodeToString(auth)))
                .andExpect(status().isOk());
        call(post("/api/v1/push/test"), null).andExpect(jsonPath("$.devices").value(2));
        inbox.poll(10, TimeUnit.SECONDS);
        inbox.poll(10, TimeUnit.SECONDS);
        for (int i = 0; i < 50 && jdbc.queryForObject("select count(*) from push_subscriptions", Integer.class) > 1; i++) {
            Thread.sleep(100);
        }
        call(get("/api/v1/push/subscriptions"), null).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].endpoint").value(base + "/send/one"));

        call(delete("/api/v1/push/subscriptions?endpoint=" + base + "/send/one"), null).andExpect(status().isNoContent());
        call(get("/api/v1/push/subscriptions"), null).andExpect(jsonPath("$.length()").value(0));
    }

    /** What the browser does with a push message (RFC 8291 / RFC 8188, one record). */
    static byte[] decrypt(byte[] body, KeyPair browser, byte[] auth) throws Exception {
        ByteBuffer in = ByteBuffer.wrap(body);
        byte[] salt = new byte[16];
        in.get(salt);
        assertThat(in.getInt()).isEqualTo(4096);
        byte[] asPublic = new byte[in.get()];
        in.get(asPublic);
        byte[] cipher = new byte[in.remaining()];
        in.get(cipher);
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(browser.getPrivate());
        ka.doPhase(WebPushCrypto.publicKey(asPublic), true);
        byte[][] keys = WebPushCrypto.contentKeys(ka.generateSecret(), auth, salt, WebPushCrypto.encode(browser.getPublic()), asPublic);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keys[0], "AES"), new GCMParameterSpec(128, keys[1]));
        byte[] plain = c.doFinal(cipher);
        assertThat(plain[plain.length - 1]).isEqualTo((byte) 2);
        return Arrays.copyOf(plain, plain.length - 1);
    }

    /** What the push service does with the Authorization header (RFC 8292). */
    void verifyVapid(String header, String serverKey, String audience) throws Exception {
        assertThat(header).startsWith("vapid t=").contains(", k=" + serverKey);
        String jwt = header.substring("vapid t=".length(), header.indexOf(", k="));
        String[] parts = jwt.split("\\.");
        JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(parts[1]));
        assertThat(claims.get("aud").asText()).isEqualTo(audience);
        assertThat(claims.get("exp").asLong()).isGreaterThan(System.currentTimeMillis() / 1000);
        Signature s = Signature.getInstance("SHA256withECDSAinP1363Format");
        s.initVerify(WebPushCrypto.publicKey(Base64.getUrlDecoder().decode(serverKey)));
        s.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(s.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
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
        return mvc.perform(req);
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}

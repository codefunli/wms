package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.inventory.domain.StockStatus;
import com.wms.task.service.TaskService;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/** STOMP over a real WebSocket: token on CONNECT, subscription checks, task broadcasts, personal queue (SYS-05). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY)
class RealtimeWebSocketTest {

    @LocalServerPort
    int port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    PasswordEncoder encoder;
    @Autowired
    TaskService tasks;
    @Autowired
    PlatformTransactionManager txManager;

    WebSocketStompClient client;
    TestData data;
    long wh;
    long other;
    long keeperId;
    String admin;
    String keeper;

    @BeforeEach
    void setUp() throws Exception {
        client = new WebSocketStompClient(new StandardWebSocketClient());
        // The server sends application/json; a String converter would silently drop those frames
        client.setMessageConverter(new org.springframework.messaging.converter.MappingJackson2MessageConverter());
        data = new TestData(jdbc);
        wh = data.warehouse();
        other = data.warehouse();
        String username = "ws" + data.tag.toLowerCase();
        keeperId = jdbc.queryForObject("insert into users (username, password_hash, full_name) values (?, ?, 'WS') returning id",
                Long.class, username, encoder.encode("Keeper-pass-1"));
        jdbc.update("insert into user_roles (user_id, role_id) select ?, id from roles where code = 'STOREKEEPER'", keeperId);
        jdbc.update("insert into user_warehouses (user_id, warehouse_id) values (?, ?)", keeperId, wh);
        admin = login("admin", "admin-test-pass");
        keeper = login(username, "Keeper-pass-1");
    }

    @AfterEach
    void tearDown() {
        client.stop();
    }

    @Test
    void connectNeedsAValidToken() {
        assertThatThrownBy(() -> connect("not-a-token")).isNotNull();
    }

    @Test
    void taskChangesAreBroadcastAndAssignmentsReachTheAssignee() throws Exception {
        StompSession session = connect(keeper);
        BlockingQueue<String> taskEvents = subscribe(session, "/topic/warehouses/" + wh + "/tasks");
        BlockingQueue<String> mine = subscribe(session, "/user/queue/notifications");

        long zone = data.zone(wh);
        long bin = data.location(wh, zone, "W-" + data.tag);
        long product = data.product(false);
        long taskId = new TransactionTemplate(txManager).execute(s -> tasks.createPutaway(wh, product, null,
                StockStatus.AVAILABLE, bin, BigDecimal.ONE, "TEST", 1L).getId());
        JsonNode created = json.readTree(taskEvents.poll(5, TimeUnit.SECONDS));
        assertThat(created.get("type").asText()).isEqualTo("TASKS_CHANGED");
        assertThat(created.get("taskIds").get(0).asLong()).isEqualTo(taskId);

        long version = json.readTree(http("GET", "/api/v1/tasks/" + taskId, admin, null)).get("version").asLong();
        http("POST", "/api/v1/tasks/" + taskId + "/assign", admin, Map.of("userId", keeperId, "version", version));
        assertThat(json.readTree(taskEvents.poll(5, TimeUnit.SECONDS)).get("taskIds").get(0).asLong()).isEqualTo(taskId);
        JsonNode note = json.readTree(mine.poll(5, TimeUnit.SECONDS));
        assertThat(note.get("code").asText()).isEqualTo("TASK_ASSIGNED");
        assertThat(note.get("id").asLong()).isPositive();
    }

    @Test
    void aWarehouseTheUserCannotAccessIsRefused() throws Exception {
        StompSession session = connect(keeper);
        subscribe(session, "/topic/warehouses/" + other + "/tasks");
        // The broker answers a refused SUBSCRIBE with an ERROR frame and closes the session
        for (int i = 0; i < 50 && session.isConnected(); i++) {
            Thread.sleep(100);
        }
        assertThat(session.isConnected()).isFalse();
    }

    StompSession connect(String token) throws Exception {
        StompHeaders connect = new StompHeaders();
        connect.add("Authorization", "Bearer " + token);
        return client.connectAsync(URI.create("ws://localhost:" + port + "/ws"), new WebSocketHttpHeaders(), connect,
                new StompSessionHandlerAdapter() { }).get(5, TimeUnit.SECONDS);
    }

    BlockingQueue<String> subscribe(StompSession session, String destination) throws InterruptedException {
        BlockingQueue<String> q = new LinkedBlockingQueue<>();
        session.subscribe(destination, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return JsonNode.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                q.add(((JsonNode) payload).toString());
            }
        });
        // SUBSCRIBE is asynchronous; give the broker a moment to register it before anything is sent
        Thread.sleep(300);
        return q;
    }

    String login(String username, String password) throws Exception {
        String body = http("POST", "/api/v1/auth/login", null, Map.of("username", username, "password", password));
        return json.readTree(body).get("accessToken").asText();
    }

    String http(String method, String path, String token, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> res = HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as(path + " " + res.body()).isLessThan(300);
        return res.body();
    }
}

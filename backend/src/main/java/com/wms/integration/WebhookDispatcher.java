package com.wms.integration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends queued webhook deliveries (design doc 8.23). Rows are claimed with SKIP LOCKED and a short lease, so several
 * backend instances never send the same row at once, and the HTTP call runs outside any transaction. A failure is
 * retried after 1 min, 5 min, 15 min, 1 h, 3 h, 6 h, 12 h and 24 h; then the delivery is DEAD and can be resent by hand.
 * Delivery is at least once: receivers drop repeats by the event id.
 */
@Component
public class WebhookDispatcher {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);
    static final List<Duration> RETRIES = List.of(Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(15),
            Duration.ofHours(1), Duration.ofHours(3), Duration.ofHours(6), Duration.ofHours(12), Duration.ofHours(24));
    private static final int BATCH = 20;
    private static final Duration LEASE = Duration.ofMinutes(2);

    record Due(long id, long webhookId, String event, String eventId, String url, String secret, String payload, int attempts) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final WebhookUrlPolicy urls;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public WebhookDispatcher(JdbcTemplate jdbc, PlatformTransactionManager txManager, WebhookUrlPolicy urls) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.urls = urls;
    }

    @Scheduled(fixedDelayString = "${wms.webhooks.poll-ms:5000}", initialDelay = 10_000)
    public void run() {
        try {
            while (dispatchDue() == BATCH) {
                // a full batch: there may be more waiting
            }
        } catch (RuntimeException e) {
            log.error("Webhook dispatch failed", e);
        }
    }

    /** Sends one batch of due deliveries; returns how many were attempted. */
    public int dispatchDue() {
        List<Due> due = tx.execute(s -> {
            List<Due> rows = jdbc.query("""
                    select d.id, d.webhook_id, d.event, d.event_id::text, w.url, w.secret, d.payload::text, d.attempts
                    from webhook_deliveries d join webhooks w on w.id = d.webhook_id
                    where d.status in ('PENDING', 'FAILED') and d.next_attempt_at <= now() and w.is_active
                    order by d.next_attempt_at, d.id limit ? for update of d skip locked""",
                    (rs, i) -> new Due(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getString(7), rs.getInt(8)), BATCH);
            for (Due d : rows) {
                jdbc.update("update webhook_deliveries set next_attempt_at = ? where id = ?",
                        Timestamp.from(Instant.now().plus(LEASE)), d.id());
            }
            return rows;
        });
        for (Due d : due) {
            send(d);
        }
        return due.size();
    }

    void send(Due d) {
        Integer code = null;
        String error = null;
        try {
            URI uri = urls.check(d.url());
            long ts = Instant.now().getEpochSecond();
            HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "WMS-Webhooks/1.0")
                    .header("X-WMS-Event", d.event())
                    .header("X-WMS-Event-Id", d.eventId())
                    .header("X-WMS-Delivery", String.valueOf(d.id()))
                    .header("X-WMS-Signature", "t=" + ts + ",v1=" + sign(d.secret(), ts, d.payload()))
                    .POST(HttpRequest.BodyPublishers.ofString(d.payload(), StandardCharsets.UTF_8)).build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            code = res.statusCode();
            if (code < 200 || code >= 300) {
                String body = res.body() == null ? "" : res.body();
                error = "HTTP " + code + (body.isBlank() ? "" : ": " + body.substring(0, Math.min(200, body.length())));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = "Interrupted";
        } catch (Exception e) {
            error = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        }
        record(d, code, error);
    }

    private void record(Due d, Integer code, String error) {
        int attempts = d.attempts() + 1;
        String status;
        Instant next = Instant.now();
        if (error == null) {
            status = "SUCCEEDED";
        } else if (attempts > RETRIES.size()) {
            status = "DEAD";
        } else {
            status = "FAILED";
            next = next.plus(RETRIES.get(attempts - 1));
        }
        jdbc.update("""
                update webhook_deliveries set status = ?, attempts = ?, last_attempt_at = now(), next_attempt_at = ?,
                       response_code = ?, last_error = ?, updated_at = now() where id = ?""",
                status, attempts, Timestamp.from(next), code, error == null ? null : error.substring(0, Math.min(500, error.length())),
                d.id());
    }

    /** Hex HMAC-SHA256 of "timestamp.body", the same scheme as common payment providers. */
    public static String sign(String secret, long timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Finished deliveries are kept 30 days for the delivery log. */
    @Scheduled(cron = "0 55 2 * * *", zone = "Asia/Ho_Chi_Minh")
    public void cleanUp() {
        jdbc.update("delete from webhook_deliveries where status in ('SUCCEEDED', 'DEAD') and created_at < now() - interval '30 days'");
    }
}

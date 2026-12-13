package com.wms.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.web.PageResponse;
import com.wms.common.web.Versions;
import com.wms.integration.IntegrationDtos.DeliveryView;
import com.wms.integration.IntegrationDtos.WebhookRequest;
import com.wms.integration.IntegrationDtos.WebhookView;
import com.wms.integration.IntegrationDtos.WebhookWithSecret;
import com.wms.system.service.AuditService;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Webhook endpoints of API clients and their delivery log (design doc 8.23). */
@Service
public class WebhookService {

    private final JdbcTemplate jdbc;
    private final WebhookUrlPolicy urls;
    private final WebhookOutbox outbox;
    private final AuditService audit;
    private final ObjectMapper json;
    private final SecureRandom random = new SecureRandom();

    public WebhookService(JdbcTemplate jdbc, WebhookUrlPolicy urls, WebhookOutbox outbox, AuditService audit, ObjectMapper json) {
        this.jdbc = jdbc;
        this.urls = urls;
        this.outbox = outbox;
        this.audit = audit;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<WebhookView> list(Long clientId) {
        return jdbc.queryForList("select id from webhooks where (?::bigint is null or client_id = ?) order by client_id, id",
                Long.class, clientId, clientId).stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public WebhookView get(Long id) {
        return view(id);
    }

    @Transactional
    public WebhookWithSecret create(WebhookRequest req) {
        client(req.clientId());
        String secret = newSecret();
        Long id = jdbc.queryForObject("""
                insert into webhooks (client_id, url, events, secret, description, is_active, created_by)
                values (?, ?, ?, ?, ?, ?, ?) returning id""", Long.class, req.clientId(), urls.check(req.url()).toString(),
                events(req.events()), secret, blankToNull(req.description()), req.active() == null || req.active(),
                CurrentUser.idOrNull());
        WebhookView v = view(id);
        audit.log("CREATE", "WEBHOOK", id, null, v);
        return new WebhookWithSecret(v, secret);
    }

    @Transactional
    public WebhookView update(Long id, WebhookRequest req) {
        WebhookView before = locked(id, req.version());
        jdbc.update("""
                update webhooks set url = ?, events = ?, description = ?, is_active = ?, version = version + 1,
                       updated_at = now(), updated_by = ? where id = ?""", urls.check(req.url()).toString(),
                events(req.events()), blankToNull(req.description()), req.active() == null || req.active(),
                CurrentUser.idOrNull(), id);
        WebhookView after = view(id);
        audit.log("UPDATE", "WEBHOOK", id, before, after);
        return after;
    }

    @Transactional
    public void delete(Long id, Long version) {
        WebhookView before = locked(id, version);
        jdbc.update("delete from webhooks where id = ?", id);
        audit.log("DELETE", "WEBHOOK", id, before, null);
    }

    @Transactional
    public WebhookWithSecret rotateSecret(Long id, Long version) {
        locked(id, version);
        String secret = newSecret();
        jdbc.update("update webhooks set secret = ?, version = version + 1, updated_at = now(), updated_by = ? where id = ?",
                secret, CurrentUser.idOrNull(), id);
        audit.log("WEBHOOK_SECRET_ROTATE", "WEBHOOK", id, null, null);
        return new WebhookWithSecret(view(id), secret);
    }

    /** Queues a ping; the dispatcher sends it within seconds. */
    @Transactional
    public long test(Long id) {
        view(id);
        return outbox.ping(id);
    }

    @Transactional(readOnly = true)
    public PageResponse<DeliveryView> deliveries(Long webhookId, String status, int page, int size) {
        view(webhookId);
        List<Object> args = new ArrayList<>(List.of(webhookId));
        String where = " where webhook_id = ?";
        if (status != null && !status.isBlank()) {
            where += " and status = ?";
            args.add(status);
        }
        long total = jdbc.queryForObject("select count(*) from webhook_deliveries" + where, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        List<DeliveryView> items = jdbc.query("""
                select id, webhook_id, event, event_id::text, status, attempts, created_at, next_attempt_at, last_attempt_at,
                       response_code, last_error, payload::text from webhook_deliveries""" + where + " order by id desc limit ? offset ?",
                (rs, i) -> new DeliveryView(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getInt(6), instant(rs.getTimestamp(7)), instant(rs.getTimestamp(8)), instant(rs.getTimestamp(9)),
                        (Integer) rs.getObject(10), rs.getString(11), parse(rs.getString(12))), args.toArray());
        return new PageResponse<>(items, page, size, total, (int) ((total + size - 1) / size));
    }

    /** Sends a failed or dead delivery again now, with the same event id; the retry schedule starts over. */
    @Transactional
    public void retry(Long deliveryId) {
        int n = jdbc.update("""
                update webhook_deliveries set status = 'PENDING', attempts = 0, next_attempt_at = now(), updated_at = now()
                where id = ? and status in ('FAILED', 'DEAD')""", deliveryId);
        if (n == 0) {
            Integer exists = jdbc.queryForObject("select count(*) from webhook_deliveries where id = ?", Integer.class, deliveryId);
            if (exists == 0) {
                throw ApiException.notFound("webhookDelivery", deliveryId);
            }
            throw new ApiException(ErrorCode.INVALID_STATE, "SUCCEEDED / PENDING");
        }
    }

    private WebhookView locked(Long id, Long version) {
        List<Long> v = jdbc.queryForList("select version from webhooks where id = ? for update", Long.class, id);
        if (v.isEmpty()) {
            throw ApiException.notFound("webhook", id);
        }
        Versions.check(version, v.get(0));
        return view(id);
    }

    private WebhookView view(Long id) {
        List<WebhookView> rows = jdbc.query("""
                select w.id, w.client_id, c.code, w.url, w.events, w.description, w.is_active, w.created_at, w.version,
                       (select count(*) from webhook_deliveries d where d.webhook_id = w.id and d.status in ('PENDING', 'FAILED')),
                       (select count(*) from webhook_deliveries d where d.webhook_id = w.id and d.status = 'DEAD'),
                       (select max(d.last_attempt_at) from webhook_deliveries d where d.webhook_id = w.id and d.status = 'SUCCEEDED')
                from webhooks w join api_clients c on c.id = w.client_id where w.id = ?""",
                (rs, i) -> new WebhookView(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        List.of(rs.getString(5).split(",")), rs.getString(6), rs.getBoolean(7), instant(rs.getTimestamp(8)),
                        rs.getLong(9), rs.getLong(10), rs.getLong(11), instant(rs.getTimestamp(12))), id);
        if (rows.isEmpty()) {
            throw ApiException.notFound("webhook", id);
        }
        return rows.get(0);
    }

    private void client(Long clientId) {
        if (jdbc.queryForObject("select count(*) from api_clients where id = ?", Integer.class, clientId) == 0) {
            throw ApiException.notFound("apiClient", clientId);
        }
    }

    private static String events(List<String> requested) {
        LinkedHashSet<String> s = new LinkedHashSet<>();
        for (String e : requested) {
            String v = e == null ? "" : e.trim();
            if (!IntegrationDtos.EVENTS.contains(v)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, 1);
            }
            s.add(v);
        }
        return String.join(",", s);
    }

    private String newSecret() {
        byte[] b = new byte[24];
        random.nextBytes(b);
        return "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private Object parse(String s) {
        try {
            return json.readValue(s, Map.class);
        } catch (Exception e) {
            return s;
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}

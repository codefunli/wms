package com.wms.integration;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.auth.service.CurrentUser;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes webhook deliveries in the transaction of the change itself (outbox): an event is sent if and only if the
 * change commits, and a crash between commit and sending loses nothing. WebhookDispatcher sends them later.
 */
@Component
public class WebhookOutbox {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public WebhookOutbox(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Active webhooks subscribed to the event whose client may see the warehouse. */
    public List<Long> subscribers(String event, Long warehouseId) {
        return jdbc.queryForList("""
                select w.id from webhooks w join api_clients c on c.id = w.client_id
                where w.is_active and c.is_active and (',' || replace(w.events, ' ', '') || ',') like ?
                  and exists (select 1 from user_warehouses uw where uw.user_id = c.user_id and uw.warehouse_id = ?)
                order by w.id""", Long.class, "%," + event + ",%", warehouseId);
    }

    /** Queues one event for every subscriber; returns how many deliveries were queued. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int publish(String event, Long warehouseId, Object data) {
        List<Long> hooks = subscribers(event, warehouseId);
        if (hooks.isEmpty()) {
            return 0;
        }
        String warehouseCode = jdbc.queryForObject("select code from warehouses where id = ?", String.class, warehouseId);
        UUID eventId = UUID.randomUUID();
        String payload = envelope(eventId, event, warehouseCode, data);
        for (Long hook : hooks) {
            insert(hook, event, eventId, warehouseId, payload);
        }
        return hooks.size();
    }

    /** A "ping" to one webhook, from the Send test button. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long ping(Long webhookId) {
        UUID eventId = UUID.randomUUID();
        return insert(webhookId, "ping", eventId, null, envelope(eventId, "ping", null, Map.of("message", "Test event from WMS")));
    }

    private long insert(Long webhookId, String event, UUID eventId, Long warehouseId, String payload) {
        return jdbc.queryForObject("""
                insert into webhook_deliveries (webhook_id, event, event_id, warehouse_id, payload, created_by)
                values (?, ?, ?, ?, ?::jsonb, ?) returning id""", Long.class,
                webhookId, event, eventId, warehouseId, payload, CurrentUser.idOrNull());
    }

    private String envelope(UUID eventId, String event, String warehouseCode, Object data) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", eventId.toString());
        m.put("event", event);
        m.put("occurredAt", Instant.now().toString());
        if (warehouseCode != null) {
            m.put("warehouseCode", warehouseCode);
        }
        m.put("data", data);
        try {
            return json.writeValueAsString(m);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}

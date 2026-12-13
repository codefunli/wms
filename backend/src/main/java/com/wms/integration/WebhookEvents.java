package com.wms.integration;

import com.wms.inbound.service.InboundReceivedEvent;
import com.wms.inventory.service.StockChangedEvent;
import com.wms.outbound.service.OutboundOrderEvent;
import jakarta.persistence.EntityManager;
import java.util.Map;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Turns business events into webhook deliveries, inside the transaction of the change (outbox). The payload is built
 * only when someone subscribes, so systems without integrations pay one small query per event.
 */
@Component
public class WebhookEvents {

    private final WebhookOutbox outbox;
    private final IntegrationOrderService documents;
    private final JdbcTemplate jdbc;
    private final EntityManager em;

    public WebhookEvents(WebhookOutbox outbox, IntegrationOrderService documents, JdbcTemplate jdbc, EntityManager em) {
        this.em = em;
        this.outbox = outbox;
        this.documents = documents;
        this.jdbc = jdbc;
    }

    @EventListener
    public void onInboundReceived(InboundReceivedEvent e) {
        Long wh = jdbc.queryForObject("select warehouse_id from inbound_orders where id = ?", Long.class, e.orderId());
        if (!outbox.subscribers("inbound.received", wh).isEmpty()) {
            // The payload is read with SQL: write pending entity changes (the new status) first
            em.flush();
            outbox.publish("inbound.received", wh, documents.inboundStatus(e.orderId()));
        }
    }

    @EventListener
    public void onOutbound(OutboundOrderEvent e) {
        String event = e.kind() == OutboundOrderEvent.Kind.SHIPPED ? "outbound.shipped" : "outbound.cancelled";
        Long wh = jdbc.queryForObject("select warehouse_id from outbound_orders where id = ?", Long.class, e.orderId());
        if (!outbox.subscribers(event, wh).isEmpty()) {
            em.flush();
            outbox.publish(event, wh, documents.outboundStatus(e.orderId()));
        }
    }

    /** One event per warehouse and transaction, with the new totals of every product that moved. */
    @EventListener
    public void onStockChanged(StockChangedEvent e) {
        e.productsByWarehouse().forEach((wh, products) -> {
            if (!outbox.subscribers("inventory.changed", wh).isEmpty()) {
                outbox.publish("inventory.changed", wh, Map.of("items", documents.stockOf(wh, products)));
            }
        });
    }
}

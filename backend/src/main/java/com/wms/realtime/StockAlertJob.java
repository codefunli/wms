package com.wms.realtime;

import com.wms.inventory.service.StockAlertService;
import com.wms.inventory.service.StockAlertService.AlertType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Morning stock alerts (design doc 8.12): per warehouse, how many products are below minimum and how many lots expire
 * soon. Screens listening on /topic/warehouses/{id}/alerts refresh; people with INVENTORY_VIEW get one notification.
 * A warehouse with nothing to report sends nothing.
 */
@Component
public class StockAlertJob {

    private static final Logger log = LoggerFactory.getLogger(StockAlertJob.class);

    private final StockAlertService alerts;
    private final NotificationService notifications;
    private final RealtimePublisher publisher;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public StockAlertJob(StockAlertService alerts, NotificationService notifications, RealtimePublisher publisher,
                         JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.alerts = alerts;
        this.notifications = notifications;
        this.publisher = publisher;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    @Scheduled(cron = "${wms.alerts.cron:0 0 7 * * *}", zone = "Asia/Ho_Chi_Minh")
    public void run() {
        for (Long wh : jdbc.queryForList("select id from warehouses where is_active order by id", Long.class)) {
            try {
                tx.executeWithoutResult(s -> runFor(wh));
            } catch (RuntimeException e) {
                log.error("Stock alerts for warehouse {} failed", wh, e);
            }
        }
    }

    /** Returns the counts sent (empty when there was nothing to report). */
    public Map<String, Integer> runFor(Long warehouseId) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (AlertType type : List.of(AlertType.LOW_STOCK, AlertType.EXPIRING)) {
            int n = alerts.alerts(warehouseId, type, null).size();
            if (n > 0) {
                counts.put(type.name(), n);
            }
        }
        if (counts.isEmpty()) {
            return counts;
        }
        publisher.alerts(warehouseId, counts);
        Map<String, Object> params = new LinkedHashMap<>(counts);
        params.put("warehouse", jdbc.queryForObject("select code from warehouses where id = ?", String.class, warehouseId));
        notifications.notifyPermission(warehouseId, "INVENTORY_VIEW", NotificationService.STOCK_ALERTS, params,
                "/inventory/stock?tab=alerts");
        return counts;
    }
}

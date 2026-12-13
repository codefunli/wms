package com.wms.common.jobs;

import com.wms.auth.service.RefreshTokenService;
import com.wms.integration.WebhookDispatcher;
import com.wms.inventory.service.AbcService;
import com.wms.realtime.StockAlertJob;
import java.time.Duration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The clock-driven jobs, each run by one backend only (design doc 8.30). Pollers that are safe on every backend stay
 * where they are: webhook delivery takes its rows with SKIP LOCKED, replenishment locks each warehouse.
 */
@Component
public class ScheduledJobs {

    private static final Duration AT_LEAST = Duration.ofMinutes(5);

    private final JobLock lock;
    private final AbcService abc;
    private final StockAlertJob alerts;
    private final RefreshTokenService tokens;
    private final WebhookDispatcher webhooks;

    public ScheduledJobs(JobLock lock, AbcService abc, StockAlertJob alerts, RefreshTokenService tokens, WebhookDispatcher webhooks) {
        this.lock = lock;
        this.abc = abc;
        this.alerts = alerts;
        this.tokens = tokens;
        this.webhooks = webhooks;
    }

    /** Nightly ABC classification (design doc 8.4). */
    @Scheduled(cron = "${wms.abc.cron:0 30 1 * * *}", zone = "Asia/Ho_Chi_Minh")
    public void abc() {
        lock.runOnce("abc", AT_LEAST, Duration.ofHours(2), abc::recalculateAll);
    }

    /** Morning stock alerts (design doc 8.12): one notification per user, not one per backend. */
    @Scheduled(cron = "${wms.alerts.cron:0 0 7 * * *}", zone = "Asia/Ho_Chi_Minh")
    public void stockAlerts() {
        lock.runOnce("stockAlerts", AT_LEAST, Duration.ofMinutes(30), alerts::run);
    }

    @Scheduled(cron = "0 45 2 * * *", zone = "Asia/Ho_Chi_Minh")
    public void refreshTokens() {
        lock.runOnce("refreshTokenCleanUp", AT_LEAST, Duration.ofMinutes(30), tokens::cleanUp);
    }

    @Scheduled(cron = "0 55 2 * * *", zone = "Asia/Ho_Chi_Minh")
    public void webhookDeliveries() {
        lock.runOnce("webhookCleanUp", AT_LEAST, Duration.ofMinutes(30), webhooks::cleanUp);
    }
}

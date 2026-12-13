package com.wms.realtime;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Sends realtime messages only after the transaction commits, so a screen never refreshes before the data it would
 * read is visible, and a rolled-back change sends nothing. Task changes of one transaction are folded into one
 * message per warehouse. Messages carry codes and ids; screens reload what they show (design doc 9.8).
 */
@Component
public class RealtimePublisher {

    private static final Logger log = LoggerFactory.getLogger(RealtimePublisher.class);
    private static final Object TASKS_KEY = new Object();

    private final SimpMessagingTemplate broker;

    public RealtimePublisher(SimpMessagingTemplate broker) {
        this.broker = broker;
    }

    /** A task was created or changed status / assignee in this warehouse. */
    @SuppressWarnings("unchecked")
    public void taskChanged(Long warehouseId, Long taskId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            sendTasks(Map.of(warehouseId, Set.of(taskId)));
            return;
        }
        Map<Long, Set<Long>> pending = (Map<Long, Set<Long>>) TransactionSynchronizationManager.getResource(TASKS_KEY);
        if (pending == null) {
            Map<Long, Set<Long>> created = new LinkedHashMap<>();
            TransactionSynchronizationManager.bindResource(TASKS_KEY, created);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(TASKS_KEY);
                    if (status == STATUS_COMMITTED) {
                        sendTasks(created);
                    }
                }
            });
            pending = created;
        }
        pending.computeIfAbsent(warehouseId, k -> new LinkedHashSet<>()).add(taskId);
    }

    /** Stock alert counts of a warehouse (daily job, design doc 8.12). */
    public void alerts(Long warehouseId, Map<String, Integer> counts) {
        afterCommit(() -> send("/topic/warehouses/" + warehouseId + "/alerts", Map.of("type", "ALERTS", "counts", counts)));
    }

    /** A personal notification (already stored) for one user. */
    public void toUser(Long userId, Object payload) {
        afterCommit(() -> {
            try {
                broker.convertAndSendToUser(String.valueOf(userId), "/queue/notifications", payload);
            } catch (RuntimeException e) {
                log.warn("Realtime notification to user {} failed: {}", userId, e.toString());
            }
        });
    }

    private void sendTasks(Map<Long, Set<Long>> byWarehouse) {
        byWarehouse.forEach((wh, ids) ->
                send("/topic/warehouses/" + wh + "/tasks", Map.of("type", "TASKS_CHANGED", "taskIds", ids)));
    }

    private void send(String destination, Object payload) {
        try {
            broker.convertAndSend(destination, payload);
        } catch (RuntimeException e) {
            // Realtime is a convenience: screens also poll, so a failed push must never break the business action
            log.warn("Realtime message to {} failed: {}", destination, e.toString());
        }
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}

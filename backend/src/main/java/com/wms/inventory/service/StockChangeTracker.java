package com.wms.inventory.service;

import jakarta.persistence.EntityManager;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Collects the (warehouse, product) pairs touched by InventoryService and announces them once before commit. */
@Component
public class StockChangeTracker {

    private static final Object KEY = new Object();

    private final ApplicationEventPublisher events;
    private final EntityManager em;

    public StockChangeTracker(ApplicationEventPublisher events, EntityManager em) {
        this.events = events;
        this.em = em;
    }

    @SuppressWarnings("unchecked")
    public void touched(Long warehouseId, Long productId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        Map<Long, Set<Long>> pending = (Map<Long, Set<Long>>) TransactionSynchronizationManager.getResource(KEY);
        if (pending == null) {
            Map<Long, Set<Long>> created = new LinkedHashMap<>();
            TransactionSynchronizationManager.bindResource(KEY, created);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    // Balances are JPA entities: write them out so listeners querying with SQL see the final numbers
                    em.flush();
                    events.publishEvent(new StockChangedEvent(created));
                }

                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(KEY);
                }
            });
            pending = created;
        }
        pending.computeIfAbsent(warehouseId, k -> new LinkedHashSet<>()).add(productId);
    }
}

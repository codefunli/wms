package com.wms.inventory.service;

import java.util.Map;
import java.util.Set;

/**
 * Products whose stock changed in the transaction that is about to commit, per warehouse. Published once, just before
 * commit, so listeners read the final quantities and can still write in the same transaction (webhook outbox).
 */
public record StockChangedEvent(Map<Long, Set<Long>> productsByWarehouse) {
}

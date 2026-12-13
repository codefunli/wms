package com.wms.inventory.service;

import com.wms.inventory.domain.StockStatus;

/** Identifies one inventory_balances row: (warehouse, location, product, lot or null, status). */
public record StockKey(Long warehouseId, Long locationId, Long productId, Long lotId, StockStatus status) {

    public StockKey withLocation(Long newLocationId) {
        return new StockKey(warehouseId, newLocationId, productId, lotId, status);
    }

    public StockKey withStatus(StockStatus newStatus) {
        return new StockKey(warehouseId, locationId, productId, lotId, newStatus);
    }
}

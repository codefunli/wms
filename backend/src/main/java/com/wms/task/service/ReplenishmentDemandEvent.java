package com.wms.task.service;

/**
 * Published when stock may have been drawn down from pick faces (a wave or order was released), so replenishment
 * checks the warehouse after the commit without the publishing module depending on it (design doc 8.11).
 */
public record ReplenishmentDemandEvent(Long warehouseId) {
}

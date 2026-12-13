package com.wms.inventory.domain;

/**
 * Where a serialised unit is in its life (design doc 8.25). Kept by SerialService, not a generated entity.
 * MISSING: not found by a count that covered all the product's stock; accepted again when it turns up (design doc 8.10).
 * PICKED: taken from the bin for an order line (scanned at picking, setting outbound.serialAtPick), not packed yet.
 */
public enum SerialStatus {
    IN_STOCK,
    PICKED,
    PACKED,
    SHIPPED,
    IN_RETURN,
    SCRAPPED,
    RETURNED_TO_VENDOR,
    MISSING
}

package com.wms.inventory.domain;

/** Where a serialised unit is in its life (design doc 8.25). Kept by SerialService, not a generated entity. */
public enum SerialStatus {
    IN_STOCK,
    PACKED,
    SHIPPED,
    IN_RETURN,
    SCRAPPED,
    RETURNED_TO_VENDOR
}

package com.wms.inventory.domain;

/**
 * License plate state (design doc 8.26). Kept by LpnService, not a generated entity.
 * SHIPPED: the pallet left as a whole on a shipment; its label went with it and is not used again.
 */
public enum LpnStatus {
    NEW,
    ACTIVE,
    EMPTY,
    SHIPPED
}

package com.wms.outbound.domain;

/**
 * Order in which stock is taken when allocating an outbound line (design doc 8.5).
 * FEFO: earliest expiry first. FIFO: earliest receipt first. LIFO: latest receipt first.
 */
public enum AllocationStrategy {
    FEFO,
    FIFO,
    LIFO
}

package com.wms.outbound.service;

/**
 * Published inside the transaction when an outbound order ships or is cancelled, so documents built on top of it
 * (warehouse transfers) can follow without the outbound module knowing about them.
 */
public record OutboundOrderEvent(Long orderId, Kind kind) {

    public enum Kind { SHIPPED, CANCELLED }
}

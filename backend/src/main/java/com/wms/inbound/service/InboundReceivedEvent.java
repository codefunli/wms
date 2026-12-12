package com.wms.inbound.service;

/** Published inside the transaction when an inbound order is fully received or closed with a shortage. */
public record InboundReceivedEvent(Long orderId) {
}

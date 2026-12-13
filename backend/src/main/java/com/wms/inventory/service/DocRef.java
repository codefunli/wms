package com.wms.inventory.service;

/** The business document behind a stock movement, copied onto the ledger row. All fields are optional. */
public record DocRef(String refType, Long refId, Long refLineId, String reasonCode) {

    public static final DocRef NONE = new DocRef(null, null, null, null);

    public static DocRef reason(String reasonCode) {
        return new DocRef(null, null, null, reasonCode);
    }
}

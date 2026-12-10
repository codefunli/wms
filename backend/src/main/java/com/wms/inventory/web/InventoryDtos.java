package com.wms.inventory.web;

import com.wms.inventory.domain.InventoryTransaction;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** Request and response bodies of /api/v1/inventory. Quantities are always in the product's base unit. */
public final class InventoryDtos {

    private InventoryDtos() {
    }

    /** One balance row with the codes the UI needs, so the list needs no extra lookups. */
    public record BalanceView(Long id, Long warehouseId, Long locationId, String locationCode, Long productId,
                              String sku, String productName, Long lotId, String lotNo, LocalDate expiryDate,
                              StockStatus status, BigDecimal qtyOnHand, BigDecimal qtyReserved, BigDecimal qtyAvailable) {
    }

    /** Stock per product: available counts only AVAILABLE status minus reservations. */
    public record ProductSummary(Long productId, String sku, String productName, BigDecimal qtyOnHand,
                                 BigDecimal qtyReserved, BigDecimal qtyAvailable, Long locationCount) {
    }

    public record TxnView(Long id, String txnNo, TxnType txnType, Long warehouseId, Long productId, String sku,
                          Long lotId, String lotNo, Long fromLocationId, String fromLocationCode, Long toLocationId,
                          String toLocationCode, StockStatus fromStatus, StockStatus toStatus, BigDecimal qty,
                          String refType, Long refId, Long refLineId, String reasonCode, Long performedBy,
                          Instant performedAt) {
    }

    /** Moves free (unreserved) stock between two locations of one warehouse. */
    public record MoveRequest(@NotNull Long warehouseId,
                              @NotNull Long productId,
                              Long lotId,
                              @NotNull Long fromLocationId,
                              @NotNull Long toLocationId,
                              StockStatus status,
                              @NotNull @Positive BigDecimal qty,
                              @Size(max = 50) String reasonCode) {
    }

    /** Changes the status of free stock at one location, e.g. AVAILABLE to QUARANTINE. */
    public record StatusChangeRequest(@NotNull Long warehouseId,
                                      @NotNull Long locationId,
                                      @NotNull Long productId,
                                      Long lotId,
                                      @NotNull StockStatus fromStatus,
                                      @NotNull StockStatus toStatus,
                                      @NotNull @Positive BigDecimal qty,
                                      @Size(max = 50) String reasonCode) {
    }

    public record TxnResponse(Long id, String txnNo, TxnType txnType, BigDecimal qty, Instant performedAt) {
        public static TxnResponse of(InventoryTransaction t) {
            return new TxnResponse(t.getId(), t.getTxnNo(), t.getTxnType(), t.getQty(), t.getPerformedAt());
        }
    }
}

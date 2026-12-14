package com.wms.inventory.web;

import com.wms.inventory.domain.TransferOrderStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Warehouse transfer requests and views (design doc 8.21, INV-04). */
public final class TransferDtos {

    private TransferDtos() {
    }

    public record WarehouseRef(Long id, String code, String name) {
    }

    public record LineRequest(@NotNull Long productId, @NotNull Long uomId, @NotNull @Positive BigDecimal qty) {
    }

    /** ownerId may be left out: it is then the owner of the lines' products. */
    public record TransferRequest(@NotNull Long fromWarehouseId,
                                  Long ownerId,
                                  @NotNull Long toWarehouseId,
                                  LocalDate requiredDate,
                                  String note,
                                  Long version,
                                  @NotEmpty @Valid List<LineRequest> lines) {
    }

    public record TransferSummary(Long id, String transferNo, Long fromWarehouseId, String fromWarehouseCode,
                                  Long toWarehouseId, String toWarehouseCode, TransferOrderStatus status,
                                  LocalDate requiredDate, int lineCount, String outboundOrderNo, String inboundOrderNo,
                                  Instant shippedAt, Instant receivedAt, Instant createdAt, Long ownerId, String ownerCode) {
    }

    /**
     * Quantities are in base units except {@code qty}, which is in the line's unit. In transit is what left the source
     * and has not been received yet; once the transfer is completed, the same difference is the transit loss.
     */
    public record LineView(Long id, Integer lineNo, Long productId, String sku, String productName, Long uomId,
                           String uomCode, BigDecimal qty, BigDecimal baseQty, BigDecimal shippedQty,
                           BigDecimal receivedQty, BigDecimal inTransitQty, BigDecimal lostQty) {
    }

    public record TransferView(Long id, String transferNo, Long fromWarehouseId, String fromWarehouseCode,
                               String fromWarehouseName, Long toWarehouseId, String toWarehouseCode,
                               String toWarehouseName, TransferOrderStatus status, LocalDate requiredDate, String note,
                               Long outboundOrderId, String outboundOrderNo, String outboundStatus,
                               Long inboundOrderId, String inboundOrderNo, String inboundStatus,
                               Instant shippedAt, Instant receivedAt, Instant createdAt, Long version,
                               List<LineView> lines, List<String> allowedActions, Long ownerId, String ownerCode) {
    }
}

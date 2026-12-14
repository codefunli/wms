package com.wms.inbound.web;

import com.wms.inbound.domain.InboundOrderStatus;
import com.wms.inbound.domain.InboundOrderType;
import com.wms.inbound.domain.QcStatus;
import com.wms.inbound.domain.ReceiptStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Request and response bodies of /api/v1/inbound-orders and /api/v1/receipts.
 * Order lines keep expectedQty in the unit the user chose; receivedQty and every receipt quantity are in base units.
 */
public final class InboundDtos {

    private InboundDtos() {
    }

    public record OrderLineRequest(@NotNull Long productId,
                                   @NotNull Long uomId,
                                   @NotNull @Positive BigDecimal expectedQty,
                                   @Size(max = 64) String lotNo,
                                   LocalDate expiryDate) {
    }

    /** ownerId may be left out: it is then the owner of the lines' products (or the only owner). */
    public record OrderRequest(@NotNull Long warehouseId,
                               Long ownerId,
                               Long supplierId,
                               InboundOrderType orderType,
                               @Size(max = 64) String externalRef,
                               LocalDate expectedDate,
                               String note,
                               Long version,
                               @NotEmpty @Valid List<OrderLineRequest> lines) {
    }

    public record OrderLineView(Long id, Integer lineNo, Long productId, String sku, String productName, Long uomId,
                                String uomCode, BigDecimal conversionFactor, BigDecimal expectedQty,
                                BigDecimal expectedBaseQty, BigDecimal receivedQty, BigDecimal remainingQty,
                                String lotNo, LocalDate expiryDate) {
    }

    public record OrderView(Long id, String orderNo, InboundOrderStatus status, Long version, Long warehouseId,
                            String warehouseCode, Long supplierId, String supplierName, InboundOrderType orderType, String externalRef, LocalDate expectedDate,
                            String note, Instant createdAt, List<OrderLineView> lines, List<String> allowedActions, Long ownerId, String ownerCode) {
    }

    /** progressPercent = received / expected over all lines, in base units. */
    public record OrderSummary(Long id, String orderNo, InboundOrderStatus status, InboundOrderType orderType,
                               Long warehouseId, String warehouseCode, Long supplierId, String supplierName,
                               String externalRef, LocalDate expectedDate, Instant createdAt, int lineCount,
                               int progressPercent, Long ownerId, String ownerCode) {
    }

    public record DockView(Long id, String code, String zoneCode) {
    }

    public record StartReceiptRequest(@NotNull Long dockLocationId) {
    }

    /**
     * One scan on the PDA: qty is in the scanned unit and includes damagedQty. With a GS1-128 barcode, lot, expiry
     * and qty (AI 37) may be left out: they are taken from the barcode.
     */
    public record ScanRequest(@NotBlank @Size(max = 120) String barcode,
                              @Positive BigDecimal qty,
                              @Size(max = 64) String lotNo,
                              LocalDate mfgDate,
                              LocalDate expiryDate,
                              @DecimalMin("0") BigDecimal damagedQty,
                              @Size(max = 500) List<@Size(max = 64) String> serials,
                              @Size(max = 30) String lpnCode) {
    }

    public record ReceiptLineView(Long id, Long orderLineId, Long productId, String sku, String productName, Long lotId,
                                  String lotNo, LocalDate expiryDate, Long locationId, String locationCode,
                                  BigDecimal qty, BigDecimal damagedQty, QcStatus qcStatus, Instant scannedAt,
                                  String scannedBy, List<String> serials, Long lpnId, String lpnNo) {
    }

    public record ReceiptView(Long id, String receiptNo, Long inboundOrderId, String orderNo, Long warehouseId,
                              Long dockLocationId, ReceiptStatus status, Long receivedBy, Instant receivedAt,
                              List<ReceiptLineView> lines) {
    }

    public record OrderLineProgress(Long id, BigDecimal expectedBaseQty, BigDecimal receivedQty, BigDecimal remainingQty) {
    }

    /** Warnings do not block the scan: OVER_EXPECTED (within tolerance), LOW_SHELF_LIFE (sent to quarantine). */
    public record ScanResult(ReceiptLineView receiptLine, OrderLineProgress orderLine, List<String> warnings) {
    }

    public record QcRequest(@NotNull QcStatus result, Long locationId) {
    }

    public record CompleteResult(ReceiptView receipt, List<Long> taskIds) {
    }
}

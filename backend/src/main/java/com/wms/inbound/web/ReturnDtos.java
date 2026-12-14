package com.wms.inbound.web;

import com.wms.inbound.domain.ReturnCondition;
import com.wms.inbound.domain.ReturnDisposition;
import com.wms.inbound.domain.ReturnOrderStatus;
import com.wms.task.domain.WarehouseTaskStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Request and response bodies of the customer returns API (design doc 8.17). */
public final class ReturnDtos {

    private ReturnDtos() {
    }

    /** A return request; with outboundOrderId every line must point at a shipped line of that order. */
    /** ownerId may be left out: it is then the outbound order's owner, or the owner of the lines' products. */
    public record ReturnRequest(@NotNull Long warehouseId, Long ownerId, Long outboundOrderId, Long customerId,
                                @Size(max = 50) String externalRef, @Size(max = 255) String reason, String note,
                                @NotEmpty List<@Valid ReturnLineRequest> lines, Long version) {
    }

    public record ReturnLineRequest(Long outboundOrderLineId, @NotNull Long productId, Long lotId,
                                    @NotNull @Positive BigDecimal qty) {
    }

    /** One scan at the return dock: quantity in the base unit; lotNo / expiry as read from the label. */
    public record ReceiveRequest(@NotNull Long locationId, @NotNull Long productId, String lotNo, LocalDate expiryDate,
                                 @NotNull @Positive BigDecimal qty, @Size(max = 500) List<@Size(max = 64) String> serials) {
    }

    /** Inspection of one line: its received quantity split by condition and disposition. */
    public record InspectRequest(@NotEmpty List<@Valid ResultRequest> results, @Size(max = 255) String note) {
    }

    public record ResultRequest(@NotNull @Positive BigDecimal qty, @NotNull ReturnCondition condition,
                                @NotNull ReturnDisposition disposition, @Size(max = 500) List<@Size(max = 64) String> serials) {
    }

    public record ReceiveResult(ReturnLineView line, List<String> warnings) {
    }

    public record ReturnSummary(Long id, String returnNo, Long warehouseId, ReturnOrderStatus status, Long outboundOrderId,
                                String orderNo, Long customerId, String customerName, String externalRef, String reason,
                                long lineCount, BigDecimal requestedQty, BigDecimal receivedQty, Instant createdAt, Long ownerId, String ownerCode) {
    }

    public record ResultView(Long id, BigDecimal qty, ReturnCondition condition, ReturnDisposition disposition, Long taskId,
                             String taskNo, WarehouseTaskStatus taskStatus, List<String> serials) {
    }

    public record ReturnLineView(Long id, Long outboundOrderLineId, Long productId, String sku, String productName,
                                 boolean trackLot, boolean trackSerial, String uomCode, Long lotId, String lotNo, LocalDate expiryDate,
                                 BigDecimal qty, BigDecimal receivedQty, Long locationId, String locationCode,
                                 String inspectedByName, Instant inspectedAt, String note, List<ResultView> results,
                                 List<String> serials) {
    }

    public record ReturnView(Long id, String returnNo, Long warehouseId, ReturnOrderStatus status, Long outboundOrderId,
                             String orderNo, Long customerId, String customerName, String externalRef, String reason,
                             String note, Long receiveLocationId, String receiveLocationCode, String receivedByName,
                             Instant receivedAt, Instant closedAt, String createdByName, Instant createdAt,
                             List<ReturnLineView> lines, Long version, Long ownerId, String ownerCode) {
    }

    /** What can still be returned against a shipped order line, per lot shipped. */
    public record ReturnableLine(Long outboundOrderLineId, Integer lineNo, Long productId, String sku, String productName,
                                 Long lotId, String lotNo, BigDecimal shippedQty, BigDecimal returnedQty,
                                 BigDecimal returnableQty) {
    }

    public record ShippedOrder(Long id, String orderNo, Long customerId, String customerName, Instant shippedAt) {
    }
}

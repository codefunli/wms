package com.wms.inventory.web;

import com.wms.inventory.domain.AbcClass;
import com.wms.inventory.domain.AdjustmentReason;
import com.wms.inventory.domain.CycleCountLineStatus;
import com.wms.inventory.domain.CycleCountStatus;
import com.wms.inventory.domain.CycleCountType;
import com.wms.inventory.domain.StockAdjustmentStatus;
import com.wms.inventory.domain.StockStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Requests and views of stock counting and stock adjustments (design doc 8.10). */
public final class CountDtos {

    private CountDtos() {
    }

    // ---------- counts

    /** Scope fields are optional and combine with AND; none = every storage bin of the warehouse. */
    public record CountRequest(@NotNull Long warehouseId, @NotNull CycleCountType countType, Boolean blind, Long zoneId,
                               Long locationId, Long productId, AbcClass abcClass, @Min(1) @Max(5000) Integer maxLocations,
                               LocalDate scheduledDate, @Size(max = 1000) String note) {
    }

    public enum CountMode { SET, ADD }

    /** One scan on the counting screen; the location and product are already resolved by the client. */
    public record CountEntry(Long version, @NotNull Long locationId, @NotNull Long productId, Long lotId,
                             @Size(max = 50) String lotNo, @NotNull @PositiveOrZero BigDecimal qty, CountMode mode) {
    }

    public record RecountRequest(@NotEmpty List<Long> lineIds) {
    }

    public record CountSummary(Long id, String countNo, Long warehouseId, CycleCountType countType, boolean blind,
                               CycleCountStatus status, String scope, LocalDate scheduledDate, Instant startedAt,
                               Instant completedAt, long lineCount, long countedLines, long diffLines, Instant createdAt) {
    }

    /**
     * systemQty / expectedQty / diffQty are null for blind counts when the caller may not see them.
     * expectedQty = systemQty plus movements at the bin since the snapshot, up to the count time.
     */
    public record CountLineView(Long id, Long locationId, String locationCode, Long productId, String sku, String productName,
                                Long lotId, String lotNo, LocalDate expiryDate, BigDecimal systemQty, BigDecimal expectedQty,
                                BigDecimal countedQty, BigDecimal diffQty, CycleCountLineStatus status, int recountNo,
                                boolean needsRecount, String countedByName, Instant countedAt) {
    }

    public record CountLocationView(Long locationId, String locationCode, Long taskId, String taskStatus, long lines,
                                    long counted) {
    }

    public record CountView(Long id, String countNo, Long warehouseId, CycleCountType countType, boolean blind,
                            CycleCountStatus status, Long zoneId, String zoneCode, Long locationId, String locationCode,
                            Long productId, String sku, AbcClass abcClass, Integer maxLocations, LocalDate scheduledDate,
                            Instant startedAt, Instant completedAt, String note, boolean showSystemQty,
                            List<CountLocationView> locations, List<CountLineView> lines, List<AdjustmentRef> adjustments,
                            Long version) {
    }

    public record AdjustmentRef(Long id, String adjNo, StockAdjustmentStatus status) {
    }

    // ---------- adjustments

    /** qtyAfter is the counted / correct quantity of that stock row; the difference is posted on approval. */
    public record AdjustmentLineRequest(@NotNull Long locationId, @NotNull Long productId, Long lotId, StockStatus status,
                                        @NotNull @PositiveOrZero BigDecimal qtyAfter) {
    }

    public record AdjustmentRequest(@NotNull Long warehouseId, @NotNull AdjustmentReason reasonCode,
                                    @Size(max = 1000) String note, @NotEmpty @Valid List<AdjustmentLineRequest> lines,
                                    Long version) {
    }

    public record RejectRequest(Long version, @NotBlank @Size(max = 255) String reason) {
    }

    public record AdjustmentLineView(Long id, Long locationId, String locationCode, Long productId, String sku,
                                     String productName, Long lotId, String lotNo, StockStatus status, BigDecimal qtyBefore,
                                     BigDecimal qtyAfter, BigDecimal qtyDiff) {
    }

    public record AdjustmentSummary(Long id, String adjNo, Long warehouseId, AdjustmentReason reasonCode,
                                    StockAdjustmentStatus status, Long cycleCountId, String countNo, long lineCount,
                                    BigDecimal qtyIn, BigDecimal qtyOut, String createdByName, Instant createdAt) {
    }

    public record AdjustmentView(Long id, String adjNo, Long warehouseId, AdjustmentReason reasonCode,
                                 StockAdjustmentStatus status, Long cycleCountId, String countNo, String note,
                                 String rejectReason, Long createdBy, String createdByName, Instant createdAt,
                                 Long approvedBy, String approvedByName, Instant approvedAt, boolean canApprove,
                                 List<AdjustmentLineView> lines, Long version) {
    }

    // ---------- alerts

    public record StockAlert(String type, Long productId, String sku, String productName, Long lotId, String lotNo,
                             LocalDate expiryDate, Integer daysLeft, BigDecimal qty, BigDecimal threshold,
                             Instant lastPickAt) {
    }
}

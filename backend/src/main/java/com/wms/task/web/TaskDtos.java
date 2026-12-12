package com.wms.task.web;

import com.wms.inventory.domain.StockStatus;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTaskStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.Instant;

public final class TaskDtos {

    private TaskDtos() {
    }

    /** Task with the display fields a PDA needs (codes and names), so it never has to look them up. */
    public record TaskView(Long id, String taskNo, Long warehouseId, TaskType taskType, WarehouseTaskStatus status,
                           Short priority, Long productId, String sku, String productName, String uomCode,
                           Long lotId, String lotNo, java.time.LocalDate expiryDate, StockStatus stockStatus,
                           Long fromLocationId, String fromLocationCode, Long toLocationId, String toLocationCode,
                           BigDecimal qty, BigDecimal doneQty, String refType, Long refId, Long assignedTo,
                           String assignedToName, Instant startedAt, Instant completedAt, Long version) {
    }

    /**
     * Confirmation from the PDA after scanning the destination. The worker may choose another location than
     * the suggested one; it still has to pass the zone and capacity checks unless a manager forces it.
     */
    public record ConfirmRequest(Long version,
                                 @NotBlank String scannedLocation,
                                 @NotNull @Positive BigDecimal qty,
                                 boolean force) {
    }

    public record AssignRequest(@NotNull Long userId, Long version) {
    }
}

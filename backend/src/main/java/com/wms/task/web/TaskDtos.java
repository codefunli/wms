package com.wms.task.web;

import com.wms.inventory.domain.StockStatus;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.domain.WarehouseTaskStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.Instant;

public final class TaskDtos {

    private TaskDtos() {
    }

    public record TaskView(Long id, String taskNo, Long warehouseId, TaskType taskType, WarehouseTaskStatus status,
                           Short priority, Long productId, Long lotId, StockStatus stockStatus, Long fromLocationId,
                           Long toLocationId, BigDecimal qty, BigDecimal doneQty, String refType, Long refId,
                           Long assignedTo, Instant startedAt, Instant completedAt, Long version) {
        public static TaskView of(WarehouseTask t) {
            return new TaskView(t.getId(), t.getTaskNo(), t.getWarehouseId(), t.getTaskType(), t.getStatus(),
                    t.getPriority(), t.getProductId(), t.getLotId(), t.getStockStatus(), t.getFromLocationId(),
                    t.getToLocationId(), t.getQty(), t.getDoneQty(), t.getRefType(), t.getRefId(), t.getAssignedTo(),
                    t.getStartedAt(), t.getCompletedAt(), t.getVersion());
        }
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

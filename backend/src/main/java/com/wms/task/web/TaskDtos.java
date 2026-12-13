package com.wms.task.web;

import com.wms.inventory.domain.StockStatus;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTaskStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class TaskDtos {

    private TaskDtos() {
    }

    /** Task with the display fields a PDA needs (codes and names), so it never has to look them up. */
    public record TaskView(Long id, String taskNo, Long warehouseId, TaskType taskType, WarehouseTaskStatus status,
                           Short priority, Long productId, String sku, String productName, String uomCode,
                           Long lotId, String lotNo, java.time.LocalDate expiryDate, StockStatus stockStatus,
                           Long fromLocationId, String fromLocationCode, Long toLocationId, String toLocationCode,
                           BigDecimal qty, BigDecimal doneQty, String refType, Long refId, Long assignedTo,
                           String assignedToName, Instant startedAt, Instant completedAt, Long version,
                           Long parentTaskId, Integer batchOrders, Long lpnId, String lpnNo, boolean serialsRequired,
                           List<CartPut> cartPuts) {
    }

    /** Cluster picking: how much of the pick goes into which cart slot (order); doneQty is what was put there. */
    public record CartPut(Integer slot, Long orderId, String orderNo, BigDecimal qty, BigDecimal doneQty) {
    }

    /**
     * Confirmation from the PDA. PUTAWAY / MOVE: scannedLocation is the destination; the worker may choose another
     * location than the suggested one, which still has to pass the zone and capacity checks unless a manager forces it.
     * PICK: scannedLocation must be the source bin; scannedBarcode (product, unit or GS1 label) is checked against
     * the task's product and lotNo (or the GS1 lot) against its lot. qty is always in base units. serials: one per unit
     * for a serial-tracked product when outbound.serialAtPick is on (TaskView.serialsRequired).
     */
    public record ConfirmRequest(Long version,
                                 @NotBlank String scannedLocation,
                                 @NotNull @Positive BigDecimal qty,
                                 boolean force,
                                 @jakarta.validation.constraints.Size(max = 120) String scannedBarcode,
                                 @jakarta.validation.constraints.Size(max = 64) String lotNo,
                                 @jakarta.validation.constraints.Size(max = 1000) List<String> serials) {
    }

    public record AssignRequest(@NotNull Long userId, Long version) {
    }
}

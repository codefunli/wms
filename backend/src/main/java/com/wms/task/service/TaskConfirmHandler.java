package com.wms.task.service;

import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.web.TaskDtos.ConfirmRequest;

/**
 * Confirms task types owned by another module (PICK by outbound, COUNT by stock counting), so the task queue
 * does not depend on those modules. Called inside the confirming transaction, after the task was loaded,
 * its version checked and its assignee verified.
 */
public interface TaskConfirmHandler {

    boolean supports(TaskType type);

    WarehouseTask confirm(WarehouseTask task, ConfirmRequest request);

    /** Called when a task of this type is cancelled before any of it was done (e.g. to release reserved stock). */
    default void cancelled(WarehouseTask task) {
    }
}

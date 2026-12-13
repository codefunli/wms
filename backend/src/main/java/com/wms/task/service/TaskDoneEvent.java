package com.wms.task.service;

import com.wms.task.domain.TaskType;

/**
 * Published inside the confirming transaction when a task reaches DONE, so the owning module
 * (inbound for putaway, outbound for picking) can advance its document without the task module knowing it.
 */
public record TaskDoneEvent(Long taskId, TaskType taskType, String refType, Long refId) {
}

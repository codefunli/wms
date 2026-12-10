package com.wms.task.web;

import com.wms.common.tx.TxRetry;
import com.wms.common.web.PageResponse;
import com.wms.common.web.ActionRequest;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTaskStatus;
import com.wms.task.service.TaskService;
import com.wms.task.web.TaskDtos.AssignRequest;
import com.wms.task.web.TaskDtos.ConfirmRequest;
import com.wms.task.web.TaskDtos.TaskView;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Task queue for the PDA and the task board. Writes run through TxRetry so lock conflicts are retried. */
@RestController
@RequestMapping("/api/v1/tasks")
public class TaskController {

    private final TaskService service;
    private final TxRetry tx;

    public TaskController(TaskService service, TxRetry tx) {
        this.service = service;
        this.tx = tx;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('TASK_VIEW')")
    public PageResponse<TaskView> list(@RequestParam(required = false) Long warehouseId,
                                       @RequestParam(required = false) TaskType taskType,
                                       @RequestParam(required = false) WarehouseTaskStatus status,
                                       @RequestParam(required = false) Long assignedTo,
                                       @RequestParam(required = false) String refType,
                                       @RequestParam(required = false) Long refId,
                                       @PageableDefault(size = 50, sort = {"priority", "id"}, direction = Sort.Direction.ASC) Pageable pageable) {
        return PageResponse.of(service.search(warehouseId, taskType, status, assignedTo, refType, refId, pageable), TaskView::of);
    }

    @GetMapping("/my")
    @PreAuthorize("hasAuthority('TASK_EXECUTE')")
    public List<TaskView> mine() {
        return service.mine().stream().map(TaskView::of).toList();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('TASK_VIEW')")
    public TaskView get(@PathVariable Long id) {
        return TaskView.of(service.get(id));
    }

    /** 200 with the task, or 204 when the queue is empty. */
    @PostMapping("/next")
    @PreAuthorize("hasAuthority('TASK_EXECUTE')")
    public ResponseEntity<TaskView> next(@RequestParam(required = false) Long warehouseId,
                                         @RequestParam(required = false) TaskType taskType) {
        return tx.run(() -> service.next(warehouseId, taskType).map(TaskView::of))
                .map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/{id}/claim")
    @PreAuthorize("hasAuthority('TASK_EXECUTE')")
    public TaskView claim(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> TaskView.of(service.claim(id, version(body))));
    }

    @PostMapping("/{id}/assign")
    @PreAuthorize("hasAuthority('TASK_ASSIGN')")
    public TaskView assign(@PathVariable Long id, @Valid @RequestBody AssignRequest body) {
        return tx.run(() -> TaskView.of(service.assign(id, body.userId(), body.version())));
    }

    @PostMapping("/{id}/start")
    @PreAuthorize("hasAuthority('TASK_EXECUTE')")
    public TaskView start(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> TaskView.of(service.start(id, version(body))));
    }

    @PostMapping("/{id}/confirm")
    @PreAuthorize("hasAuthority('TASK_EXECUTE')")
    public TaskView confirm(@PathVariable Long id, @Valid @RequestBody ConfirmRequest body) {
        return tx.run(() -> TaskView.of(service.confirm(id, body)));
    }

    @PostMapping("/{id}/release")
    @PreAuthorize("hasAuthority('TASK_EXECUTE')")
    public TaskView release(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> TaskView.of(service.release(id, version(body))));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('TASK_ASSIGN')")
    public TaskView cancel(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> TaskView.of(service.cancel(id, version(body))));
    }

    private static Long version(ActionRequest body) {
        return body == null ? null : body.version();
    }
}

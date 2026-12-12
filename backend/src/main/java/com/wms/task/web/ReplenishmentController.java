package com.wms.task.web;

import com.wms.task.service.ReplenishmentService;
import com.wms.task.service.ReplenishmentService.FaceStatus;
import com.wms.task.service.ReplenishmentService.Result;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Replenishment of pick faces (TSK-04): levels and on-demand generation; the periodic job does the same. */
@RestController
@RequestMapping("/api/v1/tasks/replenishment")
public class ReplenishmentController {

    private final ReplenishmentService replenishment;

    public ReplenishmentController(ReplenishmentService replenishment) {
        this.replenishment = replenishment;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('TASK_VIEW')")
    public List<FaceStatus> status(@RequestParam Long warehouseId) {
        return replenishment.status(warehouseId);
    }

    @PostMapping("/generate")
    @PreAuthorize("hasAuthority('TASK_ASSIGN')")
    public Result generate(@RequestParam Long warehouseId, @RequestParam(required = false) Long locationId) {
        return replenishment.generate(warehouseId, locationId);
    }
}

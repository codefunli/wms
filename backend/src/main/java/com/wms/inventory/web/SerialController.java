package com.wms.inventory.web;

import com.wms.common.web.PageResponse;
import com.wms.inventory.domain.SerialStatus;
import com.wms.inventory.service.SerialService;
import com.wms.inventory.service.SerialService.SerialDetail;
import com.wms.inventory.service.SerialService.SerialRow;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Serial number lookup (design doc 8.25): where a unit is, which order it went out on, and its history. */
@RestController
@RequestMapping("/api/v1/serials")
public class SerialController {

    private final SerialService serials;

    public SerialController(SerialService serials) {
        this.serials = serials;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public PageResponse<SerialRow> search(@RequestParam(required = false) String q,
                                          @RequestParam(required = false) Long productId,
                                          @RequestParam(required = false) SerialStatus status,
                                          @RequestParam(required = false) Long warehouseId,
                                          @RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "20") int size) {
        return serials.search(q, productId, status, warehouseId, Math.max(page, 0), Math.min(Math.max(size, 1), 200));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('INVENTORY_VIEW')")
    public SerialDetail get(@PathVariable Long id) {
        return serials.get(id);
    }
}

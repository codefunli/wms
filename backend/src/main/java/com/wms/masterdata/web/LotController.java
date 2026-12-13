package com.wms.masterdata.web;

import com.wms.common.web.PageResponse;
import com.wms.masterdata.service.LotService;
import com.wms.masterdata.service.LotService.LotUpdate;
import com.wms.masterdata.service.LotService.LotView;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Lots (IN-03). */
@RestController
@RequestMapping("/api/v1/lots")
public class LotController {

    private final LotService lots;

    public LotController(LotService lots) {
        this.lots = lots;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public PageResponse<LotView> search(@RequestParam(required = false) Long productId, @RequestParam(required = false) String q,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate expiryBefore,
                                        @RequestParam(required = false) String status,
                                        @RequestParam(defaultValue = "false") boolean onHandOnly,
                                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return lots.search(productId, q, expiryBefore, status, onHandOnly, Math.max(0, page), Math.min(Math.max(1, size), 200));
    }

    /** Correct dates or put a lot on HOLD (kept out of allocation) and release it. */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('INVENTORY_ADJUST')")
    public LotView update(@PathVariable Long id, @RequestBody LotUpdate body) {
        return lots.update(id, body);
    }
}

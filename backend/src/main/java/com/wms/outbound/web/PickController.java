package com.wms.outbound.web;

import com.wms.common.tx.TxRetry;
import com.wms.outbound.service.PickService;
import com.wms.outbound.web.OutboundDtos.LpnPickRequest;
import com.wms.outbound.web.OutboundDtos.LpnPickResult;
import com.wms.outbound.web.OutboundDtos.ShortRequest;
import com.wms.outbound.web.OutboundDtos.ShortResult;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Short pick report from the PDA (OUT-05); PICK confirmation itself goes through POST /tasks/{id}/confirm. */
@RestController
public class PickController {

    private final PickService picks;
    private final TxRetry tx;

    public PickController(PickService picks, TxRetry tx) {
        this.picks = picks;
        this.tx = tx;
    }

    /** Picks a whole pallet on a PICK task (design doc 8.26). */
    @PostMapping("/api/v1/tasks/{id}/pick-lpn")
    @PreAuthorize("hasAuthority('TASK_EXECUTE')")
    public LpnPickResult pickLpn(@PathVariable Long id, @Valid @RequestBody LpnPickRequest body) {
        return tx.run(() -> picks.pickLpn(id, body));
    }

    @PostMapping("/api/v1/tasks/{id}/short")
    @PreAuthorize("hasAuthority('TASK_EXECUTE')")
    public ShortResult reportShort(@PathVariable Long id, @Valid @RequestBody ShortRequest body) {
        return tx.run(() -> picks.reportShort(id, body));
    }
}

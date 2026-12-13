package com.wms.masterdata.web;

import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.label.LabelFormat;
import com.wms.common.label.LabelRenderer;
import com.wms.common.label.LabelRenderer.LocationLabel;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Bin labels (100 × 50 mm, Code 128 of the location code) for racking. */
@RestController
public class LocationLabelController {

    private static final int MAX = 1000;
    private final JdbcTemplate jdbc;
    private final LabelRenderer renderer;

    public LocationLabelController(JdbcTemplate jdbc, LabelRenderer renderer) {
        this.jdbc = jdbc;
        this.renderer = renderer;
    }

    @GetMapping("/api/v1/locations/labels")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public ResponseEntity<byte[]> labels(@RequestParam List<Long> ids, @RequestParam(defaultValue = "pdf") String format) {
        LabelFormat f = LabelFormat.of(format);
        if (ids.isEmpty() || ids.size() > MAX) {
            throw new ApiException(com.wms.common.error.ErrorCode.BULK_LIMIT_EXCEEDED, MAX);
        }
        List<LocationLabel> labels = ids.stream().map(id -> {
            List<Map<String, Object>> r = jdbc.queryForList("""
                    select l.code, l.warehouse_id, w.code as wh, z.code as zone from locations l
                    join warehouses w on w.id = l.warehouse_id join zones z on z.id = l.zone_id where l.id = ?""", id);
            if (r.isEmpty()) {
                throw ApiException.notFound("location", id);
            }
            CurrentUser.requireWarehouse((Long) r.get(0).get("warehouse_id"));
            return new LocationLabel((String) r.get(0).get("code"), r.get(0).get("wh") + " · " + r.get(0).get("zone"));
        }).toList();
        return f.respond("locations", () -> renderer.locationsPdf(labels), () -> renderer.locationsZpl(labels));
    }
}

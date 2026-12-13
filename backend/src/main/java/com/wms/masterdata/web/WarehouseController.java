package com.wms.masterdata.web;

import com.wms.masterdata.service.WarehouseService;
import com.wms.masterdata.web.WarehouseDtos.WarehouseRequest;
import com.wms.masterdata.web.WarehouseDtos.WarehouseResponse;
import com.wms.masterdata.web.WarehouseDtos.ZoneRequest;
import com.wms.masterdata.web.WarehouseDtos.ZoneResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Warehouses and their zones; all operations need WAREHOUSE_MANAGE (design doc 7.4). */
@RestController
@RequestMapping("/api/v1/warehouses")
@PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
public class WarehouseController {

    private final WarehouseService service;

    public WarehouseController(WarehouseService service) {
        this.service = service;
    }

    @GetMapping
    public List<WarehouseResponse> list() {
        return service.list().stream().map(WarehouseResponse::of).toList();
    }

    @GetMapping("/{id}")
    public WarehouseResponse get(@PathVariable Long id) {
        return WarehouseResponse.of(service.get(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WarehouseResponse create(@Valid @RequestBody WarehouseRequest body) {
        return WarehouseResponse.of(service.save(null, body));
    }

    @PutMapping("/{id}")
    public WarehouseResponse update(@PathVariable Long id, @Valid @RequestBody WarehouseRequest body) {
        return WarehouseResponse.of(service.save(id, body));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        service.delete(id);
    }

    @GetMapping("/{id}/zones")
    @PreAuthorize("hasAnyAuthority('WAREHOUSE_MANAGE', 'MASTER_VIEW')") // location screens filter by zone
    public List<ZoneResponse> zones(@PathVariable Long id) {
        return service.zones(id).stream().map(ZoneResponse::of).toList();
    }

    @PostMapping("/{id}/zones")
    @ResponseStatus(HttpStatus.CREATED)
    public ZoneResponse createZone(@PathVariable Long id, @Valid @RequestBody ZoneRequest body) {
        return ZoneResponse.of(service.saveZone(id, null, body));
    }

    @PutMapping("/{id}/zones/{zoneId}")
    public ZoneResponse updateZone(@PathVariable Long id, @PathVariable Long zoneId, @Valid @RequestBody ZoneRequest body) {
        return ZoneResponse.of(service.saveZone(id, zoneId, body));
    }

    @DeleteMapping("/{id}/zones/{zoneId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteZone(@PathVariable Long id, @PathVariable Long zoneId) {
        service.deleteZone(id, zoneId);
    }
}

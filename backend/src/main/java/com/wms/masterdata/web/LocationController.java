package com.wms.masterdata.web;

import com.wms.common.web.PageResponse;
import com.wms.masterdata.domain.LocationStatus;
import com.wms.masterdata.service.LocationService;
import com.wms.masterdata.web.LocationDtos.BulkRequest;
import com.wms.masterdata.web.LocationDtos.BulkResponse;
import com.wms.masterdata.web.LocationDtos.LocationRequest;
import com.wms.masterdata.web.LocationDtos.LocationResponse;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/locations")
public class LocationController {

    private final LocationService service;

    public LocationController(LocationService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public PageResponse<LocationResponse> list(@RequestParam(required = false) Long warehouseId,
                                               @RequestParam(required = false) Long zoneId,
                                               @RequestParam(required = false) LocationStatus status,
                                               @RequestParam(required = false) String q,
                                               @PageableDefault(size = 50, sort = "code", direction = Sort.Direction.ASC) Pageable pageable) {
        return PageResponse.of(service.search(warehouseId, zoneId, status, q, pageable), LocationResponse::of);
    }

    @GetMapping("/lookup")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public LocationResponse lookup(@RequestParam Long warehouseId, @RequestParam String code) {
        return LocationResponse.of(service.lookup(warehouseId, code));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public LocationResponse get(@PathVariable Long id) {
        return LocationResponse.of(service.get(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public LocationResponse create(@Valid @RequestBody LocationRequest body) {
        return LocationResponse.of(service.save(null, body));
    }

    @PostMapping("/bulk")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public BulkResponse bulk(@Valid @RequestBody BulkRequest body) {
        return service.bulk(body);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public LocationResponse update(@PathVariable Long id, @Valid @RequestBody LocationRequest body) {
        return LocationResponse.of(service.save(id, body));
    }

    @PostMapping("/{id}/block")
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public LocationResponse block(@PathVariable Long id) {
        return LocationResponse.of(service.setStatus(id, LocationStatus.BLOCKED));
    }

    @PostMapping("/{id}/unblock")
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public LocationResponse unblock(@PathVariable Long id) {
        return LocationResponse.of(service.setStatus(id, LocationStatus.AVAILABLE));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public void delete(@PathVariable Long id) {
        service.delete(id);
    }
}

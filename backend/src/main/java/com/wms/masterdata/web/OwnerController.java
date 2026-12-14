package com.wms.masterdata.web;

import com.wms.masterdata.service.OwnerService;
import com.wms.masterdata.web.OwnerDtos.OwnerRequest;
import com.wms.masterdata.web.OwnerDtos.OwnerResponse;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** /owners: the clients of a 3PL warehouse (design doc 8.32). Read with MASTER_VIEW, write with MASTER_EDIT. */
@RestController
@RequestMapping("/api/v1/owners")
public class OwnerController {

    private final OwnerService service;

    public OwnerController(OwnerService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public List<OwnerResponse> list(@RequestParam(required = false) String q, @RequestParam(required = false) Boolean isActive) {
        return service.list(q, isActive).stream().map(OwnerResponse::of).toList();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public OwnerResponse get(@PathVariable Long id) {
        return OwnerResponse.of(service.get(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('MASTER_EDIT')")
    public OwnerResponse create(@Valid @RequestBody OwnerRequest body) {
        return OwnerResponse.of(service.save(null, body));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('MASTER_EDIT')")
    public OwnerResponse update(@PathVariable Long id, @Valid @RequestBody OwnerRequest body) {
        return OwnerResponse.of(service.save(id, body));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('MASTER_EDIT')")
    public void delete(@PathVariable Long id) {
        service.delete(id);
    }
}

package com.wms.masterdata.web;

import com.wms.common.web.PageResponse;
import com.wms.masterdata.service.ProductService;
import com.wms.masterdata.web.ProductDtos.ProductRequest;
import com.wms.masterdata.web.ProductDtos.ProductResponse;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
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
@RequestMapping("/api/v1/products")
public class ProductController {

    private final ProductService service;

    public ProductController(ProductService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public PageResponse<ProductResponse> list(@RequestParam(required = false) Long ownerId,
                                              @RequestParam(required = false) String q,
                                              @RequestParam(required = false) Long categoryId,
                                              @RequestParam(required = false) Boolean isActive,
                                              @RequestParam(required = false) Boolean trackLot,
                                              @PageableDefault(size = 20, sort = "sku", direction = Sort.Direction.ASC) Pageable pageable) {
        return PageResponse.of(service.search(ownerId, q, categoryId, isActive, trackLot, pageable), ProductResponse::of);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public ProductResponse get(@PathVariable Long id) {
        return ProductResponse.of(service.get(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('MASTER_EDIT')")
    public ProductResponse create(@Valid @RequestBody ProductRequest body) {
        return ProductResponse.of(service.create(body));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('MASTER_EDIT')")
    public ProductResponse update(@PathVariable Long id, @Valid @RequestBody ProductRequest body) {
        return ProductResponse.of(service.update(id, body));
    }
}
